/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import { useCallback, useEffect, useState } from 'react';
import { Power, RotateCcw, X } from 'lucide-react';

type NativeExitWindow = Window & {
  Capacitor?: {
    Plugins?: {
      App?: {
        exitApp?: () => void;
      };
    };
  };
  Android?: {
    exitApp?: () => void;
    closeApp?: () => void;
    finish?: () => void;
  };
  AndroidInterface?: {
    closeApp?: () => void;
  };
  AppInventor?: {
    setWebViewString?: (value: string) => void;
  };
  ReactNativeWebView?: {
    postMessage?: (message: string) => void;
  };
  webkit?: {
    messageHandlers?: {
      exitApp?: {
        postMessage?: (message: string) => void;
      };
    };
  };
  electronAPI?: {
    quit?: () => void;
  };
};

type CordovaNavigator = Navigator & {
  app?: {
    exitApp?: () => void;
  };
};

function tryCloseHostApp(): boolean {
  const win = window as NativeExitWindow;
  const nav = navigator as CordovaNavigator;

  try {
    if (nav.app && typeof nav.app.exitApp === 'function') {
      nav.app.exitApp();
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    if (typeof win.Capacitor?.Plugins?.App?.exitApp === 'function') {
      win.Capacitor.Plugins.App.exitApp();
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    if (typeof win.Android?.exitApp === 'function') {
      win.Android.exitApp();
      return true;
    }
    if (typeof win.Android?.closeApp === 'function') {
      win.Android.closeApp();
      return true;
    }
    if (typeof win.Android?.finish === 'function') {
      win.Android.finish();
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    if (typeof win.AndroidInterface?.closeApp === 'function') {
      win.AndroidInterface.closeApp();
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    if (typeof win.AppInventor?.setWebViewString === 'function') {
      win.AppInventor.setWebViewString('exit');
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    if (typeof win.ReactNativeWebView?.postMessage === 'function') {
      win.ReactNativeWebView.postMessage('exit');
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    if (typeof win.webkit?.messageHandlers?.exitApp?.postMessage === 'function') {
      win.webkit.messageHandlers.exitApp.postMessage('exit');
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    if (typeof win.electronAPI?.quit === 'function') {
      win.electronAPI.quit();
      return true;
    }
  } catch {
    // ignore bridge error
  }
  try {
    window.close();
  } catch {
    // ignore close error
  }
  try {
    if (window.top && window.top !== window) {
      window.top.close();
    }
  } catch {
    // ignore cross-origin close error
  }
  return false;
}

function exitFullscreenAndUnlockOrientation() {
  try {
    const orientation = screen.orientation as ScreenOrientation & { unlock?: () => void };
    orientation?.unlock?.();
  } catch {
    // ignore
  }
  try {
    if (document.fullscreenElement && document.exitFullscreen) {
      document.exitFullscreen().catch(() => {});
    }
  } catch {
    // ignore
  }
}

export default function App() {
  const [isClosed, setIsClosed] = useState(false);
  const [sessionKey, setSessionKey] = useState(0);

  const handleCloseApp = useCallback(() => {
    tryCloseHostApp();
    exitFullscreenAndUnlockOrientation();
    setIsClosed(true);
  }, []);

  const handleReopenApp = useCallback(() => {
    setSessionKey((prev) => prev + 1);
    setIsClosed(false);
  }, []);

  useEffect(() => {
    const onMessage = (event: MessageEvent) => {
      if (!event.data || typeof event.data !== 'object') return;
      if (event.data.type === 'VDX_EXIT_APP') {
        handleCloseApp();
        return;
      }
      if (event.data.type === 'VDX_SAVE_PDF' && typeof event.data.base64 === 'string') {
        try {
          const fname = String(event.data.filename || 'Hasil-QRMA-999.pdf');
          const bin = atob(event.data.base64);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
          const blob = new Blob([bytes], { type: 'application/pdf' });
          const url = URL.createObjectURL(blob);
          const a = document.createElement('a');
          a.href = url;
          a.download = fname;
          document.body.appendChild(a);
          a.click();
          a.remove();
          window.setTimeout(() => URL.revokeObjectURL(url), 30000);
        } catch {
          // ignore
        }
        return;
      }
      if (event.data.type === 'VDX_SHARE_PDF' && typeof event.data.base64 === 'string') {
        (async () => {
          const fname = String(event.data.filename || 'Hasil-QRMA-999.pdf');
          const bin = atob(event.data.base64);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
          const blob = new Blob([bytes], { type: 'application/pdf' });
          const file = new File([blob], fname, { type: 'application/pdf' });
          if (navigator.share && (!navigator.canShare || navigator.canShare({ files: [file] }))) {
            await navigator.share({
              files: [file],
              title: String(event.data.title || 'Hasil Pemindaian QRMA-999'),
              text: String(event.data.text || ''),
            });
          } else {
            const url = URL.createObjectURL(blob);
            const a = document.createElement('a');
            a.href = url;
            a.download = fname;
            document.body.appendChild(a);
            a.click();
            a.remove();
            window.setTimeout(() => URL.revokeObjectURL(url), 30000);
          }
        })().catch(() => {});
      }
    };
    window.addEventListener('message', onMessage);
    return () => window.removeEventListener('message', onMessage);
  }, [handleCloseApp]);

  if (isClosed) {
    return (
      <main className="fixed inset-0 flex items-center justify-center bg-[#07111b] p-5 text-[#e8f6ff]">
        <div className="w-full max-w-md rounded-md border border-[#7de4ff]/35 bg-[#0b1f2f] p-7 text-center shadow-2xl">
          <div className="mx-auto mb-4 flex h-14 w-14 items-center justify-center rounded-full border border-[#ff7486]/55 bg-[#6e2234]/45 text-[#ffd6dc]">
            <Power className="h-6 w-6" />
          </div>
          <h1 className="text-xl font-bold tracking-[0.14em] text-[#f4fcff] uppercase">
            Aplikasi Ditutup
          </h1>
          <p className="mt-2.5 text-sm leading-relaxed text-[#a8c8dc]">
            Sesi VDX-QRMA scan telah dihentikan dan koneksi USB QRMA-999 telah diputus dengan aman.
          </p>
          <p className="mt-2 text-xs leading-relaxed text-[#789cb4]">
            Jika tab browser tidak tertutup otomatis karena kebijakan keamanan browser, tekan{' '}
            <strong className="text-[#cde6f5]">Ctrl+W</strong> /{' '}
            <strong className="text-[#cde6f5]">⌘W</strong> atau tutup tab ini secara manual.
          </p>

          <div className="mt-6 grid grid-cols-2 gap-2.5">
            <button
              type="button"
              onClick={handleReopenApp}
              className="inline-flex cursor-pointer items-center justify-center gap-2 rounded border border-[#84bede]/45 bg-[#0c2234] px-4 py-2.5 text-xs font-semibold tracking-[0.1em] text-[#d8eef9] uppercase transition-colors hover:border-[#7de4ff]/70 hover:bg-[#173a56]"
            >
              <RotateCcw className="h-3.5 w-3.5" />
              Buka Kembali
            </button>
            <button
              type="button"
              onClick={tryCloseHostApp}
              className="inline-flex cursor-pointer items-center justify-center gap-2 rounded border border-[#ff7486]/70 bg-[#6e2234] px-4 py-2.5 text-xs font-semibold tracking-[0.1em] text-[#fff0f2] uppercase transition-colors hover:bg-[#8c2c42]"
            >
              <X className="h-3.5 w-3.5" />
              Tutup Tab
            </button>
          </div>
        </div>
      </main>
    );
  }

  return (
    <div className="relative h-screen w-screen overflow-hidden bg-[#07111b]">
      <iframe
        key={sessionKey}
        src="/VDX-ANALYZER.html"
        title="VDX-QRMA scan"
        allow="hid; usb; fullscreen; web-share"
        allowFullScreen
        className="h-full w-full border-0"
      />
    </div>
  );
}
