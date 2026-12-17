package com.artiva.explorer.dev;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * هيكل تجريبي فقط.
 * يقرأ أحدث ملف للمستكشف من مجلد Download/ARTIVA إن وجد،
 * ويقبل الاسم بالشرطات السفلية أو بصيغة x5f أو بدون شرطات،
 * وإلا يشغّل النسخة المضمّنة في assets.
 * الجسر في هذه التجربة قراءة فقط: لا حذف ولا نقل ولا كتابة.
 */
public class MainActivity extends Activity {

    private WebView web;
    private File loadedFile;
    private long loadedModified;
    private boolean loadedExternal;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "ArtivaNative");
        loadApp();
    }

    private File devFolder() {
        return new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "ARTIVA");
    }

    private File findLatestHtml() {
        File[] files = devFolder().listFiles();
        if (files == null) return null;
        Pattern pattern = Pattern.compile("(?i)Artiva(?:_Explorer_v|_x5f_Explorer_x5f_v|ExplorerV)(\\d+)\\.html");
        File best = null;
        int bestVersion = -1;
        for (File file : files) {
            if (!file.isFile()) continue;
            Matcher matcher = pattern.matcher(file.getName());
            if (matcher.matches()) {
                int version = Integer.parseInt(matcher.group(1));
                if (version > bestVersion) {
                    bestVersion = version;
                    best = file;
                }
            }
        }
        return best;
    }

    private void loadApp() {
        File external = findLatestHtml();
        if (external != null) {
            loadedFile = external;
            loadedModified = external.lastModified();
            loadedExternal = true;
            web.loadUrl(Uri.fromFile(external).toString());
        } else {
            loadedFile = null;
            loadedModified = 0;
            loadedExternal = false;
            web.loadUrl("file:///android_asset/index.html");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web == null) return;
        File external = findLatestHtml();
        boolean changed = external != null && (!loadedExternal
                || loadedFile == null
                || !external.getAbsolutePath().equals(loadedFile.getAbsolutePath())
                || external.lastModified() != loadedModified);
        if (changed) {
            loadApp();
        } else {
            // بعد الرجوع من شاشة منح الصلاحية: حدّث الواجهة لتظهر المواقع الحقيقية.
            web.evaluateJavascript("if(window.render)render()", null);
        }
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            moveTaskToBack(true);
            return;
        }
        web.evaluateJavascript(
                "(window.artivaBack ? artivaBack() : false)",
                value -> {
                    if (!"true".equals(value)) moveTaskToBack(true);
                });
    }

    public class Bridge {

        @JavascriptInterface
        public boolean hasAllFilesAccess() {
            if (Build.VERSION.SDK_INT >= 30) {
                return Environment.isExternalStorageManager();
            }
            return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }

        @JavascriptInterface
        public void requestAllFilesAccess() {
            runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        Intent intent = new Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                        intent.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    } else {
                        requestPermissions(
                                new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 7);
                    }
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public String getStorageVolumes() {
            JSONArray result = new JSONArray();
            try {
                StorageManager manager =
                        (StorageManager) getSystemService(STORAGE_SERVICE);
                if (manager != null) {
                    for (StorageVolume volume : manager.getStorageVolumes()) {
                        File dir = null;
                        if (Build.VERSION.SDK_INT >= 30) {
                            dir = volume.getDirectory();
                        }
                        if (dir == null && volume.isPrimary()) {
                            dir = Environment.getExternalStorageDirectory();
                        }
                        if (dir == null || !dir.exists()) continue;
                        result.put(volumeJson(volume, dir));
                    }
                }
                if (result.length() == 0) {
                    File dir = Environment.getExternalStorageDirectory();
                    JSONObject item = new JSONObject();
                    item.put("label", "التخزين الداخلي");
                    item.put("path", dir.getAbsolutePath());
                    item.put("removable", false);
                    item.put("primary", true);
                    StatFs stat = new StatFs(dir.getAbsolutePath());
                    item.put("total", stat.getTotalBytes());
                    item.put("free", stat.getAvailableBytes());
                    result.put(item);
                }
            } catch (Exception ignored) {
            }
            return result.toString();
        }

        private JSONObject volumeJson(StorageVolume volume, File dir) throws Exception {
            JSONObject item = new JSONObject();
            String label;
            if (volume.isPrimary()) {
                label = "التخزين الداخلي";
            } else if (volume.isRemovable()) {
                label = "بطاقة الذاكرة";
            } else {
                label = volume.getDescription(MainActivity.this);
                if (label == null || label.trim().isEmpty()) label = "موقع تخزين";
            }
            item.put("label", label);
            item.put("path", dir.getAbsolutePath());
            item.put("removable", volume.isRemovable());
            item.put("primary", volume.isPrimary());
            StatFs stat = new StatFs(dir.getAbsolutePath());
            item.put("total", stat.getTotalBytes());
            item.put("free", stat.getAvailableBytes());
            return item;
        }

        @JavascriptInterface
        public String listDirectory(String path) {
            JSONArray result = new JSONArray();
            try {
                File[] files = new File(path).listFiles();
                if (files != null) {
                    for (File file : files) {
                        JSONObject item = new JSONObject();
                        item.put("name", file.getName());
                        item.put("path", file.getAbsolutePath());
                        item.put("dir", file.isDirectory());
                        item.put("size", file.isDirectory() ? 0 : file.length());
                        item.put("modified", file.lastModified());
                        item.put("hidden", file.isHidden()
                                || file.getName().startsWith("."));
                        result.put(item);
                    }
                }
            } catch (Exception ignored) {
            }
            return result.toString();
        }

        @JavascriptInterface
        public String shellInfo() {
            return "{\"dev\":true,\"external\":" + loadedExternal + "}";
        }
    }
}
