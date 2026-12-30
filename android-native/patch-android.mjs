import fs from 'fs';
import path from 'path';

const pkgPath = 'android/app/src/main/java/com/vdx/qrmascan';
fs.mkdirSync(pkgPath, { recursive: true });

// 1. Copy QrmaUsbBridge.java & QrmaFileBridge.java
fs.copyFileSync('android-native/QrmaUsbBridge.java', path.join(pkgPath, 'QrmaUsbBridge.java'));
fs.copyFileSync('android-native/QrmaFileBridge.java', path.join(pkgPath, 'QrmaFileBridge.java'));

// 2. Write MainActivity.java wired with QrmaUsbBridge and QrmaFileBridge
const mainActivity = `package com.vdx.qrmascan;

import android.os.Bundle;
import android.webkit.WebView;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private QrmaUsbBridge qrmaUsbBridge;
    private QrmaFileBridge qrmaFileBridge;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WebView webView = getBridge() != null ? getBridge().getWebView() : null;
        qrmaUsbBridge = new QrmaUsbBridge(this, webView);
        qrmaFileBridge = new QrmaFileBridge(this, webView);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (qrmaUsbBridge != null) {
            qrmaUsbBridge.onResume();
        }
    }

    @Override
    public void onDestroy() {
        if (qrmaUsbBridge != null) {
            qrmaUsbBridge.destroy();
            qrmaUsbBridge = null;
        }
        qrmaFileBridge = null;
        super.onDestroy();
    }
}
`;
fs.writeFileSync(path.join(pkgPath, 'MainActivity.java'), mainActivity, 'utf8');

// 3. Copy device_filter.xml
const xmlDir = 'android/app/src/main/res/xml';
fs.mkdirSync(xmlDir, { recursive: true });
fs.copyFileSync('android-native/device_filter.xml', path.join(xmlDir, 'device_filter.xml'));

// 3b. Ensure file_paths.xml allows FileProvider sharing of cache/shared_pdfs/
const filePathsXml = path.join(xmlDir, 'file_paths.xml');
if (fs.existsSync(filePathsXml)) {
  let fp = fs.readFileSync(filePathsXml, 'utf8');
  if (!fp.includes('shared_pdfs')) {
    fp = fp.replace(
      '</paths>',
      '    <cache-path name="shared_pdfs" path="shared_pdfs/" />\n</paths>'
    );
    fs.writeFileSync(filePathsXml, fp, 'utf8');
    console.log('Added shared_pdfs path to file_paths.xml');
  }
} else {
  const defaultFp = `<?xml version="1.0" encoding="utf-8"?>
<paths xmlns:android="http://schemas.android.com/apk/res/android">
    <external-path name="my_images" path="." />
    <cache-path name="my_cache_images" path="." />
    <cache-path name="shared_pdfs" path="shared_pdfs/" />
</paths>
`;
  fs.writeFileSync(filePathsXml, defaultFp, 'utf8');
  console.log('Created file_paths.xml with shared_pdfs path');
}

// 4. Patch AndroidManifest.xml (USB Host feature + USB_DEVICE_ATTACHED auto-launch)
const manifestPath = 'android/app/src/main/AndroidManifest.xml';
if (fs.existsSync(manifestPath)) {
  let manifest = fs.readFileSync(manifestPath, 'utf8');

  if (!manifest.includes('android.hardware.usb.host')) {
    manifest = manifest.replace(
      '<application',
      '<uses-feature android:name="android.hardware.usb.host" android:required="false" />\n    <application'
    );
  }

  if (!manifest.includes('USB_DEVICE_ATTACHED')) {
    const usbMeta = `
            <intent-filter>
                <action android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED" />
            </intent-filter>
            <meta-data
                android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED"
                android:resource="@xml/device_filter" />`;
    manifest = manifest.replace('</activity>', `${usbMeta}\n        </activity>`);
  }

  fs.writeFileSync(manifestPath, manifest, 'utf8');
  console.log('Patched AndroidManifest.xml successfully');
}

// 5. Copy custom app launcher icons (all densities + adaptive icon XML + white background)
const srcResDir = 'android-native/res';
const dstResDir = 'android/app/src/main/res';
if (fs.existsSync(srcResDir)) {
  fs.cpSync(srcResDir, dstResDir, { recursive: true, force: true });
  console.log('Copied custom Android launcher icons successfully');
}

// 6. Ensure Android app_name & activity title are exactly "VDX-QRMA scan"
const stringsPath = 'android/app/src/main/res/values/strings.xml';
if (fs.existsSync(stringsPath)) {
  let stringsXml = fs.readFileSync(stringsPath, 'utf8');
  stringsXml = stringsXml.replace(
    /<string name="app_name">[^<]*<\/string>/,
    '<string name="app_name">VDX-QRMA scan</string>'
  );
  stringsXml = stringsXml.replace(
    /<string name="title_activity_main">[^<]*<\/string>/,
    '<string name="title_activity_main">VDX-QRMA scan</string>'
  );
  fs.writeFileSync(stringsPath, stringsXml, 'utf8');
  console.log('Updated strings.xml app_name to VDX-QRMA scan');
}

console.log('Patched Android project with QrmaUsbBridge, QrmaFileBridge, icons, and VDX-QRMA scan name successfully');
