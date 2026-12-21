const app = getApp();
const SUPPORT_EMAIL = 'david0506@qq.com';
function request(path, options = {}) {
  return app.request(path, options);
}


Page({
  data: {
    bindCode: '',
    manualBindOpen: false,
    devices: [],
    busy: false,
    message: '',
    selectedDeviceIndex: 0,
    windowDeviceId: '',
    windowDeviceName: '',
    windows: [],
    windowsLoading: false,
    windowsError: '',
    supportOpen: false,
    bindPanelOpen: false,
    supportEmail: SUPPORT_EMAIL,
    rewardAvailable: false,
    screenshotOpen: false,
    screenshotLoading: false,
    screenshotPath: '',
    screenshotError: ''
  },

  onLoad() {
    // 分享入口只放在右上角菜单，不在页面里放按钮。
    wx.showShareMenu({
      withShareTicket: true,
      menus: ['shareAppMessage', 'shareTimeline']
    });
    const sdk = String((wx.getSystemInfoSync() || {}).SDKVersion || '0');
    this.setData({ rewardAvailable: compareVersion(sdk, '3.17.5') >= 0 });
    if (typeof wx.onNetworkStatusChange === 'function') {
      wx.onNetworkStatusChange(() => {
        if (this.data.devices && this.data.devices.length) {
          this.refreshScreenshotAvailability();
        }
      });
    }
  },

  onUnload() {
    const req = this._captureRequest;
    if (req) {
      req.finished = true;
      if (req.timer) clearTimeout(req.timer);
      if (req.socket) {
        try { req.socket.close(); } catch (err) {}
      }
    }
    this._captureRequest = null;
    this._captureBusy = false;
  },

  onShow() {
    this.ensureLoginThenLoad();
  },

  retryLoad() {
    this.setData({ message: '' });
    this.ensureLoginThenLoad();
  },

  async ensureLoginThenLoad() {
    try {
      await app.login();
      await this.loadDevices();
    } catch (e) {
      this.setData({ message: e.message || '云服务暂不可用，请手动重试' });
    }
  },

  onCodeInput(e) {
    this.setData({ bindCode: (e.detail.value || '').toUpperCase() });
  },

  toggleManualBind() {
    this.setData({ manualBindOpen: !this.data.manualBindOpen, message: '' });
  },

  openBindPanel() {
    this.setData({ bindPanelOpen: true, manualBindOpen: false, message: '' });
    wx.pageScrollTo({ scrollTop: 0, duration: 200 });
  },

  closeBindPanel() {
    this.setData({ bindPanelOpen: false, manualBindOpen: false, bindCode: '', message: '' });
  },

  async loadDevices() {
    try {
      await app.login();
      const data = await request('/api/devices');
      const devices = (data.devices || []).map((d) => {
        const activeGrant = d.activeGrant ? {
          endAt: d.activeGrant.endAt,
          endText: formatDate(d.activeGrant.endAt),
          remainingText: formatDurationMs(Math.max(0, d.activeGrant.endAt - Date.now()))
        } : null;
        const pause = d.pause ? {
          endAt: d.pause.endAt,
          endText: formatDate(d.pause.endAt),
          remainingText: formatDurationMs(Math.max(0, d.pause.endAt - Date.now()))
        } : null;
        const screenMs = d.usage ? Math.max(0, Number(d.usage.todayScreenMs) || 0) : 0;
        const unlockedMs = d.usage ? Math.max(0, Number(d.usage.todayUnlockedMs) || 0) : 0;
        const historyRaw = Array.isArray(d.usageHistory) ? d.usageHistory : [];
        const historyByDay = {};
        for (const h of historyRaw) {
          if (h && h.dayKey) historyByDay[h.dayKey] = h;
        }
        const today = new Date();
        const todayKey = formatDayKey(today);
        const history = [];
        for (let offset = -6; offset <= 0; offset += 1) {
          const day = new Date(today.getFullYear(), today.getMonth(), today.getDate() + offset);
          const dayKey = formatDayKey(day);
          const raw = historyByDay[dayKey];
          history.push({
            dayKey,
            label: `${dayKey.slice(4, 6)}-${dayKey.slice(6, 8)}`,
            screenText: formatDurationMs(raw ? raw.screenMs : 0),
            screenMs: Math.max(0, Number(raw && raw.screenMs) || 0),
            isToday: dayKey === todayKey
          });
        }
        const historyMax = Math.max(1, ...history.map((h) => h.screenMs));
        for (const h of history) {
          h.height = Math.max(4, Math.round((h.screenMs * 100) / historyMax));
          h.barStyle = `height:${h.height}%;`;
        }
        const historyTotal = history.reduce((sum, h) => sum + h.screenMs, 0);
        const usage = d.usage ? {
          screenText: formatDurationMs(screenMs),
          unlockedText: formatDurationMs(unlockedMs),
          uptimeText: formatDurationMs(d.usage.uptimeMs),
          reportedText: formatDateTime(d.usage.reportedAt),
          unlockedMs,
          watchRatio: unlockedMs > 0 ? Math.min(100, Math.round(screenMs * 100 / unlockedMs)) : 0,
          ratioStyle: `width:${unlockedMs > 0 ? Math.min(100, Math.round(screenMs * 100 / unlockedMs)) : 0}%;`,
          history,
          historyTotalText: formatDurationMs(historyTotal)
        } : null;
        return decorateDevice({
          ...d,
          name: d.name || '电视',
          displayName: d.name || '电视',
          activeGrant,
          pause,
          usage,
          screenshotAvailable: false,
          screenshotHint: '正在检查电视连接…'
        }, null);
      });
      let selectedDeviceIndex = 0;
      if (devices.length) {
        const previousId = this.data.windowDeviceId;
        const previousIndex = devices.findIndex((d) => d.deviceId === previousId);
        if (previousIndex >= 0) {
          selectedDeviceIndex = previousIndex;
        } else if (this.data.selectedDeviceIndex < devices.length) {
          selectedDeviceIndex = this.data.selectedDeviceIndex;
        }
      }
      this.setData({ devices, message: '', selectedDeviceIndex });
      this.refreshScreenshotAvailability();
      this.loadWindowsForSelected();
    } catch (e) {
      this.setData({ message: e.message || '加载设备失败，请手动重试' });
    }
  },

  async loadWindowsForSelected() {
    const devices = this.data.devices || [];
    const index = Math.min(Math.max(0, this.data.selectedDeviceIndex || 0),
      Math.max(0, devices.length - 1));
    const device = devices[index];
    if (!device) {
      this.setData({
        windows: [],
        windowsLoading: false,
        windowsError: '',
        windowDeviceId: '',
        windowDeviceName: ''
      });
      return;
    }
    this.setData({
      windowsLoading: true,
      windowsError: '',
      windowDeviceId: device.deviceId,
      windowDeviceName: device.name || '电视'
    });
    try {
      const data = await request(`/api/devices/${device.deviceId}/windows`);
      if (this.data.windowDeviceId !== device.deviceId) return;
      const windows = (data.windows || []).map((w) => ({
        days: w.days,
        start: w.start,
        end: w.end,
        daysText: daysText(w.days)
      }));
      const devices = this.data.devices.slice();
      if (devices[index]) {
        devices[index] = decorateDevice(devices[index], windows);
      }
      this.setData({ windows, windowsLoading: false, devices });
    } catch (e) {
      if (this.data.windowDeviceId !== device.deviceId) return;
      const devices = this.data.devices.slice();
      if (devices[index]) {
        devices[index] = { ...devices[index], windowSummary: '加载失败' };
      }
      this.setData({
        windows: [],
        windowsLoading: false,
        windowsError: e.message || '允许时段加载失败',
        devices
      });
    }
  },

  onWindowDeviceChange(e) {
    this.setData({ selectedDeviceIndex: Number(e.detail.value) || 0 });
    this.loadWindowsForSelected();
  },

  manageSelectedWindows() {
    const devices = this.data.devices || [];
    const device = devices[this.data.selectedDeviceIndex];
    if (device) {
      this.openWindowsFor(device.deviceId, device.name);
    }
  },

  manageDeviceWindows(e) {
    const { id, name } = e.currentTarget.dataset;
    if (id) this.openWindowsFor(id, name);
  },

  scanBind() {
    wx.scanCode({
      onlyFromCamera: true,
      scanType: ['qrCode'],
      success: (res) => {
        const code = parseBindCode(res.result || '');
        if (!code) {
          wx.showToast({ title: '二维码不是电视绑定码', icon: 'none' });
          return;
        }
        this.setData({ bindCode: code, manualBindOpen: false });
        this.bindDevice();
      },
      fail: () => {
        wx.showToast({ title: '未完成扫码', icon: 'none' });
      }
    });
  },

  async bindDevice() {
    const code = (this.data.bindCode || '').trim().toUpperCase();
    if (!code) {
      this.setData({ message: '请输入电视上的绑定码' });
      return;
    }
    this.setData({ busy: true, message: '' });
    try {
      await app.login();
      await request('/api/bind', { method: 'POST', data: { code } });
      this.setData({ bindCode: '', manualBindOpen: false, bindPanelOpen: false, message: '' });
      wx.showToast({ title: '绑定成功', icon: 'success' });
      await this.loadDevices();
    } catch (e) {
      this.setData({ message: e.message || '绑定失败' });
    } finally {
      this.setData({ busy: false });
    }
  },

  openWindowsFor(deviceId, name) {
    wx.navigateTo({
      url: `/pages/windows/windows?deviceId=${encodeURIComponent(deviceId)}&name=${encodeURIComponent(name || '电视')}`
    });
  },

  openWindows(e) {
    this.openWindowsFor(e.currentTarget.dataset.id, e.currentTarget.dataset.name);
  },

  pauseDevice(e) {
    const deviceId = e.currentTarget.dataset.id;
    const deviceName = e.currentTarget.dataset.name || '电视';
    const durations = [15, 30, 60, 120, 240];
    const labels = ['15 分钟', '30 分钟', '1 小时', '2 小时', '4 小时', '自定义…'];
    wx.showActionSheet({
      itemList: labels,
      success: (res) => {
        if (res.tapIndex === labels.length - 1) {
          this.askCustomPause(deviceId, deviceName);
          return;
        }
        const minutes = durations[res.tapIndex];
        if (minutes) this.confirmPause(deviceId, deviceName, minutes);
      }
    });
  },

  askCustomPause(deviceId, deviceName) {
    wx.showModal({
      title: '自定义禁止时长',
      editable: true,
      placeholderText: '输入分钟数，1–720',
      success: (res) => {
        if (!res.confirm) return;
        const minutes = parseInt(String(res.content || '').trim(), 10);
        if (!Number.isInteger(minutes) || minutes < 1 || minutes > 720) {
          wx.showToast({ title: '请输入 1–720 的分钟数', icon: 'none' });
          return;
        }
        this.confirmPause(deviceId, deviceName, minutes);
      }
    });
  },

  confirmPause(deviceId, deviceName, minutes) {
    const label = formatDuration(minutes);
    wx.showModal({
      title: '临时禁止电视',
      content: `禁止「${deviceName}」观看 ${label}？电视会立即上锁，禁止期间不会因允许时段或远程授权自动解锁；本地密码仍可手动覆盖。`,
      success: async (res) => {
        if (!res.confirm) return;
        try {
          await app.login();
          const data = await request(`/api/devices/${deviceId}/pause`, {
            method: 'POST',
            data: { minutes, message: `家长临时禁止 ${label}` }
          });
          wx.showToast({
            title: data.delivered ? `已禁止 ${label}` : '已保存，电视上线后生效',
            icon: 'none'
          });
          await this.loadDevices();
        } catch (e) {
          wx.showToast({ title: e.message || '禁止失败', icon: 'none' });
        }
      }
    });
  },

  cancelPause(e) {
    const deviceId = e.currentTarget.dataset.id;
    wx.showModal({
      title: '解除临时禁止',
      content: '确认解除这台电视的临时禁止？解除后会恢复原来的允许时段/远程授权策略。',
      success: async (res) => {
        if (!res.confirm) return;
        try {
          await app.login();
          await request(`/api/devices/${deviceId}/pause/cancel`, { method: 'POST' });
          wx.showToast({ title: '已解除禁止', icon: 'success' });
          await this.loadDevices();
        } catch (e) {
          wx.showToast({ title: e.message || '解除失败', icon: 'none' });
        }
      }
    });
  },



  refreshScreenshotAvailability() {
    const devices = this.data.devices || [];
    if (!devices.length) return;
    const token = (this._screenshotCheckToken = (this._screenshotCheckToken || 0) + 1);
    const proceed = (networkType) => {
      if (token !== this._screenshotCheckToken) return;
      this.checkScreenshotAvailability(networkType, token);
    };
    try {
      wx.getNetworkType({
        success: (res) => proceed(String((res && res.networkType) || 'unknown')),
        fail: () => proceed('unknown')
      });
    } catch (err) {
      proceed('unknown');
    }
  },

  async checkScreenshotAvailability(networkType, token) {
    const devices = this.data.devices || [];
    const results = {};
    for (const device of devices) {
      const id = device.deviceId;
      const nonWifi = ['2g', '3g', '4g', '5g', 'none'].includes(networkType);
      const ips = Array.isArray(device.lanIps) ? device.lanIps.filter(Boolean) : [];
      if (nonWifi) {
        results[id] = { screenshotAvailable: false, screenshotHint: '请将手机连接到与电视相同的 Wi-Fi' };
        continue;
      }
      if (!ips.length || !Number(device.lanPort)) {
        results[id] = { screenshotAvailable: false, screenshotHint: '电视暂未上报局域网地址，请确认电视在线' };
        continue;
      }
      const reachable = await this.probeDeviceLans(device);
      results[id] = reachable
        ? { screenshotAvailable: true, screenshotHint: '' }
        : { screenshotAvailable: false, screenshotHint: '无法连接电视，请确认手机和电视在同一个 Wi-Fi' };
    }
    if (token !== this._screenshotCheckToken) return;
    const current = (this.data.devices || []).map((device) => ({
      ...device,
      ...(results[device.deviceId] || {
        screenshotAvailable: false,
        screenshotHint: '正在检查电视连接…'
      })
    }));
    this.setData({ devices: current });
  },

  probeDeviceLans(device) {
    if (typeof wx.createTCPSocket !== 'function') {
      return Promise.resolve(true);
    }
    const ips = Array.isArray(device.lanIps) ? device.lanIps.filter(Boolean) : [];
    const port = Number(device.lanPort) || 8765;
    return new Promise((resolve) => {
      let index = 0;
      const tryNext = () => {
        if (index >= ips.length) {
          resolve(false);
          return;
        }
        const ip = ips[index];
        index += 1;
        let socket = null;
        let done = false;
        let timer = null;
        const finish = (ok) => {
          if (done) return;
          done = true;
          if (timer) clearTimeout(timer);
          if (socket) {
            try { socket.close(); } catch (err) {}
          }
          if (ok) resolve(true);
          else tryNext();
        };
        try {
          socket = wx.createTCPSocket();
        } catch (err) {
          resolve(false);
          return;
        }
        socket.onConnect(() => finish(true));
        socket.onError(() => finish(false));
        socket.onClose(() => finish(false));
        timer = setTimeout(() => finish(false), 1200);
        try {
          socket.connect({ address: ip, port });
        } catch (err) {
          finish(false);
        }
      };
      tryNext();
    });
  },

  captureScreen(e) {
    const deviceId = e.currentTarget.dataset.id;
    if (this._captureBusy) return;
    let device = (this.data.devices || []).find((d) => d.deviceId === deviceId);
    if (!device) {
      wx.showToast({ title: '未找到电视设备', icon: 'none' });
      return;
    }
    this._captureBusy = true;
    this.setData({
      screenshotOpen: true,
      screenshotLoading: true,
      screenshotPath: '',
      screenshotError: ''
    });
    (async () => {
      try {
        if (!Array.isArray(device.lanIps) || !device.lanIps.length) {
          await this.loadDevices();
          device = (this.data.devices || []).find((d) => d.deviceId === deviceId) || device;
        }
        const ips = Array.isArray(device.lanIps) ? device.lanIps.filter(Boolean) : [];
        const port = Number(device.lanPort) || 8765;
        if (!ips.length) {
          this.finishCaptureError('电视暂未上报局域网地址。请确认电视在线，并让手机和电视连接同一个 Wi-Fi。');
          return;
        }
        const token = await app.ensureToken();
        const requestId = `shot-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
        this._captureRequest = {
          deviceId,
          token,
          ips,
          port,
          index: 0,
          requestId,
          socket: null,
          timer: null,
          finished: false
        };
        this.connectCaptureSocket();
      } catch (err) {
        this.finishCaptureError((err && err.message) || '无法发起电视截屏');
      }
    })();
  },

  connectCaptureSocket() {
    const req = this._captureRequest;
    if (!req || req.finished) return;
    const ip = req.ips[req.index];
    if (!ip) {
      this.finishCaptureError('无法连接电视，请确认手机和电视在同一个 Wi-Fi。');
      return;
    }
    if (req.timer) {
      clearTimeout(req.timer);
      req.timer = null;
    }
    let task;
    try {
      task = wx.connectSocket({
        url: `ws://${ip}:${req.port}`,
        header: { Authorization: `Bearer ${req.token}` },
        timeout: 8000
      });
    } catch (err) {
      this.handleCaptureSocketFailure(task, req);
      return;
    }
    req.socket = task;
    task.onOpen(() => {
      // TV sends {"type":"ready"} only after validating the existing session token.
    });
    task.onMessage((res) => {
      if (req.finished || req.socket !== task) return;
      let data;
      try {
        data = JSON.parse(res.data);
      } catch (err) {
        return;
      }
      if (!data || typeof data !== 'object') return;
      if (data.type === 'ready') {
        try {
          task.send({ data: JSON.stringify({ type: 'screenshot', requestId: req.requestId }) });
        } catch (err) {
          this.handleCaptureSocketFailure(task, req);
        }
        return;
      }
      if (data.type === 'screenshot') {
        this.finishCaptureImage(data);
        return;
      }
      if (data.type === 'error') {
        this.finishCaptureError(data.error || '电视截屏失败');
      }
    });
    task.onError(() => this.handleCaptureSocketFailure(task, req));
    task.onClose(() => this.handleCaptureSocketFailure(task, req));
    req.timer = setTimeout(() => {
      if (req.finished) return;
      this.finishCaptureError('电视截屏超时，请确认手机和电视在同一个 Wi-Fi。');
    }, 15000);
  },

  handleCaptureSocketFailure(task, req) {
    if (!req || req.finished || (task && req.socket !== task)) return;
    if (req.timer) {
      clearTimeout(req.timer);
      req.timer = null;
    }
    req.socket = null;
    if (req.index + 1 < req.ips.length) {
      req.index += 1;
      this.connectCaptureSocket();
      return;
    }
    this.finishCaptureError('无法连接电视，请确认手机和电视在同一个 Wi-Fi，且电视端 App 正在运行。');
  },

  finishCaptureImage(data) {
    const req = this._captureRequest;
    if (req && req.finished) return;
    if (req) {
      req.finished = true;
      if (req.timer) clearTimeout(req.timer);
      if (req.socket) {
        try { req.socket.close(); } catch (err) {}
      }
    }
    this._captureRequest = null;
    this._captureBusy = false;
    if (!data.data) {
      this.finishCaptureError('电视返回了空截图');
      return;
    }
    const path = `${wx.env.USER_DATA_PATH}/tvguard-screenshot-${Date.now()}.jpg`;
    wx.getFileSystemManager().writeFile({
      filePath: path,
      data: data.data,
      encoding: 'base64',
      success: () => {
        const old = this.data.screenshotPath;
        if (old && old !== path) {
          wx.getFileSystemManager().unlink({ filePath: old, fail: () => {} });
        }
        this.setData({
          screenshotPath: path,
          screenshotLoading: false,
          screenshotError: ''
        });
      },
      fail: () => this.finishCaptureError('保存电视截图失败')
    });
  },

  finishCaptureError(message) {
    const req = this._captureRequest;
    if (req) {
      req.finished = true;
      if (req.timer) clearTimeout(req.timer);
      if (req.socket) {
        try { req.socket.close(); } catch (err) {}
      }
    }
    this._captureRequest = null;
    this._captureBusy = false;
    this.setData({
      screenshotLoading: false,
      screenshotError: message || '电视截屏失败'
    });
  },


  saveScreenshot() {
    const path = this.data.screenshotPath;
    if (!path) return;
    wx.saveImageToPhotosAlbum({
      filePath: path,
      success: () => {
        wx.showToast({ title: '已保存到相册', icon: 'success' });
      },
      fail: (err) => {
        const message = String((err && err.errMsg) || '');
        if (/auth|authorize|permission/i.test(message)) {
          wx.showModal({
            title: '需要相册权限',
            content: '请允许「护苗屏锁」保存图片到相册。',
            confirmText: '去设置',
            success: (res) => {
              if (res.confirm) wx.openSetting();
            }
          });
        } else if (!/cancel/i.test(message)) {
          wx.showToast({ title: '保存失败，请重试', icon: 'none' });
        }
      }
    });
  },

  shareScreenshot() {
    const path = this.data.screenshotPath;
    if (!path) return;
    if (typeof wx.showShareImageMenu !== 'function') {
      wx.showToast({ title: '微信版本过低，请先保存到相册', icon: 'none' });
      return;
    }
    wx.showShareImageMenu({
      path,
      fail: (err) => {
        if (!/cancel/i.test(String((err && err.errMsg) || ''))) {
          wx.showToast({ title: '分享失败，请重试', icon: 'none' });
        }
      }
    });
  },

  closeScreenshot() {
    const req = this._captureRequest;
    if (req) {
      req.finished = true;
      if (req.timer) clearTimeout(req.timer);
      if (req.socket) {
        try { req.socket.close(); } catch (err) {}
      }
    }
    this._captureRequest = null;
    this._captureBusy = false;
    this.setData({
      screenshotOpen: false,
      screenshotLoading: false,
      screenshotPath: '',
      screenshotError: ''
    });
  },

  openSupport() {
    this.setData({ supportOpen: true });
  },

  closeSupport() {
    this.setData({ supportOpen: false });
  },

  noop() {
  },

  unbindDevice(e) {
    const deviceId = e.currentTarget.dataset.id;
    const deviceName = e.currentTarget.dataset.name || '电视';
    wx.showModal({
      title: '解除绑定',
      content: `解除「${deviceName}」？电视需要重新生成绑定码；云端授权、停用和允许时段同步会停止。`,
      confirmText: '解除',
      confirmColor: '#e05a4f',
      success: async (res) => {
        if (!res.confirm) return;
        try {
          await app.login();
          await request(`/api/devices/${deviceId}/unbind`, { method: 'POST' });
          wx.showToast({ title: '已解除绑定', icon: 'success' });
          await this.loadDevices();
        } catch (err) {
          wx.showToast({ title: err.message || '解除失败', icon: 'none' });
        }
      }
    });
  },

  grantDevice(e) {
    const deviceId = e.currentTarget.dataset.id;
    const deviceName = e.currentTarget.dataset.name || '电视';
    const device = (this.data.devices || []).find((d) => d.deviceId === deviceId);
    if (device && device.pause) {
      wx.showModal({
        title: '当前处于临时禁止',
        content: '临时允许会先解除禁止，再下发授权。是否继续？',
        success: async (res) => {
          if (!res.confirm) return;
          try {
            await app.login();
            await request(`/api/devices/${deviceId}/pause/cancel`, { method: 'POST' });
            await this.loadDevices();
            this.chooseGrantDuration(deviceId, deviceName);
          } catch (err) {
            wx.showToast({ title: err.message || '解除禁止失败', icon: 'none' });
          }
        }
      });
      return;
    }
    this.chooseGrantDuration(deviceId, deviceName);
  },

  chooseGrantDuration(deviceId, deviceName) {
    const durations = [30, 60, 120, 240, 480];
    const labels = ['30 分钟', '1 小时', '2 小时', '4 小时', '8 小时', '自定义…'];
    wx.showActionSheet({
      itemList: labels,
      success: (res) => {
        if (res.tapIndex === labels.length - 1) {
          this.askCustomDuration(deviceId, deviceName);
          return;
        }
        const minutes = durations[res.tapIndex];
        if (minutes) this.confirmGrant(deviceId, deviceName, minutes);
      }
    });
  },

  askCustomDuration(deviceId, deviceName) {
    wx.showModal({
      title: '自定义授权时长',
      editable: true,
      placeholderText: '输入分钟数，1–720',
      success: (res) => {
        if (!res.confirm) return;
        const minutes = parseInt(String(res.content || '').trim(), 10);
        if (!Number.isInteger(minutes) || minutes < 1 || minutes > 720) {
          wx.showToast({ title: '请输入 1–720 的分钟数', icon: 'none' });
          return;
        }
        this.confirmGrant(deviceId, deviceName, minutes);
      }
    });
  },

  onShareAppMessage() {
    return {
      title: '护苗屏锁 · 给电视装一个时间管家',
      path: '/pages/index/index',
      imageUrl: '/assets/share.png'
    };
  },

  onShareTimeline() {
    return {
      title: '护苗屏锁 · 给电视装一个时间管家',
      query: '',
      imageUrl: '/assets/share.png'
    };
  },

  confirmGrant(deviceId, deviceName, minutes) {
    const label = formatDuration(minutes);
    wx.showModal({
      title: '下发授权',
      content: `允许「${deviceName}」观看 ${label}？到期后会自动重新上锁。`,
      success: async (res) => {
        if (!res.confirm) return;
        try {
          await app.login();
          const data = await request(`/api/devices/${deviceId}/grant`, {
            method: 'POST',
            data: { minutes, message: `家长已授权 ${label}` }
          });
          wx.showToast({
            title: data.delivered ? `已下发 ${label}` : '已保存，电视上线后生效',
            icon: 'none'
          });
          await this.loadDevices();
        } catch (e) {
          wx.showToast({ title: e.message || '下发失败', icon: 'none' });
        }
      }
    });
  }
});

