'use strict';

const http = require('http');
const https = require('https');
const crypto = require('crypto');
const mysql = require('./sqlite-compat');
const { WebSocketServer } = require('ws');

const PORT = Number(process.env.PORT || 80);
const MYSQL_URL = process.env.MYSQL_URL || '';
const WX_APPID = (process.env.WX_APPID || '').trim();
const WX_SECRET = (process.env.WX_SECRET || '').trim();
const PUBLIC_WSS_URL = process.env.PUBLIC_WSS_URL || '';
const MOCK_WECHAT = process.env.MOCK_WECHAT === '1';
const REQUIRE_ENTITLEMENT = process.env.REQUIRE_ENTITLEMENT === '1';
const ADMIN_TOKEN = String(process.env.ADMIN_TOKEN || '').trim();
const SESSION_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const BIND_TTL_MS = 10 * 60 * 1000;
const MAX_BODY = 16 * 1024;
const MAX_GRANT_MINUTES = 720;

if (!process.env.SQLITE_URL && !MYSQL_URL) {
  console.error('SQLITE_URL is required (e.g. sqlite:/srv/app/data/tvguard.db)');
  process.exit(1);
}
if (!MOCK_WECHAT && (!WX_APPID || !WX_SECRET)) {
  console.warn('WX_APPID/WX_SECRET missing; X-WX-OPENID path still works, code2Session fallback will fail');
}
if (!PUBLIC_WSS_URL) {
  console.error('PUBLIC_WSS_URL is required, e.g. wss://tv.example.com/ws');
  process.exit(1);
}

const pool = mysql.createPool(process.env.SQLITE_URL || 'sqlite:./data/app.db');
const SERVICE_VERSION = '2.1.6';

const online = new Map(); // deviceId -> Set<WebSocket>

function now() { return Date.now(); }
function randomToken(bytes = 32) { return crypto.randomBytes(bytes).toString('base64url'); }
function sha256(value) { return crypto.createHash('sha256').update(value).digest('hex'); }
function safeEqual(a, b) {
  const aa = Buffer.from(a || '', 'utf8');
  const bb = Buffer.from(b || '', 'utf8');
  return aa.length === bb.length && crypto.timingSafeEqual(aa, bb);
}
function code6() {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let out = '';
  for (let i = 0; i < 6; i++) out += alphabet[crypto.randomInt(alphabet.length)];
  return out;
}
function normalizeCode(value) { return String(value || '').toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 12); }
function clientIp(req) {
  const forwarded = String(req.headers['x-forwarded-for'] || '').split(',')[0].trim();
  let ip = forwarded || String(req.socket.remoteAddress || '').trim();
  if (ip.startsWith('::ffff:')) ip = ip.slice(7);
  return ip.slice(0, 64);
}
function normalizeLanIps(value) {
  if (!Array.isArray(value)) return null;
  const result = [];
  for (const item of value) {
    const ip = String(item || '').trim();
    if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(ip)) continue;
    const octets = ip.split('.').map(Number);
    if (octets.some(n => n < 0 || n > 255)) continue;
    if (ip === '127.0.0.1' || ip.startsWith('0.')) continue;
    if (!result.includes(ip) && result.length < 8) result.push(ip);
  }
  return result;
}
function parseTimeParam(value, endOfDay) {
  if (value === null || value === undefined || value === '') return null;
  const raw = String(value).trim();
  if (/^\d{10,}$/.test(raw)) return Number(raw) * (raw.length === 10 ? 1000 : 1);
  if (/^\d{4}-\d{2}-\d{2}$/.test(raw)) {
    const start = Date.parse(`${raw}T00:00:00+08:00`);
    return Number.isFinite(start) ? (endOfDay ? start + 86400000 - 1 : start) : NaN;
  }
  const parsed = Date.parse(raw);
  return Number.isFinite(parsed) ? parsed : NaN;
}
function adminAuthorized(req) {
  if (!ADMIN_TOKEN) return false;
  const header = String(req.headers.authorization || '');
  if (!header.startsWith('Bearer ')) return false;
  return safeEqual(header.slice(7).trim(), ADMIN_TOKEN);
}

