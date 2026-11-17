const ipInput = document.getElementById('ip');
const portInput = document.getElementById('port');
const installButton = document.getElementById('install');
const clearButton = document.getElementById('clear');
const logEl = document.getElementById('log');
const statusEl = document.getElementById('status');

function appendLog(line) {
  if (!line) return;
  logEl.textContent += (logEl.textContent ? '\n' : '') + line;
  logEl.scrollTop = logEl.scrollHeight;
}

window.installer.onLog(appendLog);

installButton.addEventListener('click', async () => {
  const ip = ipInput.value.trim();
  if (!ip) {
    statusEl.textContent = '请先输入电视 IP';
    statusEl.className = 'status error';
    return;
  }
  installButton.disabled = true;
  installButton.textContent = '正在安装…';
  statusEl.textContent = '连接电视中';
  statusEl.className = 'status running';
  logEl.textContent = '';
  appendLog('开始安装，请留意电视屏幕上的调试授权提示。');
  try {
    const result = await window.installer.start(ip, portInput.value.trim());
    if (result && result.ok) {
      statusEl.textContent = '安装完成';
      statusEl.className = 'status success';
      appendLog('安装流程结束。');
    } else {
      statusEl.textContent = '安装失败';
      statusEl.className = 'status error';
    }
  } catch (error) {
    appendLog(`错误：${error.message || error}`);
    statusEl.textContent = '安装失败';
    statusEl.className = 'status error';
  } finally {
    installButton.disabled = false;
    installButton.textContent = '连接并安装';
  }
});

clearButton.addEventListener('click', () => {
  logEl.textContent = '';
});

ipInput.addEventListener('keydown', (event) => {
  if (event.key === 'Enter') installButton.click();
});
