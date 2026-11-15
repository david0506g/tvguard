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
    this._loginPromise = this._attemptLogin(2).finally(() => {
      this._loginPromise = null;
    });
    return this._loginPromise;
  },

  _attemptLogin(attemptsLeft) {
    return new Promise((resolve, reject) => {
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
            timeout: 15000,
            header: {
              'X-WX-SERVICE': config.service,
              'content-type': 'application/json'
            },
            data: { code: res.code },
            success: (response) => {
              const body = response.data || {};
              if (response.statusCode !== 200 || !body.token) {
                if (attemptsLeft > 1) {
                  setTimeout(() => this._attemptLogin(attemptsLeft - 1).then(resolve, reject), 1200);
                  return;
                }
                reject(new Error(body.error || '云服务登录失败，请稍后重试'));
                return;
              }
              this.globalData.token = body.token;
              wx.setStorageSync('tvguard_token', body.token);
              resolve(body.token);
            },
            fail: (err) => {
              if (attemptsLeft > 1) {
                setTimeout(() => this._attemptLogin(attemptsLeft - 1).then(resolve, reject), 1200);
                return;
              }
              reject(friendlyCloudError(err, '云服务连接超时，请检查网络后重试'));
            }
          });
        },
        fail: () => reject(new Error('微信登录失败，请重试'))
      });
    });
  }
});

function friendlyCloudError(err, fallback) {
  const message = (err && (err.errMsg || err.message)) || '';
  if (/102002|timeout|超时|network|网络/i.test(message)) {
    return new Error(fallback || '云服务连接超时，请重试');
  }
  return new Error(fallback || '云服务暂时不可用，请重试');
}

