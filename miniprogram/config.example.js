// REQUIRED for remote features. Copy to config.local.js (git-ignored),
// fill in your API base, then run scripts/setup-miniprogram.sh.
// The mini program talks to this API with wx.request; env/service are no longer used.
module.exports = {
  // 旧微信云托管字段，已停用；保留注释便于对照旧版本。
  // env: '',
  // service: '',
  apiBase: 'https://api.example.com'
};
