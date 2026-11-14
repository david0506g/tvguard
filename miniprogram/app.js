const config = require('./config');

App({
  globalData: {
    token: '',
    env: config.env,
    service: config.service
  },

  onLaunch() {
    if (wx.cloud) {
      wx.cloud.init({ env: config.env, traceUser: true });
    }
    this.login().catch(() => {});
  },

  login(force = false) {
    if (this.globalData.token && !force) {
      return Promise.resolve(this.globalData.token);
    }
    if (this._loginPromise && !force) {
      return this._loginPromise;
    }
    this._loginPromise = new Promise((resolve, reject) => {
      wx.login({
        success: (res) => {
          if (!res.code) {
            reject(new Error('微信登录没有返回 code'));
            return;
          }
          wx.cloud.callContainer({
            config: { env: config.env },
            path: '/api/auth/login',
            method: 'POST',
            header: {
              'X-WX-SERVICE': config.service,
              'content-type': 'application/json'
            },
            data: { code: res.code },
            success: (response) => {
              const body = response.data || {};
              if (response.statusCode !== 200 || !body.token) {
                reject(new Error(body.error || `登录失败 (${response.statusCode})`));
                return;
              }
              this.globalData.token = body.token;
              wx.setStorageSync('tvguard_token', body.token);
              resolve(body.token);
            },
            fail: reject
          });
        },
        fail: reject
      });
    }).finally(() => {
      this._loginPromise = null;
    });
    return this._loginPromise;
  }
});
