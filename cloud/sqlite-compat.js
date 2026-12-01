'use strict';
/**
 * sqlite-compat.js —— 最小化的 mysql2/promise 兼容层
 *
 * 让现有后端（`mysql.createPool(url)` + `pool.query(sql, params)`）零改动跑在 SQLite 上。
 *
 * 用法（后端入口顶部替换两行）：
 *   - const mysql = require('mysql2/promise');
 *   - const pool = mysql.createPool(process.env.MYSQL_URL);
 *   + const mysql = require('./sqlite-compat');
 *   + const pool = mysql.createPool(process.env.SQLITE_URL || 'sqlite:./data/app.db');
 *
 * 已处理 MySQL 方言差异：
 *   · ENGINE=InnoDB DEFAULT CHARSET=utf8mb4  → 删除
 *   · 行内 KEY idx (col) / UNIQUE KEY        → 拆成独立 CREATE INDEX
 *   · INSERT ... ON DUPLICATE KEY UPDATE     → ON CONFLICT DO UPDATE SET + excluded.col
 *   · NOW()                                   → datetime('now')
 *   · AUTO_INCREMENT                          → AUTOINCREMENT（仅 INTEGER PRIMARY KEY 合法）
 *
 * 驱动优先 Node 内置 node:sqlite（Node >= 22.5，24+ 稳定），否则回退 better-sqlite3。
 */

const fs = require('node:fs');
const path = require('node:path');

let DatabaseSync = null;
let BetterSqlite3 = null;
try {
  ({ DatabaseSync } = require('node:sqlite'));
} catch (_) {
  try {
    BetterSqlite3 = require('better-sqlite3');
  } catch (e) {
    throw new Error(
      'SQLite 驱动不可用：请使用 Node >= 22.5（内置 node:sqlite），或 npm i better-sqlite3'
    );
  }
}

const CREATE_TABLE_RE = /^\s*CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?["'`]?([A-Za-z0-9_]+)["'`]?/i;
const KEY_LINE_RE = /^[ \t]*(UNIQUE\s+)?(?:KEY|INDEX)\s+["'`]?([A-Za-z0-9_]+)["'`]?\s*\(([^)]*)\)[ \t]*,?[ \t]*$/gim;
const AUTOINC_RE = /\b(INT|BIGINT|SMALLINT|MEDIUMINT|TINYINT)\s*(\(\s*\d+\s*\))?[^,]*?\bAUTO_INCREMENT\b/gi;

/**
 * 解析 CREATE TABLE，返回：可执行 DDL + 需要单独创建的索引
 */
function splitDdl(sql) {
  const m = String(sql).match(CREATE_TABLE_RE);
  if (!m) return { ddl: String(sql), indexes: [] };

  const table = m[1];
  const indexes = [];

  // 1) 收集并移除行内 KEY 定义
  let ddl = String(sql).replace(KEY_LINE_RE, (whole, uniq, name, cols) => {
    indexes.push({
      table,
      name: `idx_${table}_${name}`.replace(/\s+/g, '_'),
      unique: Boolean(uniq),
      cols: cols.trim(),
    });
    return '';
  });

  // 2) 清理因删除产生的悬空逗号：,) 或 ,\n)
  ddl = ddl.replace(/,\s*\)/g, ')');

  // 3) 去掉表选项
  ddl = ddl.replace(/\s*\)\s*ENGINE\s*=\s*\w+(\s+DEFAULT)?\s+CHARSET\s*=\s*\w+/gi, ')');
  ddl = ddl.replace(/\s*ENGINE\s*=\s*\w+/gi, '');
  ddl = ddl.replace(/\s+DEFAULT\s+CHARSET\s*=\s*\w+/gi, '');

  // 4) AUTO_INCREMENT 兼容（SQLite 只允许 INTEGER PRIMARY KEY AUTOINCREMENT）
  if (/AUTO_INCREMENT/i.test(ddl)) {
    ddl = ddl.replace(AUTOINC_RE, 'INTEGER PRIMARY KEY AUTOINCREMENT');
    ddl = ddl.replace(/\bINTEGER\s+PRIMARY\s+KEY\s+AUTOINCREMENT\s+PRIMARY\s+KEY\b/gi, 'INTEGER PRIMARY KEY AUTOINCREMENT');
  }

  return { ddl, indexes };
}