const DAY_LABELS = ['一', '二', '三', '四', '五', '六', '日'];

function daysText(days) {
  const values = (days || []).map(Number).sort((a, b) => a - b);
  if (values.length === 7) return '每天';
  if (values.join(',') === '1,2,3,4,5') return '工作日';
  if (values.join(',') === '6,7') return '周末';
  return values.map((d) => DAY_LABELS[d - 1]).join(' ');
}

function parseBindCode(text) {
  const value = String(text || '').trim();
  let match = value.match(/TVGUARD[-:]BIND[:=]([A-Z0-9]{6})/i);
  if (!match) match = value.match(/[?&]code=([A-Z0-9]{6})/i);
  if (!match) match = value.match(/^([A-Z0-9]{6})$/i);
  return match ? match[1].toUpperCase() : '';
}

function formatDate(ms) {
  const d = new Date(ms);
  return `${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} `
    + `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}

function formatDateTime(ms) {
  if (!ms) return '尚未上报';
  const d = new Date(ms);
  return `${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} `
    + `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}

function formatDurationMs(ms) {
  const minutes = Math.max(0, Math.floor(ms / 60000));
  if (minutes < 1) return '不足 1 分钟';
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h ? `${h} 小时${m ? ' ' + m + ' 分' : ''}` : `${m} 分钟`;
}

