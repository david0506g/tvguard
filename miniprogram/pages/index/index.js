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
        let activeGrant = null;
        if (d.activeGrant) {
          const end = new Date(d.activeGrant.endAt);
          const remaining = Math.max(0, d.activeGrant.endAt - Date.now());
          const minutes = Math.floor(remaining / 60000);
          activeGrant = {
            endText: `${String(end.getMonth() + 1).padStart(2, '0')}-${String(end.getDate()).padStart(2, '0')} ${String(end.getHours()).padStart(2, '0')}:${String(end.getMinutes()).padStart(2, '0')}`,
            remainingText: `${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分`
          };
        }
        return { ...d, activeGrant };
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

function formatDuration(minutes) {
  if (minutes < 60) return `${minutes} 分钟`;
  const hours = Math.floor(minutes / 60);
  const rest = minutes % 60;
  return rest ? `${hours} 小时 ${rest} 分钟` : `${hours} 小时`;
}
