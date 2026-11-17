/**
 * Minimal ADB-over-TCP client for WeChat mini program (experimental).
 * Supports RSA authentication and `shell:pm install -S <size>` streaming.
 */
const adbkey = require('./adbkey');

// jsrsasign expects navigator in its RSA feature detection.
if (typeof navigator === 'undefined') {
  try {
    globalThis.navigator = { appName: 'Netscape' };
  } catch (e) {
    // Older JS engines: best effort only.
  }
}
const jsrsasign = require('./jsrsasign-all-min');
const KJUR = jsrsasign.KJUR;

const CMD = {
  CNXN: 0x4e584e43,
  AUTH: 0x48545541,
  OPEN: 0x4e45504f,
  OKAY: 0x59414b4f,
  WRTE: 0x45545257,
  CLSE: 0x45534c43
};
const AUTH_TOKEN = 1;
const AUTH_SIGNATURE = 2;
const AUTH_PUBLIC_KEY = 3;
const MAX_DATA = 256 * 1024;

function stringToBytes(text) {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i += 1) out[i] = text.charCodeAt(i) & 0xff;
  return out;
}

function bytesToHex(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i += 1) {
    s += (bytes[i] < 16 ? '0' : '') + bytes[i].toString(16);
  }
  return s;
}

function hexToBytes(hex) {
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i += 1) {
    out[i] = parseInt(hex.substr(i * 2, 2), 16);
  }
  return out;
}

function concatBytes(a, b) {
  const out = new Uint8Array(a.length + b.length);
  out.set(a, 0);
  out.set(b, a.length);
  return out;
}

function checksum(bytes) {
  let sum = 0;
  for (let i = 0; i < bytes.length; i += 1) sum = (sum + bytes[i]) >>> 0;
  return sum;
}

function packet(command, arg0, arg1, payload) {
  const data = payload instanceof Uint8Array ? payload : new Uint8Array(payload || 0);
  const buffer = new ArrayBuffer(24 + data.length);
  const view = new DataView(buffer);
  view.setUint32(0, command >>> 0, true);
  view.setUint32(4, arg0 >>> 0, true);
  view.setUint32(8, arg1 >>> 0, true);
  view.setUint32(12, data.length, true);
  view.setUint32(16, checksum(data), true);
  view.setUint32(20, (command ^ 0xffffffff) >>> 0, true);
  new Uint8Array(buffer, 24).set(data);
  return buffer;
}

function decodeUtf8(bytes) {
  if (typeof TextDecoder !== 'undefined') {
    try { return new TextDecoder('utf-8').decode(bytes); } catch (e) {}
  }
  let out = '';
  for (let i = 0; i < bytes.length; i += 1) {
    const c = bytes[i];
    if (c < 0x80) out += String.fromCharCode(c);
    else if (c >= 0xc0 && c < 0xe0 && i + 1 < bytes.length) {
      out += String.fromCharCode(((c & 0x1f) << 6) | (bytes[i + 1] & 0x3f));
      i += 1;
    } else if (c >= 0xe0 && c < 0xf0 && i + 2 < bytes.length) {
      out += String.fromCharCode(((c & 0x0f) << 12) | ((bytes[i + 1] & 0x3f) << 6) | (bytes[i + 2] & 0x3f));
      i += 2;
    } else {
      out += '?';
    }
  }
  return out;
}

class AdbClient {
  constructor(options) {
    options = options || {};
    this.onLog = options.onLog || function () {};
    this.socket = null;
    this.recv = new Uint8Array(0);
    this.ready = false;
    this.closed = false;
    this.nextLocalId = 1;
    this.localId = 0;
    this.remoteId = 0;
    this.authStep = 0;
    this.output = '';
    this.serviceClosed = false;
    this.okayWait = null;
    this.closeWait = null;
    this.connectResolve = null;
    this.connectReject = null;
    this.connectTimer = null;
    this.connectHost = '';
  }

  log(message) {
    this.onLog(String(message || ''));
  }

