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
      this.setData({ bindCode: '', message: '' });
      wx.showToast({ title: '绑定成功', icon: 'success' });
      await this.loadDevices();
    } catch (e) {
      this.setData({ message: e.message || '绑定失败' });
    } finally {
      this.setData({ busy: false });
    }
  },

  async grantTwoHours(e) {
    const deviceId = e.currentTarget.dataset.id;
    wx.showModal({
      title: '允许观看 2 小时',
      content: '确认给这台电视下发 120 分钟的临时授权？到期后会自动重新上锁。',
      success: async (res) => {
        if (!res.confirm) return;
        try {
          await app.login();
          const data = await request(`/api/devices/${deviceId}/grant`, {
            method: 'POST',
            data: { minutes: 120, message: '家长已授权 2 小时' }
          });
          wx.showToast({
            title: data.delivered ? '已下发到电视' : '已保存，电视上线后生效',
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
