const app = getApp();
const config = require('../../config');

function request(path, options = {}) {
  const token = app.globalData.token || wx.getStorageSync('tvguard_token');
  const header = Object.assign({
    'X-WX-SERVICE': config.service,
    'content-type': 'application/json',
    authorization: token ? `Bearer ${token}` : ''
  }, options.header || {});
  return new Promise((resolve, reject) => {
    const onSuccess = (res) => {
      if (res.statusCode >= 200 && res.statusCode < 300) resolve(res.data || {});
      else reject(new Error((res.data && res.data.error) || `请求失败 (${res.statusCode})`));
    };
    if (wx.cloud && wx.cloud.callContainer) {
      wx.cloud.callContainer({
        config: { env: config.env },
        path,
        method: options.method || 'GET',
        header,
        data: options.data,
        success: onSuccess,
        fail: reject
      });
      return;
    }
    wx.request({
      url: config.apiBase + path,
      method: options.method || 'GET',
      header,
      data: options.data,
      success: onSuccess,
      fail: reject
    });
  });
}

Page({
  data: {
    bindCode: '',
    manualBindOpen: false,
    devices: [],
    busy: false,
    message: ''
  },

  onShow() {
    this.ensureLoginThenLoad();
    if (this._refreshTimer) clearInterval(this._refreshTimer);
    this._refreshTimer = setInterval(() => this.loadDevices(), 60_000);
  },

  onHide() {
    if (this._refreshTimer) {
      clearInterval(this._refreshTimer);
      this._refreshTimer = null;
    }
  },

  onUnload() {
    if (this._refreshTimer) {
      clearInterval(this._refreshTimer);
      this._refreshTimer = null;
    }
  },

  async ensureLoginThenLoad() {
    try {
      await app.login();
      await this.loadDevices();
    } catch (e) {
      this.setData({ message: e.message || '登录失败' });
    }
  },

  onCodeInput(e) {
    this.setData({ bindCode: (e.detail.value || '').toUpperCase() });
  },

  toggleManualBind() {
    this.setData({ manualBindOpen: !this.data.manualBindOpen, message: '' });
  },

  async loadDevices() {
    try {
      await app.login();
      const data = await request('/api/devices');
      const devices = (data.devices || []).map((d) => {
        const activeGrant = d.activeGrant ? {
          endText: formatDate(d.activeGrant.endAt),
          remainingText: formatDurationMs(Math.max(0, d.activeGrant.endAt - Date.now()))
        } : null;
        const pause = d.pause ? {
          endText: formatDate(d.pause.endAt),
          remainingText: formatDurationMs(Math.max(0, d.pause.endAt - Date.now()))
        } : null;
        const usage = d.usage ? {
          screenText: formatDurationMs(d.usage.todayScreenMs),
          unlockedText: formatDurationMs(d.usage.todayUnlockedMs),
          uptimeText: formatDurationMs(d.usage.uptimeMs),
          reportedText: formatDateTime(d.usage.reportedAt)
        } : null;
        return { ...d, activeGrant, pause, usage };
      });
      this.setData({ devices, message: '' });
    } catch (e) {
      this.setData({ message: e.message || '加载设备失败' });
    }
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
      this.setData({ bindCode: '', manualBindOpen: false, message: '' });
      wx.showToast({ title: '绑定成功', icon: 'success' });
      await this.loadDevices();
    } catch (e) {
      this.setData({ message: e.message || '绑定失败' });
    } finally {
      this.setData({ busy: false });
    }
  },

  openWindows(e) {
    const deviceId = e.currentTarget.dataset.id;
    const name = e.currentTarget.dataset.name || '电视';
    wx.navigateTo({
      url: `/pages/windows/windows?deviceId=${encodeURIComponent(deviceId)}&name=${encodeURIComponent(name)}`
    });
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
      title: '自定义停用时长',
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
      title: '临时停用电视',
      content: `停用「${deviceName}」${label}？电视会立即上锁，停用期间不会因允许时段或远程授权自动解锁；本地密码仍可手动覆盖。`,
      success: async (res) => {
        if (!res.confirm) return;
        try {
          await app.login();
          const data = await request(`/api/devices/${deviceId}/pause`, {
            method: 'POST',
            data: { minutes, message: `家长临时停用 ${label}` }
          });
          wx.showToast({
            title: data.delivered ? `已停用 ${label}` : '已保存，电视上线后生效',
            icon: 'none'
          });
          await this.loadDevices();
        } catch (e) {
          wx.showToast({ title: e.message || '停用失败', icon: 'none' });
        }
      }
    });
  },

  cancelPause(e) {
    const deviceId = e.currentTarget.dataset.id;
    wx.showModal({
      title: '解除临时停用',
      content: '确认解除这台电视的临时停用？解除后会恢复原来的允许时段/远程授权策略。',
      success: async (res) => {
        if (!res.confirm) return;
        try {
          await app.login();
          await request(`/api/devices/${deviceId}/pause/cancel`, { method: 'POST' });
          wx.showToast({ title: '已解除停用', icon: 'success' });
          await this.loadDevices();
        } catch (e) {
          wx.showToast({ title: e.message || '解除失败', icon: 'none' });
        }
      }
    });
  },

  grantDevice(e) {
    const deviceId = e.currentTarget.dataset.id;
    const deviceName = e.currentTarget.dataset.name || '电视';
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
