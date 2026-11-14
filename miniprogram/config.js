// 微信云托管环境 ID 与服务名（在云托管控制台查看）。
// 使用 wx.cloud.callContainer 时不需要配置 request 合法域名。
module.exports = {
  env: 'your-cloud-env-id',
  service: 'your-cloud-service',

  // 仅作为非云托管环境（wx.request）的备用地址；正常云托管流程不会使用。
  apiBase: 'https://tv.example.com',

  // 暂不启用广告：留空时显示占位，不请求广告。
  // 小程序发布并满足微信流量主条件后，创建 banner 广告位并填入。
  adUnitId: ''
};
