const app = getApp();
const config = require('../../config');

const DAY_LABELS = ['一', '二', '三', '四', '五', '六', '日'];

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
    wx.cloud.callContainer({
      config: { env: config.env },
      path,
      method: options.method || 'GET',
      header,
      data: options.data,
      timeout: 15000,
      success: onSuccess,
      fail: () => reject(new Error('云服务连接超时，请重试'))
    });
  });
}

function daysText(days) {
  const values = (days || []).map(Number).sort((a, b) => a - b);
  if (values.length === 7) return '每天';
  if (values.join(',') === '1,2,3,4,5') return '工作日';
  if (values.join(',') === '6,7') return '周末';
  return values.map((d) => DAY_LABELS[d - 1]).join(' ');
}

Page({
  data: {
    deviceId: '',
    deviceName: '',
    windows: [],
    days: DAY_LABELS.map((label, i) => ({ label, value: i + 1, checked: false })),
    start: '18:00',
    end: '21:00',
    editingIndex: -1,
    loading: true,
    saving: false
  },

  onLoad(options) {
    this.setData({
      deviceId: options.deviceId || '',
      deviceName: decodeURIComponent(options.name || '电视')
    });
    this.loadWindows();
  },

  async loadWindows() {
    this.setData({ loading: true });
    try {
      await app.login();
      const data = await request(`/api/devices/${this.data.deviceId}/windows`);
      const windows = (data.windows || []).map((w) => ({
        days: w.days,
        start: w.start,
        end: w.end,
        daysText: daysText(w.days)
      }));
      this.setData({ windows, loading: false });
    } catch (e) {
      this.setData({ loading: false });
      wx.showToast({ title: e.message || '加载失败', icon: 'none' });
    }
  },

  onDayChange(e) {
    const selected = (e.detail.value || []).map(Number);
    this.setData({
      days: this.data.days.map((d) => ({ ...d, checked: selected.includes(d.value) }))
    });
  },

  onStartChange(e) { this.setData({ start: e.detail.value }); },
  onEndChange(e) { this.setData({ end: e.detail.value }); },

  addOrUpdate() {
    const days = this.data.days.filter((d) => d.checked).map((d) => d.value);
    if (!days.length) {
      wx.showToast({ title: '至少选择一天', icon: 'none' });
      return;
    }
    if (this.data.start === this.data.end) {
      wx.showToast({ title: '开始和结束不能相同', icon: 'none' });
      return;
    }
    const windows = [...this.data.windows];
    const item = {
      days,
      start: this.data.start,
      end: this.data.end,
      daysText: daysText(days)
    };
    if (this.data.editingIndex >= 0) {
      windows[this.data.editingIndex] = item;
    } else {
      if (windows.length >= 12) {
        wx.showToast({ title: '最多 12 组时段', icon: 'none' });
        return;
      }
      windows.push(item);
    }
    this.resetForm();
    this.setData({ windows });
  },

  editWindow(e) {
    const index = Number(e.currentTarget.dataset.index);
    const item = this.data.windows[index];
    if (!item) return;
    this.setData({
      editingIndex: index,
      start: item.start,
      end: item.end,
      days: this.data.days.map((d) => ({ ...d, checked: (item.days || []).includes(d.value) }))
    });
  },

  deleteWindow(e) {
    const index = Number(e.currentTarget.dataset.index);
    const windows = this.data.windows.filter((_, i) => i !== index);
    this.setData({ windows, editingIndex: -1 });
    this.resetForm();
  },

  resetForm() {
    this.setData({
      editingIndex: -1,
      start: '18:00',
      end: '21:00',
      days: this.data.days.map((d) => ({ ...d, checked: false }))
    });
  },

  async save() {
    if (!this.data.windows.length) {
      const confirm = await new Promise((resolve) => {
        wx.showModal({
          title: '清空允许时段',
          content: '清空后电视将始终需要密码或远程授权。确认保存空时段？',
          success: (res) => resolve(!!res.confirm)
        });
      });
      if (!confirm) return;
    }
    this.setData({ saving: true });
    try {
      await app.login();
      const data = await request(`/api/devices/${this.data.deviceId}/windows`, {
        method: 'PUT',
        data: {
          windows: this.data.windows.map((w) => ({ days: w.days, start: w.start, end: w.end }))
        }
      });
      wx.showToast({
        title: data.delivered ? '已同步到电视' : '已保存，电视上线后生效',
        icon: 'none'
      });
      this.loadWindows();
    } catch (e) {
      wx.showToast({ title: e.message || '保存失败', icon: 'none' });
    } finally {
      this.setData({ saving: false });
    }
  }
});