/** 非 DDL 语句的方言翻译 */
function translateDml(sql) {
  let s = String(sql);

  if (/ON\s+DUPLICATE\s+KEY\s+UPDATE/i.test(s)) {
    s = s.replace(/ON\s+DUPLICATE\s+KEY\s+UPDATE/gi, 'ON CONFLICT DO UPDATE SET ');
    s = s.replace(/VALUES\s*\(\s*([A-Za-z0-9_]+)\s*\)/gi, 'excluded.$1');
  }

  s = s.replace(/\bNOW\s*\(\s*\)/gi, "datetime('now')");
  return s;
}

function resolvePathFromUrl(url) {
  const raw = String(url || '').trim();
  if (!raw) throw new Error('SQLITE_URL 为空');
  const m = raw.match(/^sqlite:(?:\/\/)?(.+)$/i);
  const p = m ? m[1] : raw;
  return path.isAbsolute(p) ? p : path.resolve(process.cwd(), p);
}

class SqlitePool {
  constructor(url) {
    this.file = resolvePathFromUrl(url);
    fs.mkdirSync(path.dirname(this.file), { recursive: true });

    if (DatabaseSync) {
      this.db = new DatabaseSync(this.file);
      this.db.exec('PRAGMA journal_mode = WAL;');
      this.db.exec('PRAGMA synchronous = NORMAL;');
      this.db.exec('PRAGMA busy_timeout = 5000;');
      this.db.exec('PRAGMA foreign_keys = ON;');
    } else {
      this.db = new BetterSqlite3(this.file);
      this.db.pragma('journal_mode = WAL');
      this.db.pragma('synchronous = NORMAL');
      this.db.pragma('busy_timeout = 5000');
      this.db.pragma('foreign_keys = ON');
    }
  }

  _execSql(text, args) {
    if (DatabaseSync) {
      const stmt = this.db.prepare(text);
      const cols = typeof stmt.columns === 'function' ? stmt.columns() : [];
      if (cols && cols.length > 0) return { rows: stmt.all(...args) };
      const info = stmt.run(...args);
      return { info: { affectedRows: Number(info.changes), insertId: Number(info.lastInsertRowid) } };
    }
    const stmt = this.db.prepare(text);
    if (stmt.reader) return { rows: stmt.all(...args) };
    const info = stmt.run(...args);
    return { info: { affectedRows: info.changes, insertId: Number(info.lastInsertRowid) } };
  }

  async query(sql, params = []) {
    const args = Array.isArray(params) ? params : [params];
    const raw = String(sql);

    // 建表：拆分索引后逐条执行
    if (CREATE_TABLE_RE.test(raw)) {
      const { ddl, indexes } = splitDdl(raw);
      this._execSql(ddl, []);
      for (const idx of indexes) {
        const uniq = idx.unique ? 'UNIQUE ' : '';
        this._execSql(
          `CREATE ${uniq}INDEX IF NOT EXISTS ${idx.name} ON ${idx.table} (${idx.cols})`,
          []
        );
      }
      return [{ affectedRows: 0 }];
    }

    const res = this._execSql(translateDml(raw), args);
    if (res.rows) return [res.rows];
    return [res.info];
  }

  async execute(sql, params = []) {
    return this.query(sql, params);
  }

  async tx(fn) {
    this.db.exec('BEGIN');
    try {
      const out = await fn(this);
      this.db.exec('COMMIT');
      return out;
    } catch (e) {
      try { this.db.exec('ROLLBACK'); } catch (_) {}
      throw e;
    }
  }

  async end() {
    try { this.db.close(); } catch (_) {}
  }
}

function createPool(url) {
  return new SqlitePool(url);
}

module.exports = { createPool, splitDdl, translateDml, SqlitePool };
