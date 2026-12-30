package com.vdx.qrmascan;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native Android USB Host OTG bridge for QRMA-999 (VID 0x5608, PID 0x0808).
 * Protocol matches NEW_PCA(1)(1).txt PCAPNG capture:
 *   Interface 0 (HID), EP IN 0x81 (8 bytes), EP OUT 0x02 (8 bytes)
 *   IN:  [0x08, sensorByte, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06]
 *   OUT: [0x01, barMask, 0x03, onesDigit, tensDigit, ledMask, 0x00, 0x00]
 */
public class QrmaUsbBridge {
    private static final int TARGET_VID = 0x5608;
    private static final int TARGET_PID = 0x0808;
    private static final String ACTION_USB_PERMISSION = "com.vdx.qrmascan.USB_PERMISSION";

    private final Activity activity;
    private final UsbManager usbManager;
    private final Object lock = new Object();
    private final AtomicBoolean reading = new AtomicBoolean(false);
    private final ExecutorService writeExecutor = Executors.newSingleThreadExecutor();

    private UsbDevice currentDevice;
    private UsbDeviceConnection connection;
    private UsbInterface usbInterface;
    private UsbEndpoint epIn;
    private UsbEndpoint epOut;
    private Thread readThread;

    private volatile boolean connected = false;
    private volatile boolean connecting = false;
    private volatile String deviceName = "";
    private volatile String lastError = "";
    private volatile String lastHexPacket = "";
    private volatile long lastPacketAt = 0L;
    private volatile long packetSeq = 0L;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (action == null) return;