function formatDuration(minutes) {
  if (minutes < 60) return `${minutes} 分钟`;
  const hours = Math.floor(minutes / 60);
  const rest = minutes % 60;
  return rest ? `${hours} 小时 ${rest} 分钟` : `${hours} 小时`;
}





function formatDayKey(date) {
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}`;
}

function parseClock(value) {
  const parts = String(value || '0:0').split(':');
  return (parseInt(parts[0], 10) || 0) * 60 + (parseInt(parts[1], 10) || 0);
}

function nextWindowStart(windows, now) {
  for (let offset = 0; offset < 8; offset += 1) {
    const day = new Date(now.getFullYear(), now.getMonth(), now.getDate() + offset);
    const weekday = day.getDay() === 0 ? 7 : day.getDay();
    let best = null;
    for (const window of windows || []) {
      const days = (window.days || []).map(Number);
      if (!days.includes(weekday)) continue;
      const start = parseClock(window.start);
      const candidate = new Date(day.getFullYear(), day.getMonth(), day.getDate(), 0, start, 0, 0);
      if (candidate <= now) continue;
      if (!best || candidate < best) best = candidate;
    }
    if (best) return best;
  }
  return null;
}

function nextWindowEnd(windows, now) {
  const currentDay = now.getDay() === 0 ? 7 : now.getDay();
  const minutes = now.getHours() * 60 + now.getMinutes();
  let best = null;
  for (const window of windows || []) {
    const days = (window.days || []).map(Number);
    const start = parseClock(window.start);
    const end = parseClock(window.end);
    const endToday = new Date(now.getFullYear(), now.getMonth(), now.getDate(), 0, end, 0, 0);
    if (start < end) {
      if (days.includes(currentDay) && minutes >= start && minutes < end) {
        if (!best || endToday < best) best = endToday;
      }
    } else {
      if (days.includes(currentDay) && minutes >= start) {
        const endTomorrow = new Date(endToday);
        endTomorrow.setDate(endTomorrow.getDate() + 1);
        if (!best || endTomorrow < best) best = endTomorrow;
      }
      const previousDay = currentDay === 1 ? 7 : currentDay - 1;
      if (days.includes(previousDay) && minutes < end) {
        if (!best || endToday < best) best = endToday;
      }
    }
  }
  return best;
}

function summarizeWindows(windows) {
  if (windows === null) return '加载中…';
  if (!windows.length) return '未配置';
  if (windows.length === 1) {
    const w = windows[0];
    return `${daysText(w.days)} ${w.start}–${w.end}`;
  }
  return `${windows.length} 组时段`;
}

function decorateDevice(device, windows) {
  let label = '下次锁屏';
  let text = '按允许时段';
  let remaining = '';
  let tone = 'active';
  if (device.pause) {
    label = '临时禁止';
    text = `至 ${device.pause.endText}`;
    remaining = `剩余 ${device.pause.remainingText}`;
    tone = 'paused';
  } else if (device.activeGrant) {
    text = device.activeGrant.endText;
    remaining = `剩余 ${device.activeGrant.remainingText}`;
    tone = 'active';
  } else if (windows === null) {
    text = '按允许时段';
  } else if (!windows.length) {
    label = '当前状态';
    text = '已锁定';
    remaining = '未配置允许时段';
    tone = 'locked';
  } else {
    const end = nextWindowEnd(windows, new Date());
    if (end) {
      text = formatDate(end.getTime());
      remaining = `剩余 ${formatDurationMs(end.getTime() - Date.now())}`;
      tone = 'active';
    } else {
      label = '当前状态';
      text = '已锁定';
      const next = nextWindowStart(windows, new Date());
      remaining = next ? `下次允许 ${formatDate(next.getTime())}` : '等待允许时段';
      tone = 'locked';
    }
  }
  return {
    ...device,
    nextLockLabel: label,
    nextLockText: text,
    nextLockRemaining: remaining,
    nextLockTone: tone,
    windowSummary: summarizeWindows(windows)
  };
}

function compareVersion(a, b) {
  const x = String(a || '0').split('.').map((v) => parseInt(v, 10) || 0);
  const y = String(b || '0').split('.').map((v) => parseInt(v, 10) || 0);
  const n = Math.max(x.length, y.length);
  for (let i = 0; i < n; i += 1) {
    const ai = x[i] || 0;
    const bi = y[i] || 0;
    if (ai !== bi) return ai > bi ? 1 : -1;
  }
  return 0;
}
