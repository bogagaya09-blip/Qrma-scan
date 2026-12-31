'use strict';

const path = require('path');
const fs = require('fs');
const { app, BrowserWindow, dialog, ipcMain, protocol, session } = require('electron');

// Electron 22.3.27 is the final official Electron release supporting Windows 7 SP1 (32-bit ia32).
// Avoid ignore-gpu-blocklist so broken Win7 WDDM 1.1 / Intel HD 2000 drivers don't stutter or hang;
// Chromium will use hardware D3D11 when supported and fall back cleanly to optimized software rasterization.
app.commandLine.appendSwitch('disable-gpu-sandbox');
app.commandLine.appendSwitch('enable-accelerated-2d-canvas');
app.commandLine.appendSwitch('disable-smooth-scrolling');
app.commandLine.appendSwitch('enable-webgl');
app.commandLine.appendSwitch('enable-unsafe-swiftshader');
app.commandLine.appendSwitch('disable-features', 'CalculateNativeWinOcclusion');
app.commandLine.appendSwitch('autoplay-policy', 'no-user-gesture-required');

// Register secure privileged scheme so navigator.hid, navigator.usb, localStorage,
// WebGL, and WebAudio run inside a real secure context (no file:// restrictions, no TCP port).
protocol.registerSchemesAsPrivileged([
  {
    scheme: 'app',
    privileges: {
      standard: true,
      secure: true,
      supportFetchAPI: true,
      corsEnabled: true,
      allowServiceWorkers: true,
    },
  },
]);

// Known QRMA-999 USB vendor IDs (WCH CH34x/HID, V-USB, STM, Microchip, Siemens, SiLabs)
const QRMA_VENDOR_IDS = new Set([0x1a86, 0x16c0, 0x0483, 0x04d8, 0x0908, 0x10c4]);

let mainWindow = null;

function isLikelyQrmaDevice(device) {
  if (!device) return false;
  if (QRMA_VENDOR_IDS.has(device.vendorId)) return true;
  const name = String(device.productName || '').toLowerCase();
  return name.includes('qrma') || name.includes('quantum') || name.includes('hid') || name.includes('usb');
}

function resolveAppHtml() {
  const candidates = [
    path.join(__dirname, 'app', 'VDX-ANALYZER.html'),
    path.join(process.resourcesPath || '', 'app', 'VDX-ANALYZER.html'),
    path.join(__dirname, '..', 'public', 'VDX-ANALYZER.html'),
  ];
  for (const p of candidates) {
    if (p && fs.existsSync(p)) return p;
  }
  return candidates[0];
}

function setupAppProtocol() {
  const htmlPath = resolveAppHtml();
  const baseDir = path.dirname(htmlPath);
  protocol.registerFileProtocol('app', (request, callback) => {
    try {
      const reqUrl = new URL(request.url);
      let rel = decodeURIComponent(reqUrl.pathname || '/');
      if (rel === '/' || rel === '/index.html') rel = '/VDX-ANALYZER.html';
      const resolved = path.normalize(path.join(baseDir, rel));
      const baseWithSep = baseDir.endsWith(path.sep) ? baseDir : baseDir + path.sep;
      const isWin = process.platform === 'win32';
      const resolvedCmp = isWin ? resolved.toLowerCase() : resolved;
      const baseDirCmp = isWin ? baseDir.toLowerCase() : baseDir;
      const baseCmp = isWin ? baseWithSep.toLowerCase() : baseWithSep;
      if (resolvedCmp !== baseDirCmp && !resolvedCmp.startsWith(baseCmp)) {
        callback({ path: htmlPath });
        return;
      }
      callback({ path: fs.existsSync(resolved) ? resolved : htmlPath });
    } catch {
      callback({ path: htmlPath });
    }
  });
}

