const { AdbClient } = require('../../lib/adb');

Page({
  data: {
    ip: '',
    port: '5555',
    connected: false,
    connecting: false,
    installing: false,
    status: '未连接',
    statusClass: '',
    log: '准备就绪。请先打开电视 ADB 调试。',
    progress: 0,
    scrollTop: 0
  },

  onLoad() {
    this.adb = null;
  },

  onUnload() {
    if (this.adb) this.adb.disconnect();
  },

  onIpInput(e) {
    this.setData({ ip: e.detail.value });
  },

  onPortInput(e) {
    this.setData({ port: e.detail.value });
  },

  appendLog(line) {
    const text = this.data.log + '\n' + line;
    this.setData({ log: text, scrollTop: 999999 });
  },

  setStatus(text, statusClass) {
    this.setData({ status: text, statusClass: statusClass || '' });
  },

  async connect() {
    const ip = (this.data.ip || '').trim();
    const port = Number(this.data.port) || 5555;
    if (!ip) {
      this.setStatus('请输入电视 IP', 'err');
      return;
    }
    if (this.adb) this.adb.disconnect();
    this.setData({ connected: false, connecting: true, progress: 0 });
    this.setStatus('正在连接电视…', 'wait');
    this.appendLog('连接 ' + ip + ':' + port);
    const adb = new AdbClient({
      onLog: (line) => this.appendLog(line)
    });
    this.adb = adb;
    try {
      await adb.connect(ip, port);
      this.setData({ connected: true, connecting: false });
      this.setStatus('已连接电视', 'ok');
    } catch (e) {
      this.setData({ connected: false, connecting: false });
      this.setStatus('连接失败', 'err');
      this.appendLog('错误：' + (e.message || e));
    }
  },

  chooseApk() {
    if (!this.adb || !this.data.connected) {
      this.setStatus('请先连接电视', 'err');
      return;
    }
    wx.chooseMessageFile({
      count: 1,
      type: 'file',
      success: (res) => {
        const file = res.tempFiles && res.tempFiles[0];
        if (!file) return;
        if (!/\.apk$/i.test(file.name || '')) {
          this.setStatus('请选择 .apk 文件', 'err');
          return;
        }
        this.appendLog('已选择：' + file.name + '（' + file.size + ' 字节）');
        this.installFile(file);
      },
      fail: (err) => {
        if (err && /cancel/i.test(err.errMsg || '')) return;
        this.setStatus('选择文件失败', 'err');
        this.appendLog('选择文件失败：' + ((err && err.errMsg) || ''));
      }
    });
  },

  installFile(file) {
    const fs = wx.getFileSystemManager();
    this.setData({ installing: true, progress: 0 });
    this.setStatus('正在读取 APK…', 'wait');
    try { wx.setKeepScreenOn({ keepScreenOn: true }); } catch (e) {}
    fs.readFile({
      filePath: file.path || file.tempFilePath,
      success: async (res) => {
        try {
          this.setStatus('正在发送 APK…', 'wait');
          const buffer = res.data instanceof ArrayBuffer ? res.data : res.data.buffer;
          const output = await this.adb.installApk(buffer, (sent, total) => {
            const percent = Math.min(99, Math.floor(sent * 100 / total));
            this.setData({ progress: percent });
          });
          this.setData({ installing: false, progress: 100 });
          try { wx.setKeepScreenOn({ keepScreenOn: false }); } catch (e) {}
          if (/Success|package:/i.test(output || '')) {
            this.setStatus('安装完成', 'ok');
            this.appendLog('安装完成。请在电视上打开 TVGuard 设置密码。');
          } else {
            this.setStatus('安装结束，请查看日志', 'err');
            this.appendLog('电视返回：' + (output || '(无输出)'));
          }
        } catch (e) {
          this.setData({ installing: false });
          try { wx.setKeepScreenOn({ keepScreenOn: false }); } catch (e) {}
          this.setStatus('安装失败', 'err');
          this.appendLog('安装错误：' + (e.message || e));
        }
      },
      fail: (err) => {
        this.setData({ installing: false });
        try { wx.setKeepScreenOn({ keepScreenOn: false }); } catch (e) {}
        this.setStatus('读取 APK 失败', 'err');
        this.appendLog('读取失败：' + ((err && err.errMsg) || ''));
      }
    });
  }
});