async function initDb() {
  await pool.query(`CREATE TABLE IF NOT EXISTS devices (
    device_id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(128) NOT NULL DEFAULT '',
    app_version VARCHAR(64) NOT NULL DEFAULT '',
    token_hash CHAR(64) NOT NULL,
    device_secret CHAR(64) NOT NULL,
    bind_code VARCHAR(12) NULL,
    bind_expires BIGINT NOT NULL DEFAULT 0,
    openid VARCHAR(128) NULL,
    bound_at BIGINT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    last_seen BIGINT NOT NULL DEFAULT 0,
    entitlement_until BIGINT NOT NULL DEFAULT 0,
    lan_ips TEXT NOT NULL DEFAULT '',
    lan_port BIGINT NOT NULL DEFAULT 0,
    lan_updated_at BIGINT NOT NULL DEFAULT 0,
    KEY idx_bind_code (bind_code),
    KEY idx_openid (openid)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE TABLE IF NOT EXISTS sessions (
    token_hash CHAR(64) PRIMARY KEY,
    openid VARCHAR(128) NOT NULL,
    expires_at BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    KEY idx_expires (expires_at)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE TABLE IF NOT EXISTS grants (
    grant_id VARCHAR(64) PRIMARY KEY,
    device_id VARCHAR(64) NOT NULL,
    payload_b64 TEXT NOT NULL,
    signature CHAR(64) NOT NULL,
    start_at BIGINT NOT NULL,
    end_at BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    KEY idx_device_end (device_id, end_at)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE TABLE IF NOT EXISTS device_usage (
    device_id VARCHAR(64) PRIMARY KEY,
    boot_at BIGINT NOT NULL DEFAULT 0,
    uptime_ms BIGINT NOT NULL DEFAULT 0,
    today_key VARCHAR(8) NOT NULL DEFAULT '',
    today_screen_ms BIGINT NOT NULL DEFAULT 0,
    today_unlocked_ms BIGINT NOT NULL DEFAULT 0,
    reported_at BIGINT NOT NULL DEFAULT 0
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE TABLE IF NOT EXISTS device_usage_history (
    device_id VARCHAR(64) NOT NULL,
    day_key VARCHAR(8) NOT NULL,
    screen_ms BIGINT NOT NULL DEFAULT 0,
    unlocked_ms BIGINT NOT NULL DEFAULT 0,
    reported_at BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (device_id, day_key)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`INSERT INTO device_usage_history
      (device_id,day_key,screen_ms,unlocked_ms,reported_at)
    SELECT device_id,today_key,today_screen_ms,today_unlocked_ms,reported_at
    FROM device_usage WHERE today_key <> ''
    ON DUPLICATE KEY UPDATE screen_ms=VALUES(screen_ms),
      unlocked_ms=VALUES(unlocked_ms),reported_at=VALUES(reported_at)`);
  await pool.query(`CREATE TABLE IF NOT EXISTS schedules (
    device_id VARCHAR(64) PRIMARY KEY,
    windows_json TEXT NOT NULL,
    payload_b64 TEXT NOT NULL,
    signature CHAR(64) NOT NULL,
    updated_at BIGINT NOT NULL
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE TABLE IF NOT EXISTS pauses (
    pause_id VARCHAR(64) PRIMARY KEY,
    device_id VARCHAR(64) NOT NULL,
    payload_b64 TEXT NOT NULL,
    signature CHAR(64) NOT NULL,
    start_at BIGINT NOT NULL,
    end_at BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    KEY idx_device_end (device_id, end_at)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE TABLE IF NOT EXISTS device_bind_events (
    event_id VARCHAR(160) PRIMARY KEY,
    device_id VARCHAR(64) NOT NULL,
    openid VARCHAR(128) NOT NULL,
    ip VARCHAR(64) NOT NULL DEFAULT '',
    source VARCHAR(16) NOT NULL DEFAULT 'bind',
    bound_at BIGINT NOT NULL,
    KEY idx_bind_at (bound_at),
    KEY idx_bind_device (device_id),
    KEY idx_bind_openid (openid)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE TABLE IF NOT EXISTS app_meta (
    meta_key VARCHAR(64) PRIMARY KEY,
    meta_value TEXT NOT NULL
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`);
  await pool.query(`CREATE VIEW IF NOT EXISTS device_bind_stats AS
    SELECT strftime('%Y-%m-%d', bound_at / 1000, 'unixepoch', '+8 hours') AS day,
      COUNT(*) AS bindings,
      COUNT(DISTINCT openid) AS users,
      COUNT(DISTINCT device_id) AS devices,
      COUNT(DISTINCT CASE WHEN ip IS NOT NULL AND ip <> '' THEN ip END) AS ips
    FROM device_bind_events
    GROUP BY day`);
  await ensureDeviceLanColumns();
  await backfillBindEvents();
}

async function ensureDeviceLanColumns() {
  const columns = [
    ['lan_ips', "TEXT NOT NULL DEFAULT ''"],
    ['lan_port', 'BIGINT NOT NULL DEFAULT 0'],
    ['lan_updated_at', 'BIGINT NOT NULL DEFAULT 0']
  ];
  for (const [name, definition] of columns) {
    try {
      await pool.query(`ALTER TABLE devices ADD COLUMN ${name} ${definition}`);
    } catch (error) {
      const message = String(error && error.message || '').toLowerCase();
      if (!message.includes('duplicate column')) throw error;
    }
  }
}

async function backfillBindEvents() {
  const [marker] = await pool.query(
    "SELECT meta_value FROM app_meta WHERE meta_key = 'bind_events_backfill_v1' LIMIT 1");
  if (marker[0]) return;
  const [rows] = await pool.query(
    "SELECT device_id, openid, bound_at FROM devices WHERE openid IS NOT NULL AND openid <> '' AND bound_at > 0");
  for (const row of rows) {
    const eventId = `backfill:${row.device_id}:${row.bound_at}`;
    const [existing] = await pool.query(
      'SELECT event_id FROM device_bind_events WHERE event_id = ? LIMIT 1', [eventId]);
    if (!existing[0]) {
      await pool.query(
        'INSERT INTO device_bind_events (event_id, device_id, openid, ip, source, bound_at) VALUES (?,?,?,?,?,?)',
        [eventId, row.device_id, row.openid, '', 'backfill', Number(row.bound_at)]);
    }
  }
  await pool.query(
    "INSERT INTO app_meta (meta_key, meta_value) VALUES ('bind_events_backfill_v1', ?) ON DUPLICATE KEY UPDATE meta_value=VALUES(meta_value)",
    [String(now())]);
}

async function authenticateSession(req) {
  const header = req.headers.authorization || '';
  if (!header.startsWith('Bearer ')) return null;
  const token = header.slice(7).trim();
  if (!token) return null;
  const [rows] = await pool.query(
    'SELECT openid, expires_at FROM sessions WHERE token_hash = ? LIMIT 1', [sha256(token)]);
  const row = rows[0];
  if (!row || Number(row.expires_at) < now()) return null;
  const wxOpenid = String(req.headers['x-wx-openid'] || '').trim();
  // A cached session must not be usable by a different WeChat account on the same phone.
  if (wxOpenid && wxOpenid !== row.openid) return null;
  return { token, openid: row.openid };
}

async function authenticateDevice(req) {
  const header = req.headers.authorization || '';
  if (!header.startsWith('Bearer ')) return null;
  const token = header.slice(7).trim();
  const deviceId = String(req.headers['x-device-id'] || '').trim();
  if (!token || !deviceId) return null;
  const [rows] = await pool.query(
    'SELECT * FROM devices WHERE device_id = ? LIMIT 1', [deviceId]);
  const row = rows[0];
  if (!row || !safeEqual(row.token_hash, sha256(token))) return null;
  await pool.query('UPDATE devices SET last_seen = ? WHERE device_id = ?', [now(), deviceId]);
  return row;
}

function send(ws, object) {
  if (ws && ws.readyState === ws.OPEN) ws.send(JSON.stringify(object));
}

function broadcast(deviceId, object) {
  const set = online.get(deviceId);
  if (!set) return 0;
  let count = 0;
  for (const ws of set) {
    if (ws.readyState === ws.OPEN) { ws.send(JSON.stringify(object)); count++; }
  }
  return count;
}

async function currentGrant(deviceId) {
  const [rows] = await pool.query(
    'SELECT * FROM grants WHERE device_id = ? AND end_at > ? ORDER BY end_at DESC LIMIT 1',
    [deviceId, now()]);
  const row = rows[0];
  if (!row) return null;
  return {
    type: 'grant',
    payload: row.payload_b64,
    signature: row.signature,
    grantId: row.grant_id,
    endAt: Number(row.end_at)
  };
}

async function makeGrant(device, minutes, message) {
  const issuedAt = now();
  const grant = {
    v: 1,
    grantId: crypto.randomUUID(),
    deviceId: device.device_id,
    issuedAt,
    startAt: issuedAt,
    endAt: issuedAt + minutes * 60_000,
    minutes,
    message: String(message || '家长临时授权').slice(0, 200)
  };
  const bytes = Buffer.from(JSON.stringify(grant), 'utf8');
  const payload = bytes.toString('base64');
  const signature = crypto.createHmac('sha256', device.device_secret).update(bytes).digest('hex');
  await pool.query(
    'INSERT INTO grants (grant_id, device_id, payload_b64, signature, start_at, end_at, created_at) VALUES (?,?,?,?,?,?,?)',
    [grant.grantId, device.device_id, payload, signature, grant.startAt, grant.endAt, issuedAt]);
  return { type: 'grant', payload, signature, grantId: grant.grantId, endAt: grant.endAt };
}

async function currentUsage(deviceId) {
  const [rows] = await pool.query('SELECT * FROM device_usage WHERE device_id=? LIMIT 1', [deviceId]);
  const row = rows[0];
  if (!row) return null;
  return {
    bootAt: Number(row.boot_at),
    uptimeMs: Number(row.uptime_ms),
    todayKey: row.today_key,
    todayScreenMs: Number(row.today_screen_ms),
    todayUnlockedMs: Number(row.today_unlocked_ms),
    reportedAt: Number(row.reported_at)
  };
}

async function currentUsageHistory(deviceId) {
  const [rows] = await pool.query(
    'SELECT day_key,screen_ms,unlocked_ms,reported_at FROM device_usage_history WHERE device_id=? ORDER BY day_key DESC LIMIT 7',
    [deviceId]);
  return rows.reverse().map((row) => ({
    dayKey: row.day_key,
    screenMs: Number(row.screen_ms),
    unlockedMs: Number(row.unlocked_ms),
    reportedAt: Number(row.reported_at)
  }));
}

async function saveUsage(deviceId, usage) {
  await pool.query(
    `INSERT INTO device_usage (device_id,boot_at,uptime_ms,today_key,today_screen_ms,today_unlocked_ms,reported_at)
     VALUES (?,?,?,?,?,?,?)
     ON DUPLICATE KEY UPDATE boot_at=VALUES(boot_at),uptime_ms=VALUES(uptime_ms),today_key=VALUES(today_key),
       today_screen_ms=VALUES(today_screen_ms),today_unlocked_ms=VALUES(today_unlocked_ms),reported_at=VALUES(reported_at)`,
    [deviceId,
      Math.max(0, Number(usage.bootAt) || 0),
      Math.max(0, Number(usage.uptimeMs) || 0),
      String(usage.todayKey || '').slice(0, 8),
      Math.max(0, Number(usage.todayScreenMs) || 0),
      Math.max(0, Number(usage.todayUnlockedMs) || 0),
      now()]);
  const dayKey = String(usage.todayKey || '').slice(0, 8);
  if (/^\d{8}$/.test(dayKey)) {
    await pool.query(
      `INSERT INTO device_usage_history (device_id,day_key,screen_ms,unlocked_ms,reported_at)
       VALUES (?,?,?,?,?)
       ON DUPLICATE KEY UPDATE screen_ms=VALUES(screen_ms),unlocked_ms=VALUES(unlocked_ms),reported_at=VALUES(reported_at)`,
      [deviceId, dayKey,
        Math.max(0, Number(usage.todayScreenMs) || 0),
        Math.max(0, Number(usage.todayUnlockedMs) || 0),
        now()]);
  }
}

async function deleteDeviceData(deviceId) {
  await pool.query('DELETE FROM grants WHERE device_id = ?', [deviceId]);
  await pool.query('DELETE FROM pauses WHERE device_id = ?', [deviceId]);
  await pool.query('DELETE FROM schedules WHERE device_id = ?', [deviceId]);
  await pool.query('DELETE FROM device_usage WHERE device_id = ?', [deviceId]);
  await pool.query('DELETE FROM device_usage_history WHERE device_id = ?', [deviceId]);
  await pool.query('DELETE FROM devices WHERE device_id = ?', [deviceId]);
}

async function currentPause(deviceId) {
  const [rows] = await pool.query(
    'SELECT * FROM pauses WHERE device_id=? AND end_at > ? ORDER BY end_at DESC LIMIT 1',
    [deviceId, now()]);
  const row = rows[0];
  if (!row) return null;
  return {
    type: 'pause',
    payload: row.payload_b64,
    signature: row.signature,
    pauseId: row.pause_id,
    endAt: Number(row.end_at)
  };
}

async function makePause(device, minutes, message) {
  const issuedAt = now();
  const payload = {
    v: 1,
    kind: 'pause',
    pauseId: crypto.randomUUID(),
    deviceId: device.device_id,
    issuedAt,
    startAt: issuedAt,
    endAt: issuedAt + minutes * 60_000,
    minutes,
    message: String(message || '家长临时停用').slice(0, 200)
  };
  const bytes = Buffer.from(JSON.stringify(payload), 'utf8');
  const payloadB64 = bytes.toString('base64');
  const signature = crypto.createHmac('sha256', device.device_secret).update(bytes).digest('hex');
  await pool.query(
    'INSERT INTO pauses (pause_id,device_id,payload_b64,signature,start_at,end_at,created_at) VALUES (?,?,?,?,?,?,?)',
    [payload.pauseId, device.device_id, payloadB64, signature, payload.startAt, payload.endAt, issuedAt]);
  return { type: 'pause', payload: payloadB64, signature, pauseId: payload.pauseId, endAt: payload.endAt };
}

function makeResume(device) {
  const payload = {
    v: 1,
    kind: 'resume',
    pauseId: '',
    deviceId: device.device_id,
    issuedAt: now()
  };
  const bytes = Buffer.from(JSON.stringify(payload), 'utf8');
  return {
    type: 'resume',
    payload: bytes.toString('base64'),
    signature: crypto.createHmac('sha256', device.device_secret).update(bytes).digest('hex'),
    pauseId: '',
    endAt: now()
  };
}

function normalizeWindows(value) {
  if (!Array.isArray(value)) return null;
  const out = [];
  for (const item of value.slice(0, 12)) {
    if (!item || typeof item !== 'object') return null;
    const days = Array.isArray(item.days)
      ? Array.from(new Set(item.days.map(Number).filter(d => Number.isInteger(d) && d >= 1 && d <= 7))).sort((a,b)=>a-b)
      : [];
    const start = String(item.start || '');
    const end = String(item.end || '');
    if (!days.length || !/^([01]\d|2[0-3]):[0-5]\d$/.test(start) || !/^([01]\d|2[0-3]):[0-5]\d$/.test(end) || start === end) {
      return null;
    }
    out.push({ days, start, end });
  }
  return out;
}

async function currentSchedule(deviceId) {
  const [rows] = await pool.query('SELECT * FROM schedules WHERE device_id=? LIMIT 1', [deviceId]);
  const row = rows[0];
  if (!row) return null;
  return {
    type: 'schedule',
    payload: row.payload_b64,
    signature: row.signature,
    updatedAt: Number(row.updated_at)
  };
}

async function makeSchedule(device, windows) {
  const issuedAt = now();
  const payload = {
    v: 1,
    kind: 'schedule',
    deviceId: device.device_id,
    issuedAt,
    windows
  };
  const bytes = Buffer.from(JSON.stringify(payload), 'utf8');
  const payloadB64 = bytes.toString('base64');
  const signature = crypto.createHmac('sha256', device.device_secret).update(bytes).digest('hex');
  const windowsJson = JSON.stringify(windows);
  await pool.query(
    `INSERT INTO schedules (device_id,windows_json,payload_b64,signature,updated_at)
     VALUES (?,?,?,?,?)
     ON DUPLICATE KEY UPDATE windows_json=VALUES(windows_json),payload_b64=VALUES(payload_b64),
       signature=VALUES(signature),updated_at=VALUES(updated_at)`,
    [device.device_id, windowsJson, payloadB64, signature, issuedAt]);
  return { type: 'schedule', payload: payloadB64, signature, updatedAt: issuedAt, windows };
}

function httpsJson(url) {
  return new Promise((resolve, reject) => {
    const req = https.get(url, {
      family: 4,
      timeout: 10_000,
      headers: { 'User-Agent': 'tvguard-cloud/0.1' }
    }, res => {
      let data = '';
      res.setEncoding('utf8');
      res.on('data', chunk => { data += chunk; });
      res.on('end', () => {
        try { resolve(JSON.parse(data)); }
        catch (e) { reject(new Error('wechat api returned non-json status ' + res.statusCode)); }
      });
    });
    req.on('timeout', () => req.destroy(new Error('wechat api timeout')));
    req.on('error', reject);
  });
}

async function wechatOpenId(code) {
  if (MOCK_WECHAT) return { openid: 'mock-' + sha256(String(code || 'mock')).slice(0, 24) };
  if (!WX_APPID || !WX_SECRET) throw new Error('WX_APPID/WX_SECRET not configured');
  const url = new URL('https://api.weixin.qq.com/sns/jscode2session');
  url.searchParams.set('appid', WX_APPID);
  url.searchParams.set('secret', WX_SECRET);
  url.searchParams.set('js_code', code);
  url.searchParams.set('grant_type', 'authorization_code');
  let data;
  try {
    data = await httpsJson(url);
  } catch (e) {
    const cause = e && e.cause;
    e.message = 'wechat api connection failed: ' + (e.message || 'unknown') +
      (cause && cause.code ? ' (' + cause.code + ')' : '');
    throw e;
  }
  if (!data.openid) {
    const error = new Error(data.errmsg || 'code2Session failed');
    error.errcode = data.errcode;
    throw error;
  }
  return { openid: data.openid, unionid: data.unionid || null };
}

async function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', chunk => {
      size += chunk.length;
      if (size > MAX_BODY) { reject(new Error('body too large')); req.destroy(); return; }
      chunks.push(chunk);
    });
    req.on('end', () => {
      try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}')); }
      catch { reject(new Error('invalid json')); }
    });
    req.on('error', reject);
  });
}

function json(res, status, body) {
  const data = Buffer.from(JSON.stringify(body));
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': data.length,
    'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': 'authorization,content-type,x-device-id',
    'Access-Control-Allow-Methods': 'GET,POST,OPTIONS'
  });
  res.end(data);
}

async function handle(req, res) {
  if (req.method === 'OPTIONS') return json(res, 204, {});
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);

  if (req.method === 'GET' && (url.pathname === '/health' || url.pathname === '/')) {
    return json(res, 200, { ok: true, service: 'tvguard-cloud', version: SERVICE_VERSION, time: now() });
  }

  // Admin: successful binding statistics. Requires ADMIN_TOKEN.
  if (req.method === 'GET' && url.pathname === '/api/admin/bind-stats') {
    if (!ADMIN_TOKEN) return json(res, 503, { error: 'admin token not configured' });
    if (!adminAuthorized(req)) return json(res, 401, { error: 'admin unauthorized' });
    const from = parseTimeParam(url.searchParams.get('from'), false);
    const to = parseTimeParam(url.searchParams.get('to'), true);
    if (Number.isNaN(from) || Number.isNaN(to)) {
      return json(res, 400, { error: 'invalid from/to; use epoch ms or YYYY-MM-DD' });
    }
    if (from !== null && to !== null && from > to) {
      return json(res, 400, { error: 'from must be earlier than to' });
    }
    const groupBy = String(url.searchParams.get('groupBy') || 'day').toLowerCase();
    if (!['day', 'month', 'none'].includes(groupBy)) {
      return json(res, 400, { error: 'invalid groupBy; use day, month or none' });
    }
    const where = [];
    const params = [];
    if (from !== null) { where.push('bound_at >= ?'); params.push(from); }
    if (to !== null) { where.push('bound_at <= ?'); params.push(to); }
    const whereSql = where.length ? `WHERE ${where.join(' AND ')}` : '';
    const [summaryRows] = await pool.query(
      `SELECT COUNT(*) AS bindings,
        COUNT(DISTINCT openid) AS users,
        COUNT(DISTINCT device_id) AS devices,
        COUNT(DISTINCT CASE WHEN ip IS NOT NULL AND ip <> '' THEN ip END) AS ips
       FROM device_bind_events ${whereSql}`, params);
    const [currentRows] = await pool.query(
      "SELECT COUNT(*) AS devices, COUNT(DISTINCT openid) AS users FROM devices WHERE openid IS NOT NULL AND openid <> ''");
    const stats = [];
    if (groupBy !== 'none') {
      const periodExpr = groupBy === 'month'
        ? "strftime('%Y-%m', bound_at / 1000, 'unixepoch', '+8 hours')"
        : "strftime('%Y-%m-%d', bound_at / 1000, 'unixepoch', '+8 hours')";
      const [rows] = await pool.query(
        `SELECT ${periodExpr} AS period,
          COUNT(*) AS bindings,
          COUNT(DISTINCT openid) AS users,
          COUNT(DISTINCT device_id) AS devices,
          COUNT(DISTINCT CASE WHEN ip IS NOT NULL AND ip <> '' THEN ip END) AS ips
         FROM device_bind_events ${whereSql}
         GROUP BY period ORDER BY period`, params);
      for (const row of rows) {
        stats.push({
          period: row.period,
          bindings: Number(row.bindings || 0),
          users: Number(row.users || 0),
          devices: Number(row.devices || 0),
          ips: Number(row.ips || 0)
        });
      }
    }
    const summary = summaryRows[0] || {};
    const current = currentRows[0] || {};
    return json(res, 200, {
      ok: true,
      timezone: 'Asia/Shanghai',
      range: { from, to },
      groupBy,
      summary: {
        bindings: Number(summary.bindings || 0),
        users: Number(summary.users || 0),
        devices: Number(summary.devices || 0),
        ips: Number(summary.ips || 0),
        currentBoundUsers: Number(current.users || 0),
        currentBoundDevices: Number(current.devices || 0)
      },
      stats
    });
  }

  // Public homepage counter: aggregate numbers only, no IP/openid/details.
  if (req.method === 'GET' && url.pathname === '/api/public/stats') {
    const [currentRows] = await pool.query(
      "SELECT COUNT(*) AS devices, COUNT(DISTINCT openid) AS users FROM devices WHERE openid IS NOT NULL AND openid <> ''");
    const [totalRows] = await pool.query(
      `SELECT COUNT(*) AS bindings,
        COUNT(DISTINCT openid) AS users,
        COUNT(DISTINCT device_id) AS devices
       FROM device_bind_events`);
    const current = currentRows[0] || {};
    const total = totalRows[0] || {};
    return json(res, 200, {
      ok: true,
      currentUsers: Number(current.users || 0),
      currentDevices: Number(current.devices || 0),
      totalUsers: Number(total.users || 0),
      totalDevices: Number(total.devices || 0),
      totalBindings: Number(total.bindings || 0),
      updatedAt: now()
    });
  }

  // TV: register, get bind code + device credentials.
  if (req.method === 'POST' && url.pathname === '/api/device/register') {
    const body = await readJson(req);
    const deviceId = String(body.deviceId || '').trim();
    const name = String(body.name || 'Android TV').slice(0, 120);
    const appVersion = String(body.appVersion || '').slice(0, 60);
    if (!/^[A-Za-z0-9_-]{8,64}$/.test(deviceId)) {
      return json(res, 400, { error: 'invalid deviceId' });
    }
    const [existing] = await pool.query('SELECT * FROM devices WHERE device_id = ? LIMIT 1', [deviceId]);
    if (existing[0] && existing[0].bound_at > 0) {
      // A reinstall keeps the same deviceId. Tapping "generate binding code" on the TV is an
      // explicit rebind request: clear the old binding and its remote state, then issue a new
      // code. The TV itself is the only party that knows it is asking again (deviceId is derived
      // from the TV's Android ID), so do not require the old token, which is gone after reinstall.
      broadcast(deviceId, { type: 'unbound' });
      await deleteDeviceData(deviceId);
    }
    const token = randomToken(32);
    const secret = crypto.randomBytes(32).toString('hex');
    let bindCode;
    for (let i = 0; i < 5; i++) {
      bindCode = code6();
      const [conflict] = await pool.query('SELECT device_id FROM devices WHERE bind_code = ? LIMIT 1', [bindCode]);
      if (!conflict[0] || conflict[0].device_id === deviceId) break;
      bindCode = null;
    }
    if (!bindCode) return json(res, 503, { error: 'could not allocate bind code' });
    const createdAt = now();
    const bindExpires = createdAt + BIND_TTL_MS;
    await pool.query(
      `INSERT INTO devices (device_id,name,app_version,token_hash,device_secret,bind_code,bind_expires,created_at,last_seen)
       VALUES (?,?,?,?,?,?,?,?,?)
       ON DUPLICATE KEY UPDATE name=VALUES(name),app_version=VALUES(app_version),token_hash=VALUES(token_hash),
         device_secret=VALUES(device_secret),bind_code=VALUES(bind_code),bind_expires=VALUES(bind_expires),last_seen=VALUES(last_seen)`,
      [deviceId, name, appVersion, sha256(token), secret, bindCode, bindExpires, createdAt, createdAt]);
    return json(res, 200, {
      ok: true, deviceId, token, secret, bindCode, bindExpiresAt: bindExpires,
      apiVersion: 1, wsUrl: PUBLIC_WSS_URL
    });
  }

  // TV: poll bind/credential/grant state.
  if (req.method === 'GET' && url.pathname === '/api/device/status') {
    const device = await authenticateDevice(req);
    if (!device) return json(res, 401, { error: 'device unauthorized' });
    const grant = await currentGrant(device.device_id);
    const usage = await currentUsage(device.device_id);
    const pause = await currentPause(device.device_id);
    return json(res, 200, {
      ok: true,
      bound: Number(device.bound_at) > 0,
      deviceId: device.device_id,
      name: device.name,
      entitlementUntil: Number(device.entitlement_until),
      wsUrl: PUBLIC_WSS_URL,
      grant,
      usage,
      pause
    });
  }

  // TV: report local-network WebSocket endpoint for same-LAN screenshots.
  if (req.method === 'POST' && url.pathname === '/api/device/network') {
    const device = await authenticateDevice(req);
    if (!device) return json(res, 401, { error: 'device unauthorized' });
    const body = await readJson(req);
    const lanIps = normalizeLanIps(body.lanIps);
    let lanPort = Number(body.lanPort) || 0;
    if (!lanIps) return json(res, 400, { error: 'invalid lanIps' });
    if (!Number.isInteger(lanPort) || lanPort < 1 || lanPort > 65535) {
      return json(res, 400, { error: 'invalid lanPort' });
    }
    await pool.query(
      'UPDATE devices SET lan_ips=?, lan_port=?, lan_updated_at=? WHERE device_id=?',
      [JSON.stringify(lanIps), lanPort, now(), device.device_id]);
    return json(res, 200, { ok: true, lanIps, lanPort });
  }

  // TV: report aggregate usage telemetry (no content, no app names).
  if (req.method === 'POST' && url.pathname === '/api/device/telemetry') {
    const device = await authenticateDevice(req);
    if (!device) return json(res, 401, { error: 'device unauthorized' });
    const body = await readJson(req);
    await saveUsage(device.device_id, body || {});
    return json(res, 200, { ok: true });
  }

  // Mini program: exchange wx.login code for an API session.
  if (req.method === 'POST' && url.pathname === '/api/auth/login') {
    const body = await readJson(req);
    const wxOpenid = String(req.headers['x-wx-openid'] || '').trim();
    const wxUnionid = String(req.headers['x-wx-unionid'] || '').trim();
    let identity;
    if (wxOpenid) {
      // Injected by WeChat Cloud Run for wx.cloud.callContainer.
      identity = { openid: wxOpenid, unionid: wxUnionid || null };
    } else {
      const code = String(body.code || '').trim();
      if (!code) return json(res, 400, { error: 'missing code or X-WX-OPENID' });
      try { identity = await wechatOpenId(code); }
      catch (e) {
        console.error('wechat login failed', { errcode: e.errcode, errmsg: e.message, cause: e.cause && { code: e.cause.code, errno: e.cause.errno, syscall: e.cause.syscall, hostname: e.cause.hostname } });
        return json(res, 401, { error: e.message || 'wechat login failed' });
      }
    }
    const token = randomToken(32);
    const expiresAt = now() + SESSION_TTL_MS;
    await pool.query('INSERT INTO sessions (token_hash,openid,expires_at,created_at) VALUES (?,?,?,?)',
      [sha256(token), identity.openid, expiresAt, now()]);
    return json(res, 200, { ok: true, token, openid: identity.openid, expiresAt });
  }

  // Mini program: bind a TV to the current WeChat user.
  if (req.method === 'POST' && url.pathname === '/api/bind') {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const body = await readJson(req);
    const code = normalizeCode(body.code);
    if (!code) return json(res, 400, { error: 'missing bind code' });
    const [rows] = await pool.query(
      'SELECT * FROM devices WHERE bind_code = ? AND bind_expires > ? LIMIT 1', [code, now()]);
    const device = rows[0];
    if (!device) return json(res, 404, { error: '绑定码不存在或已过期' });
    if (Number(device.bound_at) > 0) return json(res, 409, { error: '设备已绑定' });
    const boundAt = now();
    await pool.query(
      'UPDATE devices SET openid=?, bound_at=?, bind_code=NULL, bind_expires=0 WHERE device_id=?',
      [session.openid, boundAt, device.device_id]);
    try {
      await pool.query(
        'INSERT INTO device_bind_events (event_id, device_id, openid, ip, source, bound_at) VALUES (?,?,?,?,?,?)',
        [randomToken(16), device.device_id, session.openid, clientIp(req), 'bind', boundAt]);
    } catch (error) {
      // Binding already succeeded; keep the response successful even if audit logging fails.
      console.error('failed to record bind event', error);
    }
    return json(res, 200, { ok: true, deviceId: device.device_id, name: device.name });
  }

  // Mini program: list my TVs.
  if (req.method === 'GET' && url.pathname === '/api/devices') {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const [rows] = await pool.query(
      'SELECT device_id,name,last_seen,entitlement_until,created_at,lan_ips,lan_port,lan_updated_at FROM devices WHERE openid=? ORDER BY created_at DESC',
      [session.openid]);
    const devices = [];
    for (const row of rows) {
      const active = await currentGrant(row.device_id);
      const usage = await currentUsage(row.device_id);
      const usageHistory = await currentUsageHistory(row.device_id);
      const pause = await currentPause(row.device_id);
      let lanIps = [];
      try {
        const parsed = JSON.parse(row.lan_ips || '[]');
        if (Array.isArray(parsed)) lanIps = parsed;
      } catch (ignored) {
      }
      devices.push({
        deviceId: row.device_id,
        name: row.name,
        online: (online.get(row.device_id) || new Set()).size > 0,
        lastSeen: Number(row.last_seen),
        entitlementUntil: Number(row.entitlement_until),
        lanIps,
        lanPort: Number(row.lan_port || 0),
        lanUpdatedAt: Number(row.lan_updated_at || 0),
        activeGrant: active ? { grantId: active.grantId, endAt: active.endAt } : null,
        usage: usage || null,
        usageHistory,
        pause: pause ? { pauseId: pause.pauseId, endAt: pause.endAt } : null
      });
    }
    return json(res, 200, { ok: true, devices });
  }

  // Mini program: unbind/remove a TV from the current WeChat user.
  const unbindMatch = url.pathname.match(/^\/api\/devices\/([A-Za-z0-9_-]{8,64})\/unbind$/);
  if (req.method === 'POST' && unbindMatch) {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const deviceId = unbindMatch[1];
    const [rows] = await pool.query(
      'SELECT device_id,name FROM devices WHERE device_id = ? AND openid = ? LIMIT 1',
      [deviceId, session.openid]);
    if (!rows[0]) return json(res, 404, { error: '设备不存在或不属于当前账号' });
    const name = rows[0].name;
    await deleteDeviceData(deviceId);
    broadcast(deviceId, { type: 'unbound' });
    return json(res, 200, { ok: true, deviceId, name });
  }

  // TV: local changes overwrite the cloud schedule (last writer wins).
  if (req.method === 'POST' && url.pathname === '/api/device/windows') {
    const device = await authenticateDevice(req);
    if (!device) return json(res, 401, { error: 'device unauthorized' });
    const body = await readJson(req);
    const windows = normalizeWindows(body.windows);
    if (!windows) return json(res, 400, { error: 'invalid windows' });
    const envelope = await makeSchedule(device, windows);
    const delivered = broadcast(device.device_id, envelope);
    return json(res, 200, { ok: true, windows, delivered });
  }

  // TV: seed the cloud schedule from local windows on first connection.
  if (req.method === 'POST' && url.pathname === '/api/device/windows/init') {
    const device = await authenticateDevice(req);
    if (!device) return json(res, 401, { error: 'device unauthorized' });
    const body = await readJson(req);
    const windows = normalizeWindows(body.windows);
    if (!windows) return json(res, 400, { error: 'invalid windows' });
    const [existing] = await pool.query('SELECT * FROM schedules WHERE device_id=? LIMIT 1', [device.device_id]);
    if (existing[0]) {
      let current = [];
      try { current = JSON.parse(existing[0].windows_json || '[]'); } catch { current = []; }
      return json(res, 200, { ok: true, windows: current, managed: true, initialized: false });
    }
    if (!windows.length) {
      return json(res, 200, { ok: true, windows: [], managed: false, initialized: false });
    }
    const envelope = await makeSchedule(device, windows);
    const delivered = broadcast(device.device_id, envelope);
    return json(res, 200, { ok: true, windows, managed: true, initialized: true, delivered });
  }

  // Mini program: read remote-managed allowed windows.
  const windowsMatch = url.pathname.match(/^\/api\/devices\/([A-Za-z0-9_-]{8,64})\/windows$/);
  if (req.method === 'GET' && windowsMatch) {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const deviceId = windowsMatch[1];
    const [rows] = await pool.query('SELECT * FROM devices WHERE device_id=? AND openid=? LIMIT 1',
      [deviceId, session.openid]);
    if (!rows[0]) return json(res, 404, { error: 'device not found' });
    const [scheduleRows] = await pool.query('SELECT * FROM schedules WHERE device_id=? LIMIT 1', [deviceId]);
    const row = scheduleRows[0];
    let windows = [];
    if (row) {
      try { windows = JSON.parse(row.windows_json || '[]'); } catch { windows = []; }
    }
    return json(res, 200, { ok: true, windows, managed: Boolean(row) });
  }

  if (req.method === 'PUT' && windowsMatch) {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const deviceId = windowsMatch[1];
    const [rows] = await pool.query('SELECT * FROM devices WHERE device_id=? AND openid=? LIMIT 1',
      [deviceId, session.openid]);
    const device = rows[0];
    if (!device) return json(res, 404, { error: 'device not found' });
    const body = await readJson(req);
    const windows = normalizeWindows(body.windows);
    if (!windows) return json(res, 400, { error: 'invalid windows' });
    const envelope = await makeSchedule(device, windows);
    const delivered = broadcast(deviceId, envelope);
    return json(res, 200, { ok: true, windows, delivered });
  }

  // Mini program: temporarily pause watching.
  const pauseMatch = url.pathname.match(/^\/api\/devices\/([A-Za-z0-9_-]{8,64})\/pause$/);
  if (req.method === 'POST' && pauseMatch) {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const deviceId = pauseMatch[1];
    const [rows] = await pool.query('SELECT * FROM devices WHERE device_id=? AND openid=? LIMIT 1',
      [deviceId, session.openid]);
    const device = rows[0];
    if (!device) return json(res, 404, { error: 'device not found' });
    if (REQUIRE_ENTITLEMENT && Number(device.entitlement_until) < now()) {
      return json(res, 402, { error: 'remote entitlement expired' });
    }
    const body = await readJson(req);
    const minutes = Math.max(1, Math.min(MAX_GRANT_MINUTES, Number(body.minutes) || 60));
    const message = String(body.message || '家长临时停用').slice(0, 200);
    const envelope = await makePause(device, minutes, message);
    const delivered = broadcast(deviceId, envelope);
    return json(res, 200, { ok: true, pauseId: envelope.pauseId, endAt: envelope.endAt, delivered });
  }

  const pauseCancelMatch = url.pathname.match(/^\/api\/devices\/([A-Za-z0-9_-]{8,64})\/pause\/cancel$/);
  if (req.method === 'POST' && pauseCancelMatch) {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const deviceId = pauseCancelMatch[1];
    const [rows] = await pool.query('SELECT * FROM devices WHERE device_id=? AND openid=? LIMIT 1',
      [deviceId, session.openid]);
    const device = rows[0];
    if (!device) return json(res, 404, { error: 'device not found' });
    const envelope = makeResume(device);
    await pool.query('DELETE FROM pauses WHERE device_id=?', [deviceId]);
    const delivered = broadcast(deviceId, envelope);
    return json(res, 200, { ok: true, delivered });
  }

  // Mini program: grant a temporary unlock.
  const grantMatch = url.pathname.match(/^\/api\/devices\/([A-Za-z0-9_-]{8,64})\/grant$/);
  if (req.method === 'POST' && grantMatch) {
    const session = await authenticateSession(req);
    if (!session) return json(res, 401, { error: 'session unauthorized' });
    const deviceId = grantMatch[1];
    const [rows] = await pool.query('SELECT * FROM devices WHERE device_id=? AND openid=? LIMIT 1',
      [deviceId, session.openid]);
    const device = rows[0];
    if (!device) return json(res, 404, { error: 'device not found' });
    if (REQUIRE_ENTITLEMENT && Number(device.entitlement_until) < now()) {
      return json(res, 402, { error: 'remote entitlement expired' });
    }
    const body = await readJson(req);
    const minutes = Math.max(1, Math.min(MAX_GRANT_MINUTES, Number(body.minutes) || 120));
    const message = String(body.message || '家长临时授权').slice(0, 200);
    const envelope = await makeGrant(device, minutes, message);
    const delivered = broadcast(deviceId, envelope);
    return json(res, 200, { ok: true, grantId: envelope.grantId, endAt: envelope.endAt, delivered });
  }

  // Mini program: revoke by issuing an immediate zero grant is intentionally not implemented;
  // close all connections and expire by setting endAt in a future revision.
  return json(res, 404, { error: 'not found' });
}

const server = http.createServer((req, res) => {
  handle(req, res).catch(error => {
    console.error('request failed', error);
    if (!res.headersSent) json(res, 500, { error: 'internal error' });
  });
});

const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 8192 });
wss.on('connection', ws => {
  let deviceId = null;
  const authTimer = setTimeout(() => { if (!deviceId) ws.close(4001, 'auth timeout'); }, 10_000);
  ws.on('message', async raw => {
    if (deviceId) return;
    let msg;
    try { msg = JSON.parse(raw.toString()); } catch { ws.close(4002, 'invalid json'); return; }
    if (msg.type !== 'auth' || msg.v !== 1) { ws.close(4003, 'auth required'); return; }
    const token = String(msg.token || '');
    const id = String(msg.deviceId || '');
    try {
      const [rows] = await pool.query('SELECT * FROM devices WHERE device_id=? LIMIT 1', [id]);
      const device = rows[0];
      if (!device || !safeEqual(device.token_hash, sha256(token)) || Number(device.bound_at) <= 0) {
        send(ws, { type: 'error', message: 'authentication failed' });
        ws.close(4003, 'authentication failed');
        return;
      }
      deviceId = id;
      clearTimeout(authTimer);
      if (!online.has(deviceId)) online.set(deviceId, new Set());
      online.get(deviceId).add(ws);
      await pool.query('UPDATE devices SET last_seen=? WHERE device_id=?', [now(), deviceId]);
      send(ws, { type: 'hello', v: 1, serverTime: now() });
      const grant = await currentGrant(deviceId);
      if (grant) send(ws, grant);
      const pause = await currentPause(deviceId);
      if (pause) {
        send(ws, pause);
      } else {
        // Clear a locally cached pause after an offline cancellation/expiry.
        send(ws, makeResume(device));
      }
      const schedule = await currentSchedule(deviceId);
      if (schedule) send(ws, schedule);
      else send(ws, { type: 'schedule_query' });
      console.log(`device online ${deviceId}; connections=${online.get(deviceId).size}`);
    } catch (e) {
      console.error('ws auth failed', e);
      ws.close(1011, 'server error');
    }
  });
  ws.on('close', () => {
    clearTimeout(authTimer);
    if (deviceId && online.has(deviceId)) {
      online.get(deviceId).delete(ws);
      if (online.get(deviceId).size === 0) online.delete(deviceId);
    }
  });
  ws.on('error', () => {});
});

initDb()
  .then(() => server.listen(PORT, '0.0.0.0', () => {
    console.log(`tvguard cloud listening on :${PORT}`);
    console.log(`wss public url: ${PUBLIC_WSS_URL}`);
  }))
  .catch(error => { console.error('database init failed', error); process.exit(1); });
