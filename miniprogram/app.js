const config = require('./config');
const TOKEN_KEY = 'tvguard_token';
const EXPIRY_KEY = 'tvguard_token_expires_at';
const CLOUD_CONFIG_ERROR = '未配置 API 地址：请复制 config.example.js 为 config.js 并填写 apiBase';

App({
  globalData: {
    token: '',
    tokenExpiresAt: 0,
    cloudConfigured: false
    // 旧微信云托管字段已停用：
    // env: config.env,
    // service: config.service
  },

  onLaunch() {
    this.checkUpdate();
    const configured = !!String(config.apiBase || '').trim();
    this.globalData.cloudConfigured = configured;
    if (!configured) {
      this.clearAuth();
      return;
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

  onShow() {
    this.checkUpdate();
  },

  checkUpdate() {
    if (this._updateManager) return;
    if (typeof wx.getUpdateManager !== 'function') return;
    const manager = wx.getUpdateManager();
    this._updateManager = manager;
    manager.onUpdateReady(() => {
      wx.showModal({
        title: '发现新版本',
        content: '新版本已准备好，立即重启后生效。',
        confirmText: '立即更新',
        cancelText: '稍后',
        success: (res) => {
          if (res.confirm) manager.applyUpdate();
        }
      });
    });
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
      if (!this.globalData.cloudConfigured || !config.apiBase) {
        reject(new Error(CLOUD_CONFIG_ERROR));
        return;
      }
      wx.login({
        success: (loginRes) => {
          if (!loginRes.code) {
            reject(new Error('微信登录失败，请重试'));
            return;
          }
          wx.request({
            url: String(config.apiBase).replace(/\/+$/, '') + '/api/auth/login',
            method: 'POST',
            timeout: 20000,
            header: { 'content-type': 'application/json' },
            data: { code: loginRes.code },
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
        },
        fail: (err) => {
          reject(new Error(this.friendlyError(err)));
        }
      });
    });
  },

  request(path, options = {}) {
    return this.ensureToken().then((token) => new Promise((resolve, reject) => {
      const base = String(config.apiBase || '').replace(/\/+$/, '');
      if (!base) {
        reject(new Error(CLOUD_CONFIG_ERROR));
        return;
      }
      wx.request({
        url: base + path,
        method: options.method || 'GET',
        timeout: options.timeout || 20000,
        header: Object.assign({
          'content-type': 'application/json',
          authorization: token ? `Bearer ${token}` : ''
        }, options.header || {}),
        data: options.data,
        success: (res) => {
          if (res.statusCode >= 200 && res.statusCode < 300) {
            resolve(res.data || {});
            return;
          }
          if (res.statusCode === 401 && !options.authRetried) {
            this.clearAuth();
            this.login(true)
              .then(() => this.request(path, { ...options, authRetried: true }))
              .then(resolve, reject);
            return;
          }
          reject(new Error((res.data && res.data.error) || `请求失败 (${res.statusCode})`));
        },
        fail: (err) => reject(new Error(this.friendlyError(err)))
      });
    }));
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