  connect(host, port) {
    if (!wx.createTCPSocket) {
      return Promise.reject(new Error('当前微信基础库不支持 TCPSocket'));
    }
    this.connectHost = host;
    this.port = Number(port) || 5555;
    this.socket = wx.createTCPSocket();
    this.socket.onConnect(() => {
      this.log('TCP 已连接，开始 ADB 握手…');
      this.send(CMD.CNXN, 0x01000000, MAX_DATA, stringToBytes('host::\0'));
    });
    this.socket.onMessage((res) => {
      let bytes = res && res.message;
      if (typeof bytes === 'string') bytes = stringToBytes(bytes);
      if (bytes) this.onData(new Uint8Array(bytes));
    });
    this.socket.onError((err) => {
      this.fail(new Error('TCP 错误：' + ((err && (err.errMsg || err.message)) || 'unknown')));
    });
    this.socket.onClose(() => {
      if (!this.ready) this.fail(new Error('电视关闭了连接（可能未允许调试）'));
      this.closed = true;
    });
    return new Promise((resolve, reject) => {
      this.connectResolve = resolve;
      this.connectReject = reject;
      this.connectTimer = setTimeout(() => {
        this.fail(new Error('连接超时。请确认电视 ADB 调试已打开，手机和电视在同一局域网'));
      }, 16000);
      this.socket.connect({ address: host, port: this.port, timeout: 15000 });
    });
  }

  send(command, arg0, arg1, payload) {
    if (!this.socket || this.closed) return;
    try {
      this.socket.write(packet(command, arg0, arg1, payload));
    } catch (e) {
      this.fail(new Error('发送 ADB 数据失败：' + (e.message || e)));
    }
  }

  onData(data) {
    this.recv = concatBytes(this.recv, data);
    while (this.recv.length >= 24) {
      const view = new DataView(this.recv.buffer, this.recv.byteOffset, this.recv.byteLength);
      const command = view.getUint32(0, true);
      const arg0 = view.getUint32(4, true);
      const arg1 = view.getUint32(8, true);
      const length = view.getUint32(12, true);
      if (this.recv.length < 24 + length) return;
      const payload = this.recv.slice(24, 24 + length);
      this.recv = this.recv.slice(24 + length);
      this.handlePacket(command, arg0, arg1, payload);
    }
  }

  handlePacket(command, arg0, arg1, payload) {
    if (command === CMD.CNXN) {
      this.ready = true;
      if (this.connectTimer) clearTimeout(this.connectTimer);
      this.connectTimer = null;
      this.log('ADB 握手完成');
      if (this.connectResolve) {
        const resolve = this.connectResolve;
        this.connectResolve = null;
        this.connectReject = null;
        resolve();
      }
      return;
    }
    if (command === CMD.AUTH) {
      if (arg1 === AUTH_TOKEN) {
        if (this.authStep === 0) {
          this.authStep = 1;
          this.log('电视要求调试授权，正在签名…');
          try {
            const signature = new KJUR.crypto.Signature({ alg: 'SHA1withRSA' });
            signature.init(adbkey.privateKeyPem);
            signature.updateHex(bytesToHex(payload));
            const sig = hexToBytes(signature.sign());
            this.send(CMD.AUTH, 0, AUTH_SIGNATURE, sig);
            this.log('已发送签名，请看电视是否弹出“允许调试”…');
          } catch (e) {
            this.fail(new Error('RSA 签名失败：' + (e.message || e)));
          }
        } else if (this.authStep === 1) {
          this.authStep = 2;
          this.log('电视未识别密钥，发送公钥，请用遥控器允许调试');
          this.send(CMD.AUTH, 0, AUTH_PUBLIC_KEY,
            stringToBytes(adbkey.publicKeyLine + '\0'));
        } else {
          this.fail(new Error('电视拒绝调试授权。请在电视上允许调试后重试'));
        }
      }
      return;
    }
    if (command === CMD.OKAY) {
      if (this.okayWait) {
        const waiter = this.okayWait;
        this.okayWait = null;
        clearTimeout(waiter.timer);
        waiter.resolve({ arg0, arg1 });
      }
      return;
    }
    if (command === CMD.WRTE) {
      if (this.remoteId) {
        this.output += decodeUtf8(payload);
        this.send(CMD.OKAY, this.localId, this.remoteId, new Uint8Array(0));
      }
      return;
    }
    if (command === CMD.CLSE) {
      this.serviceClosed = true;
      if (this.closeWait) {
        const waiter = this.closeWait;
        this.closeWait = null;
        clearTimeout(waiter.timer);
        waiter.resolve();
      }
      return;
    }
  }