function setupDevicePermissions(winSession) {
  winSession.setPermissionCheckHandler((_webContents, permission) => {
    return (
      permission === 'hid' ||
      permission === 'usb' ||
      permission === 'fullscreen' ||
      permission === 'notifications'
    );
  });

  winSession.setDevicePermissionHandler((details) => {
    return details && (details.deviceType === 'hid' || details.deviceType === 'usb');
  });

  winSession.on('select-hid-device', (event, details, callback) => {
    event.preventDefault();
    const list = (details && details.deviceList) || [];
    if (list.length === 0) {
      callback('');
      return;
    }
    const preferred = list.find(isLikelyQrmaDevice) || list[0];
    callback(preferred.deviceId);
  });

  winSession.on('select-usb-device', (event, details, callback) => {
    event.preventDefault();
    const list = (details && details.deviceList) || [];
    if (list.length === 0) {
      callback('');
      return;
    }
    const preferred = list.find(isLikelyQrmaDevice) || list[0];
    callback(preferred.deviceId);
  });
}

function setupDownloadHandler(winSession) {
  winSession.on('will-download', (_event, item) => {
    try {
      const filename = item.getFilename() || 'Hasil-QRMA-999.pdf';
      const defaultPath = path.join(app.getPath('downloads'), filename);
      const opts = {
        title: 'Simpan Laporan PDF',
        defaultPath,
        filters: [{ name: 'PDF Document', extensions: ['pdf'] }],
      };
      const chosen = mainWindow
        ? dialog.showSaveDialogSync(mainWindow, opts)
        : dialog.showSaveDialogSync(opts);
      if (chosen) {
        item.setSavePath(chosen);
      } else {
        item.cancel();
      }
    } catch {
      item.cancel();
    }
  });
}

function createWindow() {
  const iconPath = path.join(__dirname, 'icon.ico');
  const ses = session.defaultSession;
  setupDevicePermissions(ses);
  setupDownloadHandler(ses);

  mainWindow = new BrowserWindow({
    title: 'VDX - QRMA',
    width: 1280,
    height: 760,
    minWidth: 960,
    minHeight: 580,
    show: false,
    autoHideMenuBar: true,
    backgroundColor: '#c4efff',
    icon: fs.existsSync(iconPath) ? iconPath : undefined,
    webPreferences: {
      preload: path.join(__dirname, 'preload.cjs'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      backgroundThrottling: true,
      webgl: true,
    },
  });

  mainWindow.setMenuBarVisibility(false);

  // Let F11 toggle fullscreen and Escape leave fullscreen cleanly on Windows 7 desktop
  mainWindow.webContents.on('before-input-event', (event, input) => {
    if (input.type === 'keyDown' && input.key === 'F11') {
      event.preventDefault();
      mainWindow.setFullScreen(!mainWindow.isFullScreen());
    } else if (input.type === 'keyDown' && input.key === 'Escape' && mainWindow.isFullScreen()) {
      event.preventDefault();
      mainWindow.setFullScreen(false);
    }
  });

  mainWindow.once('ready-to-show', () => {
    if (!mainWindow) return;
    mainWindow.maximize();
    mainWindow.show();
  });

  mainWindow.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));

  mainWindow.loadURL('app://vdx/VDX-ANALYZER.html').catch((err) => {
    dialog.showErrorBox(
      'VDX - QRMA',
      'Gagal memuat aplikasi: ' + (err && err.message ? err.message : String(err))
    );
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });
}

// Single-instance lock — prevent second window flash cleanly
const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  ipcMain.on('vdx-quit', () => {
    app.quit();
  });

  app.on('second-instance', () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.focus();
    }
  });

  app.on('child-process-gone', (_event, details) => {
    if (details && details.type === 'GPU' && details.reason !== 'clean-exit') {
      app.disableHardwareAcceleration();
    }
  });

  app.whenReady().then(() => {
    setupAppProtocol();
    createWindow();
  });

  app.on('window-all-closed', () => {
    app.quit();
  });
}
