package com.vdx.qrmascan;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Native Android bridge for saving PDF reports to Downloads and sharing via
 * Android's system share sheet (Bluetooth, WhatsApp, Email, Quick Share, etc.).
 */
public class QrmaFileBridge {
    private final Activity activity;

    public QrmaFileBridge(Activity activity, WebView webView) {
        this.activity = activity;
        if (webView != null) {
            webView.addJavascriptInterface(this, "QrmaNativeFiles");
        }
    }

    private static String sanitizePdfName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "Hasil-QRMA-999.pdf";
        }
        String clean = raw.replaceAll("[^a-zA-Z0-9._-]+", "_");
        while (clean.contains("..")) {
            clean = clean.replace("..", "_");
        }
        if (clean.startsWith(".") || clean.isEmpty()) {
            clean = "Hasil-QRMA-999.pdf";
        }
        if (!clean.toLowerCase().endsWith(".pdf")) {
            clean = clean + ".pdf";
        }
        return clean;
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .replace("\r", " ");
    }

    private void showToast(String msg) {
        activity.runOnUiThread(() -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show());
    }

    @JavascriptInterface
    public boolean isSupported() {
        return true;
    }

    @JavascriptInterface
    public String savePdfBase64(String base64, String rawFilename) {
        String filename = sanitizePdfName(rawFilename);
        if (base64 == null || base64.isEmpty()) {
            return "{\"ok\":false,\"error\":\"Data PDF kosong.\"}";
        }

        byte[] bytes;
        try {
            String cleanB64 = base64;
            int comma = cleanB64.indexOf(',');
            if (comma >= 0) {
                cleanB64 = cleanB64.substring(comma + 1);
            }
            bytes = Base64.decode(cleanB64, Base64.DEFAULT);
        } catch (Exception ex) {
            return "{\"ok\":false,\"error\":\"Format data PDF tidak valid.\"}";
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = activity.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                values.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VDX-QRMA-scan");
                values.put(MediaStore.Downloads.IS_PENDING, 1);

                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    return "{\"ok\":false,\"error\":\"Gagal membuat file di folder Download.\"}";
                }
                try (OutputStream out = resolver.openOutputStream(uri)) {
                    if (out == null) {
                        resolver.delete(uri, null, null);
                        return "{\"ok\":false,\"error\":\"Tidak dapat menulis ke folder Download.\"}";
                    }
                    out.write(bytes);
                    out.flush();
                }
                values.clear();
                values.put(MediaStore.Downloads.IS_PENDING, 0);
                resolver.update(uri, values, null, null);

                String savedPath = "Download/VDX-QRMA-scan/" + filename;
                showToast("PDF disimpan: " + savedPath);
                return "{\"ok\":true,\"path\":\"" + escapeJson(savedPath) + "\"}";
            } else {
                File dir = new File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "VDX-QRMA-scan"
                );
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                File outFile = new File(dir, filename);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(bytes);
                    fos.flush();
                }
                MediaScannerConnection.scanFile(
                        activity,
                        new String[]{outFile.getAbsolutePath()},
                        new String[]{"application/pdf"},
                        null
                );
                String savedPath = "Download/VDX-QRMA-scan/" + filename;
                showToast("PDF disimpan: " + savedPath);
                return "{\"ok\":true,\"path\":\"" + escapeJson(savedPath) + "\"}";
            }
        } catch (Exception ex) {
            return "{\"ok\":false,\"error\":\"" + escapeJson("Gagal menyimpan PDF: " + ex.getMessage()) + "\"}";
        }
    }

    @JavascriptInterface
    public String sharePdfBase64(String base64, String rawFilename, String title, String text) {
        String filename = sanitizePdfName(rawFilename);
        if (base64 == null || base64.isEmpty()) {
            return "{\"ok\":false,\"error\":\"Data PDF kosong.\"}";
        }

        byte[] bytes;
        try {
            String cleanB64 = base64;
            int comma = cleanB64.indexOf(',');
            if (comma >= 0) {
                cleanB64 = cleanB64.substring(comma + 1);
            }
            bytes = Base64.decode(cleanB64, Base64.DEFAULT);
        } catch (Exception ex) {
            return "{\"ok\":false,\"error\":\"Format data PDF tidak valid.\"}";
        }

        try {
            File shareDir = new File(activity.getCacheDir(), "shared_pdfs");
            if (!shareDir.exists()) {
                shareDir.mkdirs();
            }
            File outFile = new File(shareDir, filename);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(bytes);
                fos.flush();
            }

            String authority = activity.getPackageName() + ".fileprovider";
            Uri uri = FileProvider.getUriForFile(activity, authority, outFile);

            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/pdf");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            if (title != null && !title.isEmpty()) {
                send.putExtra(Intent.EXTRA_SUBJECT, title);
            }
            if (text != null && !text.isEmpty()) {
                send.putExtra(Intent.EXTRA_TEXT, text);
            }
            send.setClipData(ClipData.newUri(activity.getContentResolver(), filename, uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

            Intent chooser = Intent.createChooser(send, "Bagikan Laporan PDF (Bluetooth / Lainnya)");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.runOnUiThread(() -> {
                try {
                    activity.startActivity(chooser);
                } catch (Exception e) {
                    showToast("Gagal membuka menu berbagi: " + e.getMessage());
                }
            });
            return "{\"ok\":true}";
        } catch (Exception ex) {
            return "{\"ok\":false,\"error\":\"" + escapeJson("Gagal membuka menu berbagi PDF: " + ex.getMessage()) + "\"}";
        }
    }
}
