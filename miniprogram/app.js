const config = require('./config');
const TOKEN_KEY = 'tvguard_token';
const EXPIRY_KEY = 'tvguard_token_expires_at';
const CLOUD_CONFIG_ERROR = '未配置云环境：请按 README 编辑 miniprogram/config.local.js，并运行 scripts/setup-miniprogram.sh';

App({
  globalData: {
    token: '',
    tokenExpiresAt: 0,
    cloudConfigured: false,
    env: config.env,
    service: config.service
  },

  onLaunch() {
    const configured = !!(String(config.env || '').trim() && String(config.service || '').trim());
    this.globalData.cloudConfigured = configured;
    if (!configured) {
      this.clearAuth();
      return;
    }
    if (wx.cloud) {
      wx.cloud.init({ env: config.env, traceUser: true });
    }
    const token = wx.getStorageSync(TOKEN_KEY) || '';
    const expiry = Number(wx.getStorageSync(EXPIRY_KEY) || 0);
    if (token && expiry > Date.now() + 60_000) {
      this.globalData.token = token;
      this.globalData.tokenExpiresAt = expiry;
    } else {
      this.clearAuth();
    }
  },

  ensureToken() {
    if (!this.globalData.cloudConfigured) {
      return Promise.reject(new Error(CLOUD_CONFIG_ERROR));
    }
    const token = this.globalData.token;
    const expiry = this.globalData.tokenExpiresAt;
    if (token && expiry > Date.now() + 60_000) {
      return Promise.resolve(token);
    }
    return this.login(true);
  },

  login(force = false) {
    if (!this.globalData.cloudConfigured) {
      return Promise.reject(new Error(CLOUD_CONFIG_ERROR));
    }
    if (!force) {
      const token = this.globalData.token;
      const expiry = this.globalData.tokenExpiresAt;
      if (token && expiry > Date.now() + 60_000) {
        return Promise.resolve(token);
      }
    }
    if (this._loginPromise) {
      return this._loginPromise;
    }
    this._loginPromise = this._requestLogin().finally(() => {
      this._loginPromise = null;
    });
    return this._loginPromise;
  },

  _requestLogin() {
    return new Promise((resolve, reject) => {
      if (!this.globalData.cloudConfigured || !wx.cloud) {
        reject(new Error(CLOUD_CONFIG_ERROR));
        return;
      }
      // X-WX-OPENID is injected by WeChat Cloud Run; no wx.login code is needed.
      wx.cloud.callContainer({
        config: { env: config.env },
        path: '/api/auth/login',
        method: 'POST',
        timeout: 20000,
        header: {
          'X-WX-SERVICE': config.service,
          'content-type': 'application/json'
        },
        data: {},
        success: (response) => {
          const body = response.data || {};
          if (response.statusCode !== 200 || !body.token) {
            reject(new Error(body.error || '云端登录失败，请稍后重试'));
            return;
          }
          const expiry = Number(body.expiresAt || 0) || (Date.now() + 7 * 24 * 3600 * 1000);
          this.globalData.token = body.token;
          this.globalData.tokenExpiresAt = expiry;
          wx.setStorageSync(TOKEN_KEY, body.token);
          wx.setStorageSync(EXPIRY_KEY, expiry);
          resolve(body.token);
        },
        fail: (err) => {
          reject(new Error(this.friendlyError(err)));
        }
      });
    });
  },

  clearAuth() {
    this.globalData.token = '';
    this.globalData.tokenExpiresAt = 0;
    wx.removeStorageSync(TOKEN_KEY);
    wx.removeStorageSync(EXPIRY_KEY);
  },

  friendlyError(err) {
    const message = (err && (err.errMsg || err.message)) || '';
    if (/102002|timeout|超时/i.test(message)) {
      return '云服务未响应，请检查网络或稍后手动重试';
    }
    if (/network|网络|offline/i.test(message)) {
      return '网络未连接，请检查网络';
    }
    return '云服务暂时不可用，请稍后手动重试';
  }
});
