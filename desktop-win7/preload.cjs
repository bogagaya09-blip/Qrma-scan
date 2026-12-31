'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('electronAPI', {
  platform: process.platform + '-' + process.arch,
  quit: () => ipcRenderer.send('vdx-quit'),
  isElectronWin7: true,
});
