package com.artiva.explorer.dev;

import android.Manifest;
import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Process;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * هيكل تجريبي، الإصدار الثاني.
 * يقرأ أحدث ملف Artiva_Explorer_v*.html من مجلد Download/ARTIVA إن وجد،
 * وإلا يشغّل النسخة المضمّنة في assets.
 * الجسر في هذا الإصدار كامل: فتح خارجي ومشاركة ونسخ ونقل وحذف
 * وإعادة تسمية وضغط وفك ضغط ZIP، إضافة إلى الصوت والإضاءة والاتجاه.
 */
public class MainActivity extends Activity {

    private WebView web;
    private File loadedFile;
    private long loadedModified;
    private boolean loadedExternal;
    private final ExecutorService ops = Executors.newSingleThreadExecutor();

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
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "ArtivaNative");
        loadApp();
    }

    private File downloadsDir() {
        return Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
    }

    private File devFolder() {
        return new File(downloadsDir(), "ARTIVA");
    }

    private File findLatestHtml() {
        Pattern pattern = Pattern.compile(
                "(?i)Artiva_?Explorer_?v(\\d+)\\.html");
        File best = null;
        int bestVersion = -1;
        File[] folders = new File[]{devFolder(), downloadsDir()};
        for (File folder : folders) {
            File[] files = folder.listFiles();
            if (files == null) continue;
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

    @Override
    protected void onDestroy() {
        ops.shutdownNow();
        super.onDestroy();
    }

    // ---------- أدوات مشتركة ----------

    static JSONObject okJson() {
        JSONObject r = new JSONObject();
        try {
            r.put("ok", true);
        } catch (Exception ignored) {
        }
        return r;
    }

    static JSONObject errJson(String message) {
        JSONObject r = new JSONObject();
        try {
            r.put("ok", false);
            r.put("error", message);
        } catch (Exception ignored) {
        }
        return r;
    }

    static String msgOf(Exception e) {
        String m = e.getMessage();
        return (m == null || m.trim().isEmpty()) ? e.toString() : m;
    }

    static String extOf(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(i + 1).toLowerCase() : "";
    }

    static String mimeFor(String name) {
        String ext = extOf(name);
        switch (ext) {
            case "apk":
                return "application/vnd.android.package-archive";
            case "zip":
            case "jar":
                return "application/zip";
            case "rar":
                return "application/x-rar-compressed";
            case "7z":
                return "application/x-7z-compressed";
            case "tar":
                return "application/x-tar";
            case "gz":
                return "application/gzip";
            case "html":
            case "htm":
                return "text/html";
            case "pdf":
                return "application/pdf";
            case "txt":
            case "log":
            case "md":
                return "text/plain";
            case "doc":
                return "application/msword";
            case "docx":
                return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xls":
                return "application/vnd.ms-excel";
            case "xlsx":
                return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "ppt":
                return "application/vnd.ms-powerpoint";
            case "pptx":
                return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "mkv":
                return "video/x-matroska";
            case "avi":
                return "video/x-msvideo";
            case "flac":
                return "audio/flac";
            case "opus":
                return "audio/opus";
            case "heic":
                return "image/heic";
            case "heif":
                return "image/heif";
            default:
                String mime = MimeTypeMap.getSingleton()
                        .getMimeTypeFromExtension(ext);
                return mime != null ? mime : "application/octet-stream";
        }
    }

    private Uri providerUri(File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(getPackageName() + ".files")
                .appendPath("file")
                .appendQueryParameter("path", file.getAbsolutePath())
                .build();
    }

    private void scan(String path) {
        try {
            MediaScannerConnection.scanFile(
                    this, new String[]{path}, null, null);
        } catch (Exception ignored) {
        }
    }

    private void runOp(String id, Callable<JSONObject> task) {
        ops.execute(() -> {
            JSONObject result;
            try {
                result = task.call();
                if (result == null) result = okJson();
            } catch (Exception e) {
                result = errJson(msgOf(e));
            }
            final String json = result.toString();
            runOnUiThread(() -> {
                if (web != null) {
                    web.evaluateJavascript(
                            "window.artivaOpDone&&artivaOpDone("
                                    + JSONObject.quote(id) + ","
                                    + JSONObject.quote(json) + ")",
                            null);
                }
            });
        });
    }

    static File uniqueDest(File dir, String name, boolean isDir) {
        File dest = new File(dir, name);
        if (!dest.exists()) return dest;
        String base = name;
        String ext = "";
        if (!isDir) {
            int i = name.lastIndexOf('.');
            if (i > 0) {
                base = name.substring(0, i);
                ext = name.substring(i);
            }
        }
        for (int n = 1; n < 10000; n++) {
            dest = new File(dir, base + " (" + n + ")" + ext);
            if (!dest.exists()) return dest;
        }
        return dest;
    }

    static void copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buffer = new byte[65536];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
        }
    }

    static void copyRecursive(File src, File dest) throws Exception {
        if (src.isDirectory()) {
            if (!dest.exists() && !dest.mkdirs()) {
                throw new Exception("تعذر إنشاء المجلد: " + dest.getName());
            }
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyRecursive(child, new File(dest, child.getName()));
                }
            }
        } else {
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (InputStream in = new BufferedInputStream(new FileInputStream(src));
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                copyStream(in, out);
            }
            dest.setLastModified(src.lastModified());
        }
    }

    static boolean deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursive(child);
            }
        }
        return file.delete();
    }

    static void addToZip(File file, String entryName, ZipOutputStream zos)
            throws Exception {
        if (file.isDirectory()) {
            zos.putNextEntry(new ZipEntry(entryName + "/"));
            zos.closeEntry();
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    addToZip(child, entryName + "/" + child.getName(), zos);
                }
            }
        } else {
            zos.putNextEntry(new ZipEntry(entryName));
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                copyStream(in, zos);
            }
            zos.closeEntry();
        }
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
        public String getApkIcon(String path) {
            try {
                PackageManager pm = getPackageManager();
                PackageInfo info = pm.getPackageArchiveInfo(path, 0);
                if (info == null || info.applicationInfo == null) return "";
                ApplicationInfo app = info.applicationInfo;
                app.sourceDir = path;
                app.publicSourceDir = path;
                Drawable icon = app.loadIcon(pm);
                if (icon == null) return "";
                int size = 144;
                Bitmap bmp = Bitmap.createBitmap(
                        size, size, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bmp);
                icon.setBounds(0, 0, size, size);
                icon.draw(canvas);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                return "data:image/png;base64," + Base64.encodeToString(
                        out.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public String getApkInfo(String path) {
            JSONObject result = new JSONObject();
            try {
                PackageManager pm = getPackageManager();
                PackageInfo info = pm.getPackageArchiveInfo(path, 0);
                if (info == null || info.applicationInfo == null) {
                    result.put("ok", false);
                    return result.toString();
                }
                ApplicationInfo app = info.applicationInfo;
                app.sourceDir = path;
                app.publicSourceDir = path;
                result.put("ok", true);
                result.put("label", String.valueOf(app.loadLabel(pm)));
                result.put("packageName", info.packageName);
                result.put("versionName",
                        info.versionName == null ? "" : info.versionName);
                result.put("versionCode", Build.VERSION.SDK_INT >= 28
                        ? info.getLongVersionCode() : info.versionCode);
            } catch (Exception e) {
                try { result.put("ok", false); } catch (Exception ignored) {}
            }
            return result.toString();
        }


        @JavascriptInterface
        public boolean hasPermission(String name) {
            try {
                return checkSelfPermission(name)
                        == PackageManager.PERMISSION_GRANTED;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void requestAllPermissions() {
            runOnUiThread(() -> {
                String[] all = new String[]{
                        "android.permission.READ_EXTERNAL_STORAGE",
                        "android.permission.WRITE_EXTERNAL_STORAGE",
                        "android.permission.READ_MEDIA_IMAGES",
                        "android.permission.READ_MEDIA_VIDEO",
                        "android.permission.READ_MEDIA_AUDIO",
                        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
                        "android.permission.ACCESS_MEDIA_LOCATION",
                        "android.permission.POST_NOTIFICATIONS",
                        "android.permission.CAMERA",
                        "android.permission.RECORD_AUDIO",
                        "android.permission.ACCESS_FINE_LOCATION",
                        "android.permission.ACCESS_COARSE_LOCATION",
                        "android.permission.BLUETOOTH_CONNECT",
                        "android.permission.BLUETOOTH_SCAN",
                        "android.permission.BLUETOOTH_ADVERTISE",
                        "android.permission.NEARBY_WIFI_DEVICES",
                        "android.permission.READ_CONTACTS",
                        "android.permission.WRITE_CONTACTS",
                        "android.permission.GET_ACCOUNTS",
                        "android.permission.READ_CALENDAR",
                        "android.permission.WRITE_CALENDAR",
                        "android.permission.READ_PHONE_STATE"
                };
                ArrayList<String> need = new ArrayList<>();
                for (String p : all) {
                    if (checkSelfPermission(p)
                            != PackageManager.PERMISSION_GRANTED) {
                        need.add(p);
                    }
                }
                if (!need.isEmpty()) {
                    requestPermissions(need.toArray(new String[0]), 11);
                }
            });
        }

        @JavascriptInterface
        public boolean hasSpecialAccess(String kind) {
            try {
                switch (kind) {
                    case "all_files":
                        return Build.VERSION.SDK_INT < 30
                                || Environment.isExternalStorageManager();
                    case "install":
                        return getPackageManager()
                                .canRequestPackageInstalls();
                    case "overlay":
                        return Settings.canDrawOverlays(this);
                    case "write_settings":
                        return Settings.System.canWrite(this);
                    case "usage_stats":
                        AppOpsManager appOps = (AppOpsManager)
                                getSystemService(APP_OPS_SERVICE);
                        return appOps != null && appOps.checkOpNoThrow(
                                AppOpsManager.OPSTR_GET_USAGE_STATS,
                                Process.myUid(), getPackageName())
                                == AppOpsManager.MODE_ALLOWED;
                    default:
                        return false;
                }
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void requestSpecialAccess(String kind) {
            runOnUiThread(() -> {
                Intent intent;
                Uri pkg = Uri.parse("package:" + getPackageName());
                switch (kind) {
                    case "all_files":
                        intent = new Intent(Settings
                                .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                        intent.setData(pkg);
                        break;
                    case "install":
                        intent = new Intent(Settings
                                .ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                        intent.setData(pkg);
                        break;
                    case "overlay":
                        intent = new Intent(Settings
                                .ACTION_MANAGE_OVERLAY_PERMISSION);
                        intent.setData(pkg);
                        break;
                    case "write_settings":
                        intent = new Intent(Settings
                                .ACTION_MANAGE_WRITE_SETTINGS);
                        intent.setData(pkg);
                        break;
                    case "usage_stats":
                        intent = new Intent(
                                Settings.ACTION_USAGE_ACCESS_SETTINGS);
                        break;
                    case "battery":
                        intent = new Intent(Settings
                                .ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        intent.setData(pkg);
                        break;
                    case "exact_alarm":
                        if (Build.VERSION.SDK_INT >= 31) {
                            intent = new Intent(Settings
                                    .ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                            intent.setData(pkg);
                        } else {
                            intent = new Intent(Settings
                                    .ACTION_APPLICATION_DETAILS_SETTINGS);
                            intent.setData(pkg);
                        }
                        break;
                    case "notifications":
                        intent = new Intent(Settings
                                .ACTION_APP_NOTIFICATION_SETTINGS);
                        intent.putExtra(Settings.EXTRA_APP_PACKAGE,
                                getPackageName());
                        break;
                    default:
                        intent = new Intent(Settings
                                .ACTION_APPLICATION_DETAILS_SETTINGS);
                        intent.setData(pkg);
                        break;
                }
                try {
                    startActivity(intent);
                } catch (Exception e) {
                    try {
                        Intent fallback = new Intent(Settings
                                .ACTION_APPLICATION_DETAILS_SETTINGS);
                        fallback.setData(pkg);
                        startActivity(fallback);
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
            return "{\"dev\":true,\"ops\":true,\"shell\":2,\"external\":"
                    + loadedExternal + "}";
        }

        // ---------- فتح خارجي ومشاركة ----------

        @JavascriptInterface
        public String openFile(String path, boolean chooser) {
            try {
                File file = new File(path);
                if (!file.exists()) {
                    return errJson("الملف غير موجود، يمكن انحذف أو انتقل").toString();
                }
                if ("apk".equals(extOf(file.getName()))
                        && Build.VERSION.SDK_INT >= 26
                        && !getPackageManager().canRequestPackageInstalls()) {
                    runOnUiThread(() -> {
                        try {
                            Intent intent = new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                            intent.setData(Uri.parse("package:" + getPackageName()));
                            startActivity(intent);
                        } catch (Exception ignored) {
                        }
                    });
                    return errJson("اسمح أولا بتثبيت التطبيقات من مستكشف ARTIVA، "
                            + "وبعدها ارجع واضغط الملف مرة ثانية").toString();
                }
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(providerUri(file), mimeFor(file.getName()));
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (chooser) {
                    Intent pick = Intent.createChooser(intent, "فتح بواسطة");
                    pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    runOnUiThread(() -> {
                        try {
                            startActivity(pick);
                        } catch (Exception ignored) {
                        }
                    });
                    return okJson().toString();
                }
                List<ResolveInfo> apps = getPackageManager()
                        .queryIntentActivities(intent,
                                PackageManager.MATCH_DEFAULT_ONLY);
                boolean found = false;
                if (apps != null) {
                    for (ResolveInfo info : apps) {
                        if (info.activityInfo != null
                                && !getPackageName().equals(
                                        info.activityInfo.packageName)) {
                            found = true;
                            break;
                        }
                    }
                }
                if (!found) {
                    return errJson("ما فيش تطبيق مثبت يفتح هذا النوع، "
                            + "جرّب «فتح بواسطة» من الخيارات").toString();
                }
                runOnUiThread(() -> {
                    try {
                        startActivity(intent);
                    } catch (Exception ignored) {
                    }
                });
                return okJson().toString();
            } catch (Exception e) {
                return errJson(msgOf(e)).toString();
            }
        }

        @JavascriptInterface
        public String shareFile(String path) {
            try {
                File file = new File(path);
                if (!file.exists()) {
                    return errJson("الملف غير موجود").toString();
                }
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType(mimeFor(file.getName()));
                intent.putExtra(Intent.EXTRA_STREAM, providerUri(file));
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                Intent pick = Intent.createChooser(intent, "مشاركة");
                pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> {
                    try {
                        startActivity(pick);
                    } catch (Exception ignored) {
                    }
                });
                return okJson().toString();
            } catch (Exception e) {
                return errJson(msgOf(e)).toString();
            }
        }

        // ---------- صوت وإضاءة واتجاه ----------

        @JavascriptInterface
        public int getVolume() {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                return max > 0 ? Math.round(cur * 100f / max) : 0;
            } catch (Exception e) {
                return 0;
            }
        }

        @JavascriptInterface
        public void setVolume(int percent) {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int value = Math.round(
                        Math.max(0, Math.min(100, percent)) * max / 100f);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0);
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void setBrightness(float value) {
            runOnUiThread(() -> {
                try {
                    WindowManager.LayoutParams params =
                            getWindow().getAttributes();
                    params.screenBrightness = value < 0
                            ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                            : Math.max(0.01f, Math.min(1f, value));
                    getWindow().setAttributes(params);
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public void setOrientation(String mode) {
            runOnUiThread(() -> {
                try {
                    if ("landscape".equals(mode)) {
                        setRequestedOrientation(
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    } else if ("portrait".equals(mode)) {
                        setRequestedOrientation(
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
                    } else {
                        setRequestedOrientation(
                                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    }
                } catch (Exception ignored) {
                }
            });
        }

        // ---------- محتويات المضغوط ----------

        @JavascriptInterface
        public String listArchive(String path) {
            String ext = extOf(new File(path).getName());
            if (!"zip".equals(ext) && !"apk".equals(ext) && !"jar".equals(ext)) {
                return errJson("عرض المحتويات للـ ZIP حاليا").toString();
            }
            JSONArray result = new JSONArray();
            try (ZipFile zip = new ZipFile(new File(path))) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                int count = 0;
                while (entries.hasMoreElements() && count < 2000) {
                    ZipEntry entry = entries.nextElement();
                    JSONObject item = new JSONObject();
                    item.put("name", entry.getName());
                    item.put("dir", entry.isDirectory());
                    item.put("size", Math.max(0, entry.getSize()));
                    result.put(item);
                    count++;
                }
            } catch (Exception e) {
                return errJson(msgOf(e)).toString();
            }
            return result.toString();
        }

        // ---------- عمليات غير متزامنة ----------

        @JavascriptInterface
        public void copyFile(String id, String src, String destDir) {
            runOp(id, () -> {
                File source = new File(src);
                File dir = new File(destDir);
                if (!source.exists()) throw new Exception("الملف غير موجود");
                if (!dir.isDirectory()) throw new Exception("مجلد الوجهة غير موجود");
                if (source.isDirectory()) {
                    String s = source.getCanonicalPath();
                    String d = dir.getCanonicalPath();
                    if (d.equals(s) || d.startsWith(s + File.separator)) {
                        throw new Exception("ما يصح تنسخ مجلد داخل نفسه");
                    }
                }
                File dest = uniqueDest(dir, source.getName(), source.isDirectory());
                copyRecursive(source, dest);
                scan(dest.getAbsolutePath());
                JSONObject r = okJson();
                r.put("path", dest.getAbsolutePath());
                return r;
            });
        }

        @JavascriptInterface
        public void moveFile(String id, String src, String destDir) {
            runOp(id, () -> {
                File source = new File(src);
                File dir = new File(destDir);
                if (!source.exists()) throw new Exception("الملف غير موجود");
                if (!dir.isDirectory()) throw new Exception("مجلد الوجهة غير موجود");
                if (source.isDirectory()) {
                    String s = source.getCanonicalPath();
                    String d = dir.getCanonicalPath();
                    if (d.equals(s) || d.startsWith(s + File.separator)) {
                        throw new Exception("ما يصح تنقل مجلد داخل نفسه");
                    }
                }
                File dest = uniqueDest(dir, source.getName(), source.isDirectory());
                if (!source.renameTo(dest)) {
                    copyRecursive(source, dest);
                    if (!deleteRecursive(source)) {
                        throw new Exception("تم النسخ لكن تعذر حذف الأصل");
                    }
                }
                scan(src);
                scan(dest.getAbsolutePath());
                JSONObject r = okJson();
                r.put("path", dest.getAbsolutePath());
                return r;
            });
        }

        @JavascriptInterface
        public void deleteFile(String id, String path) {
            runOp(id, () -> {
                File file = new File(path);
                if (!file.exists()) throw new Exception("الملف غير موجود");
                String canonical = file.getCanonicalPath();
                String root = Environment.getExternalStorageDirectory()
                        .getCanonicalPath();
                if (canonical.equals("/") || canonical.equals(root)
                        || canonical.split("/").length <= 3) {
                    throw new Exception("هذا موقع تخزين أساسي، ما يصح حذفه");
                }
                if (!deleteRecursive(file) || file.exists()) {
                    throw new Exception("تعذر حذف بعض العناصر، يمكنها محمية");
                }
                scan(path);
                return okJson();
            });
        }

        @JavascriptInterface
        public void renameFile(String id, String path, String newName) {
            runOp(id, () -> {
                String name = newName == null ? "" : newName.trim();
                if (name.isEmpty() || name.contains("/")
                        || name.equals(".") || name.equals("..")) {
                    throw new Exception("الاسم غير صالح");
                }
                File source = new File(path);
                if (!source.exists()) throw new Exception("الملف غير موجود");
                File dest = new File(source.getParentFile(), name);
                if (dest.exists()) {
                    throw new Exception("فيه ملف أو مجلد بنفس الاسم");
                }
                if (!source.renameTo(dest)) {
                    throw new Exception("تعذرت إعادة التسمية");
                }
                scan(path);
                scan(dest.getAbsolutePath());
                JSONObject r = okJson();
                r.put("path", dest.getAbsolutePath());
                return r;
            });
        }

        @JavascriptInterface
        public void createFolder(String id, String parent, String name) {
            runOp(id, () -> {
                String folderName = name == null ? "" : name.trim();
                if (folderName.isEmpty() || folderName.contains("/")) {
                    throw new Exception("الاسم غير صالح");
                }
                File dest = new File(new File(parent), folderName);
                if (dest.exists()) {
                    throw new Exception("فيه مجلد أو ملف بنفس الاسم");
                }
                if (!dest.mkdirs()) throw new Exception("تعذر إنشاء المجلد");
                JSONObject r = okJson();
                r.put("path", dest.getAbsolutePath());
                return r;
            });
        }

        @JavascriptInterface
        public void compressFile(String id, String path) {
            runOp(id, () -> {
                File source = new File(path);
                if (!source.exists()) throw new Exception("الملف غير موجود");
                String base = source.getName();
                int dot = base.lastIndexOf('.');
                if (!source.isDirectory() && dot > 0) {
                    base = base.substring(0, dot);
                }
                File dest = uniqueDest(
                        source.getParentFile(), base + ".zip", false);
                try (ZipOutputStream zos = new ZipOutputStream(
                        new BufferedOutputStream(new FileOutputStream(dest)))) {
                    addToZip(source, source.getName(), zos);
                } catch (Exception e) {
                    deleteRecursive(dest);
                    throw e;
                }
                scan(dest.getAbsolutePath());
                JSONObject r = okJson();
                r.put("path", dest.getAbsolutePath());
                return r;
            });
        }

        @JavascriptInterface
        public void extractArchive(String id, String path, String destDir) {
            runOp(id, () -> {
                File source = new File(path);
                if (!source.exists()) throw new Exception("الملف غير موجود");
                String ext = extOf(source.getName());
                if (!"zip".equals(ext) && !"apk".equals(ext)
                        && !"jar".equals(ext)) {
                    throw new Exception(
                            "فك الضغط داخل التطبيق للـ ZIP حاليا، "
                                    + "وغيره يفتح بتطبيق خارجي");
                }
                File dir = new File(destDir);
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new Exception("تعذر إنشاء مجلد الفك");
                }
                String dirCanonical = dir.getCanonicalPath();
                int count = 0;
                try (ZipInputStream zis = new ZipInputStream(
                        new BufferedInputStream(new FileInputStream(source)))) {
                    ZipEntry entry;
                    while ((entry = zis.getNextEntry()) != null) {
                        File out = new File(dir, entry.getName());
                        String outCanonical = out.getCanonicalPath();
                        if (!outCanonical.equals(dirCanonical)
                                && !outCanonical.startsWith(
                                        dirCanonical + File.separator)) {
                            throw new Exception(
                                    "المضغوط فيه مسار غير آمن: "
                                            + entry.getName());
                        }
                        if (entry.isDirectory()) {
                            out.mkdirs();
                        } else {
                            File parent = out.getParentFile();
                            if (parent != null && !parent.exists()) {
                                parent.mkdirs();
                            }
                            try (OutputStream os = new BufferedOutputStream(
                                    new FileOutputStream(out))) {
                                copyStream(zis, os);
                            }
                            count++;
                        }
                        zis.closeEntry();
                    }
                }
                if (count == 0) {
                    throw new Exception("المضغوط فارغ أو صيغته مش ZIP");
                }
                scan(destDir);
                JSONObject r = okJson();
                r.put("path", destDir);
                r.put("count", count);
                return r;
            });
        }

        @JavascriptInterface
        public void fileInfo(String id, String path) {
            runOp(id, () -> {
                File file = new File(path);
                if (!file.exists()) throw new Exception("غير موجود");
                long[] totals = new long[3];
                accumulate(file, totals, new int[]{0});
                JSONObject r = okJson();
                r.put("size", totals[0]);
                r.put("files", totals[1]);
                r.put("folders", totals[2]);
                return r;
            });
        }

        private void accumulate(File file, long[] totals, int[] seen) {
            if (seen[0]++ > 300000) return;
            if (file.isDirectory()) {
                File[] children = file.listFiles();
                if (children != null) {
                    for (File child : children) {
                        if (child.isDirectory()) totals[2]++;
                        accumulate(child, totals, seen);
                    }
                }
            } else {
                totals[0] += file.length();
                totals[1]++;
            }
        }
    }
}