  fail(error) {
    if (this.connectTimer) clearTimeout(this.connectTimer);
    this.connectTimer = null;
    if (this.connectReject) {
      const reject = this.connectReject;
      this.connectResolve = null;
      this.connectReject = null;
      reject(error);
    } else {
      this.log('错误：' + (error.message || error));
    }
    if (this.socket) {
      try { this.socket.close(); } catch (e) {}
    }
  }

  waitOkay(timeoutMs) {
    return new Promise((resolve, reject) => {
      if (this.okayWait) {
        reject(new Error('ADB 状态忙'));
        return;
      }
      const timer = setTimeout(() => {
        this.okayWait = null;
        reject(new Error('等待电视响应超时'));
      }, timeoutMs || 15000);
      this.okayWait = { resolve, reject, timer };
    });
  }

  async openService(service) {
    const localId = this.nextLocalId++;
    this.localId = localId;
    this.remoteId = 0;
    this.serviceClosed = false;
    const wait = this.waitOkay(15000);
    this.send(CMD.OPEN, localId, 0, stringToBytes(service + '\0'));
    const result = await wait;
    this.remoteId = result.arg0;
    return result.arg0;
  }

  async writeChunk(chunk) {
    const wait = this.waitOkay(30000);
    this.send(CMD.WRTE, this.localId, this.remoteId, new Uint8Array(chunk));
    await wait;
  }

  async closeService() {
    if (!this.localId) return;
    if (this.serviceClosed) {
      this.serviceClosed = false;
      return;
    }
    const wait = new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('等待安装结果超时')), 120000);
      this.closeWait = { resolve, reject, timer };
    });
    this.send(CMD.CLSE, this.localId, this.remoteId, new Uint8Array(0));
    if (this.serviceClosed) {
      // Device closed before the CLSE packet was sent.
      if (this.closeWait) {
        clearTimeout(this.closeWait.timer);
        const waiter = this.closeWait;
        this.closeWait = null;
        waiter.resolve();
      }
      this.serviceClosed = false;
      return;
    }
    await wait;
  }

  async execCommand(command) {
    this.output = '';
    await this.openService('exec:' + command);
    // Give short commands a moment to emit their stdout before closing stdin.
    await new Promise((resolve) => setTimeout(resolve, 600));
    await this.closeService();
    return this.output;
  }

  async installApk(data, onProgress) {
    if (!this.ready) throw new Error('尚未连接电视');
    const size = data.byteLength;
    this.output = '';
    this.log('打开安装通道（exec），APK 大小 ' + size + ' 字节');
    await this.openService('exec:pm install -r -g -S ' + size);
    const chunkSize = 64 * 1024;
    let offset = 0;
    while (offset < size) {
      const end = Math.min(offset + chunkSize, size);
      await this.writeChunk(new Uint8Array(data, offset, end - offset));
      offset = end;
      if (onProgress) onProgress(offset, size);
    }
    this.log('APK 发送完成，等待电视安装结果…');
    await this.closeService();
    const installOutput = this.output || '';
    const verify = await this.execCommand('pm path com.muyang.tvguard');
    return installOutput + (verify ? '\n' + verify : '');
  }

  disconnect() {
    this.closed = true;
    if (this.socket) {
      try { this.socket.close(); } catch (e) {}
    }
  }
}

module.exports = { AdbClient };