            UsbDevice dev;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
            } else {
                dev = getDeviceLegacy(intent);
            }

            if (ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                connecting = false;
                if (granted && dev != null && isTargetDevice(dev)) {
                    openDevice(dev);
                } else {
                    lastError = "Izin USB OTG ditolak. Tekan USB QRMA dan izinkan akses.";
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                if (dev != null && isTargetDevice(dev) && !connected) {
                    connectDevice(dev);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                if (dev != null && currentDevice != null
                        && dev.getDeviceId() == currentDevice.getDeviceId()) {
                    closeConnection("USB OTG QRMA-999 terputus. Sambungkan kembali kabel OTG.");
                }
            }
        }
    };

    @SuppressWarnings("deprecation")
    private static UsbDevice getDeviceLegacy(Intent intent) {
        return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    public QrmaUsbBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.usbManager = (UsbManager) activity.getSystemService(Context.USB_SERVICE);
        registerReceivers();
        if (webView != null) {
            webView.addJavascriptInterface(this, "QrmaNativeUsb");
            NativeExitBridge exitBridge = new NativeExitBridge(activity, this);
            webView.addJavascriptInterface(exitBridge, "Android");
            webView.addJavascriptInterface(exitBridge, "AndroidInterface");
        }
        // Try auto-connect immediately if QRMA-999 is already plugged in
        autoConnectInternal();
    }

    public static class NativeExitBridge {
        private final Activity activity;
        private final QrmaUsbBridge usbBridge;

        NativeExitBridge(Activity activity, QrmaUsbBridge usbBridge) {
            this.activity = activity;
            this.usbBridge = usbBridge;
        }

        private void closeAppNow() {
            try {
                if (usbBridge != null) {
                    usbBridge.disconnect();
                }
            } catch (Exception ignored) {
            }
            activity.runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        activity.finishAndRemoveTask();
                    } else {
                        activity.finishAffinity();
                    }
                } catch (Exception e) {
                    try {
                        activity.finishAffinity();
                    } catch (Exception ignored) {
                        activity.finish();
                    }
                }
            });
        }

        @JavascriptInterface
        public void exitApp() {
            closeAppNow();
        }

        @JavascriptInterface
        public void closeApp() {
            closeAppNow();
        }

        @JavascriptInterface
        public void finish() {
            closeAppNow();
        }
    }

    private void registerReceivers() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            activity.registerReceiver(usbReceiver, filter);
        }
        receiverRegistered = true;
    }

    public void onResume() {
        if (!connected && !connecting) {
            autoConnectInternal();
        }
    }

    public void destroy() {
        closeConnection("");
        try {
            writeExecutor.shutdownNow();
        } catch (Exception ignored) {
        }
        if (receiverRegistered) {
            try {
                activity.unregisterReceiver(usbReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
    }

    private boolean isTargetDevice(UsbDevice dev) {
        return dev != null && dev.getVendorId() == TARGET_VID && dev.getProductId() == TARGET_PID;
    }

    private UsbDevice findTargetDevice() {
        if (usbManager == null) return null;
        HashMap<String, UsbDevice> map = usbManager.getDeviceList();
        if (map == null || map.isEmpty()) return null;
        for (UsbDevice dev : map.values()) {
            if (isTargetDevice(dev)) {
                return dev;
            }
        }
        return null;
    }

    private void autoConnectInternal() {
        UsbDevice dev = findTargetDevice();
        if (dev == null) return;
        if (usbManager.hasPermission(dev)) {
            openDevice(dev);
        }
    }

    private void connectDevice(UsbDevice dev) {
        if (usbManager == null || dev == null) return;
        if (usbManager.hasPermission(dev)) {
            openDevice(dev);
            return;
        }
        connecting = true;
        lastError = "";
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        Intent permIntent = new Intent(ACTION_USB_PERMISSION);
        permIntent.setPackage(activity.getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(activity, 0, permIntent, flags);
        usbManager.requestPermission(dev, pi);
    }

    private boolean openDevice(UsbDevice dev) {
        synchronized (lock) {
            closeLocked("");
            if (usbManager == null) {
                lastError = "Layanan USB Host tidak tersedia di perangkat ini.";
                return false;
            }
            UsbDeviceConnection conn = usbManager.openDevice(dev);
            if (conn == null) {
                lastError = "Gagal membuka USB QRMA-999. Cabut lalu pasang ulang kabel OTG.";
                return false;
            }

            UsbInterface chosenIface = null;
            UsbEndpoint foundIn = null;
            UsbEndpoint foundOut = null;

            for (int i = 0; i < dev.getInterfaceCount(); i++) {
                UsbInterface iface = dev.getInterface(i);
                UsbEndpoint tmpIn = null;
                UsbEndpoint tmpOut = null;
                for (int e = 0; e < iface.getEndpointCount(); e++) {
                    UsbEndpoint ep = iface.getEndpoint(e);
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN && tmpIn == null) {
                        tmpIn = ep;
                    } else if (ep.getDirection() == UsbConstants.USB_DIR_OUT && tmpOut == null) {
                        tmpOut = ep;
                    }
                }
                if (tmpIn != null && tmpOut != null) {
                    chosenIface = iface;
                    foundIn = tmpIn;
                    foundOut = tmpOut;
                    break;
                }
            }

            if (chosenIface == null || foundIn == null) {
                conn.close();
                lastError = "Antarmuka HID QRMA-999 tidak ditemukan.";
                return false;
            }

            if (!conn.claimInterface(chosenIface, true)) {
                conn.close();
                lastError = "Gagal mengklaim antarmuka USB QRMA-999.";
                return false;
            }

            currentDevice = dev;
            connection = conn;
            usbInterface = chosenIface;
            epIn = foundIn;
            epOut = foundOut;
            deviceName = dev.getProductName() != null ? dev.getProductName() : "QRMA-999";
            lastError = "";
            connecting = false;
            connected = true;
            lastPacketAt = 0L;
            lastHexPacket = "";

            startReadLoopLocked();
            return true;
        }
    }

    private void startReadLoopLocked() {
        reading.set(true);
        final UsbDeviceConnection conn = connection;
        final UsbEndpoint in = epIn;
        final int bufSize = Math.max(8, in.getMaxPacketSize());

        readThread = new Thread(() -> {
            byte[] buf = new byte[bufSize];
            while (reading.get()) {
                int len;
                try {
                    len = conn.bulkTransfer(in, buf, buf.length, 250);
                } catch (Exception ex) {
                    if (reading.get()) {
                        closeConnection("USB OTG QRMA-999 terputus.");
                    }
                    break;
                }
                if (len >= 8) {
                    StringBuilder sb = new StringBuilder(16);
                    for (int i = 0; i < 8; i++) {
                        int v = buf[i] & 0xFF;
                        if (v < 16) sb.append('0');
                        sb.append(Integer.toHexString(v));
                    }
                    lastHexPacket = sb.toString();
                    lastPacketAt = System.currentTimeMillis();
                    packetSeq++;
                }
            }
        }, "QrmaUsbRead");
        readThread.setDaemon(true);
        readThread.start();
    }

    private void closeConnection(String errMsg) {
        synchronized (lock) {
            closeLocked(errMsg);
        }
    }

    private void closeLocked(String errMsg) {
        reading.set(false);
        Thread t = readThread;
        readThread = null;
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(150);
            } catch (InterruptedException ignored) {
            }
        }
        if (connection != null) {
            try {
                if (usbInterface != null) {
                    connection.releaseInterface(usbInterface);
                }
            } catch (Exception ignored) {
            }
            try {
                connection.close();
            } catch (Exception ignored) {
            }
            connection = null;
        }
        usbInterface = null;
        epIn = null;
        epOut = null;
        currentDevice = null;
        connected = false;
        connecting = false;
        lastPacketAt = 0L;
        lastHexPacket = "";
        if (errMsg != null && !errMsg.isEmpty()) {
            lastError = errMsg;
        }
    }

    // ---- JavaScript Interface methods ----

    @JavascriptInterface
    public boolean isSupported() {
        return usbManager != null;
    }

    @JavascriptInterface
    public boolean isConnected() {
        return connected;
    }

    @JavascriptInterface
    public boolean isConnecting() {
        return connecting;
    }

    @JavascriptInterface
    public boolean hasDevice() {
        return findTargetDevice() != null;
    }

    @JavascriptInterface
    public boolean autoConnect() {
        if (connected) return true;
        if (connecting) return false;
        UsbDevice dev = findTargetDevice();
        if (dev == null) return false;
        if (usbManager.hasPermission(dev)) {
            return openDevice(dev);
        }
        return false;
    }

    @JavascriptInterface
    public boolean connect() {
        if (connected) return true;
        UsbDevice dev = findTargetDevice();
        if (dev == null) {
            StringBuilder found = new StringBuilder();
            if (usbManager != null) {
                HashMap<String, UsbDevice> map = usbManager.getDeviceList();
                if (map != null && !map.isEmpty()) {
                    for (UsbDevice d : map.values()) {
                        if (found.length() > 0) found.append(", ");
                        found.append(String.format("%04x:%04x", d.getVendorId(), d.getProductId()));
                    }
                }
            }
            if (found.length() > 0) {
                lastError = "QRMA-999 (5608:0808) tidak cocok. Perangkat USB terdeteksi: " + found;
            } else {
                lastError = "QRMA-999 (5608:0808) tidak terdeteksi di OTG. Pastikan kabel OTG & daya alat menyala.";
            }
            return false;
        }
        connectDevice(dev);
        return connected;
    }

    @JavascriptInterface
    public void disconnect() {
        sendHexNow("0100030000000000");
        closeConnection("");
        lastError = "";
    }

    private boolean sendHexNow(String hex) {
        if (hex == null || hex.length() < 16) return false;
        UsbDeviceConnection conn;
        UsbEndpoint out;
        synchronized (lock) {
            conn = connection;
            out = epOut;
        }
        if (conn == null || out == null) return false;
        int len = hex.length() / 2;
        byte[] data = new byte[len];
        for (int i = 0; i < len; i++) {
            try {
                data[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        try {
            int sent = conn.bulkTransfer(out, data, data.length, 150);
            return sent > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    @JavascriptInterface
    public boolean sendHex(String hex) {
        if (hex == null || hex.length() < 16 || !connected) return false;
        try {
            writeExecutor.execute(() -> sendHexNow(hex));
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    @JavascriptInterface
    public String getStateJson() {
        String escName = escapeJson(deviceName);
        String escErr = escapeJson(lastError);
        String escHex = escapeJson(lastHexPacket);
        return "{"
                + "\"connected\":" + connected + ","
                + "\"connecting\":" + connecting + ","
                + "\"deviceName\":\"" + escName + "\","
                + "\"error\":\"" + escErr + "\","
                + "\"hex\":\"" + escHex + "\","
                + "\"seq\":" + packetSeq + ","
                + "\"lastPacketAt\":" + lastPacketAt
                + "}";
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .replace("\r", " ");
    }
}
