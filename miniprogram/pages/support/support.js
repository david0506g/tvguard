const SUPPORT_EMAIL = 'david0506@qq.com';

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

Page({
  data: {
    email: SUPPORT_EMAIL,
    rewardAvailable: false
  },

  onLoad() {
    const sdk = String((wx.getSystemInfoSync() || {}).SDKVersion || '0');
    this.setData({ rewardAvailable: compareVersion(sdk, '3.17.5') >= 0 });
  },

  copyEmail() {
    wx.setClipboardData({
      data: SUPPORT_EMAIL,
      success: () => wx.showToast({ title: '邮箱已复制', icon: 'success' })
    });
  }
});
