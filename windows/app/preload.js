const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('installer', {
  start: (ip, port) => ipcRenderer.invoke('installer:start', { ip, port }),
  onLog: (callback) => {
    ipcRenderer.on('installer:log', (_event, line) => callback(line));
  }
});
