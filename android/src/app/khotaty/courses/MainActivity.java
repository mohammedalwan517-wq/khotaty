package app.khotaty.courses;

import android.annotation.SuppressLint;
import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Base64;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.UriPermission;
import android.content.pm.ActivityInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.View;
import android.content.res.Configuration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    private static final int REQ_PICK_FOLDER = 1001;
    private static final int REQ_EXPORT_JSON = 1002;
    private static final int REQ_FILE_CHOOSER = 1003;
    private static final int REQ_SAVE_IMAGE = 1004;
    private static final int REQ_NOTIF_PERM = 1005;
    private static final String ROOT_SECTION_NAME = "الحلقات الرئيسية";
    private static final Pattern VIDEO_EXT = Pattern.compile("\\.(mp4|mkv|webm|mov|m4v|avi|ogg|ogv|3gp|wmv)$", Pattern.CASE_INSENSITIVE);

    private LocalServer server;
    private WebView webView;
    private FrameLayout rootLayout;
    private View customVideoView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private boolean jsFullscreenActive;

    private String pendingTabId;
    private String pendingExportJson;
    private byte[] pendingImageBytes;
    private ValueCallback<Uri[]> fileChooserCallback;
    private String pendingOpenTabId;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        server = new LocalServer(this);
        String baseUrl;
        try {
            server.start();
            baseUrl = server.getBaseUrl();
        } catch (IOException e) {
            baseUrl = "file:///android_asset/";
        }

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(0xFF0E1214);
        webView = new WebView(this);
        webView.setBackgroundColor(0xFF0E1214);
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        setContentView(rootLayout);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (pendingOpenTabId != null && !pendingOpenTabId.isEmpty()) {
                    final String id = pendingOpenTabId;
                    pendingOpenTabId = null;
                    view.postDelayed(() -> view.evaluateJavascript(
                            "window.__onOpenCourseFromNotification && window.__onOpenCourseFromNotification(" + JSONObject.quote(id) + ");",
                            null
                    ), 400);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) return false;
                String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
                if ("127.0.0.1".equals(host) || "localhost".equals(host)
                        || host.endsWith("youtube.com") || host.endsWith("youtube-nocookie.com")
                        || host.endsWith("googlevideo.com") || host.endsWith("drive.google.com")
                        || host.endsWith("docs.google.com") || host.endsWith("googleusercontent.com")
                        || host.endsWith("accounts.google.com")) {
                    return false;
                }
                openExternal(uri.toString());
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customVideoView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customVideoView = view;
                customViewCallback = callback;
                view.setBackgroundColor(0xFF000000);
                webView.setVisibility(View.GONE);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                );
                rootLayout.addView(view, lp);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                applyImmersiveMode(true);
                rootLayout.post(() -> {
                    rootLayout.requestLayout();
                    if (customVideoView != null) customVideoView.requestLayout();
                });
            }

            @Override
            public void onHideCustomView() {
                if (customVideoView == null) return;
                rootLayout.removeView(customVideoView);
                customVideoView = null;
                webView.setVisibility(View.VISIBLE);
                if (customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                    customViewCallback = null;
                }
                if (!jsFullscreenActive) {
                    applyImmersiveMode(false);
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                }
                rootLayout.post(() -> {
                    rootLayout.requestLayout();
                    if (webView != null) webView.requestLayout();
                });
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileChooserCallback != null) fileChooserCallback.onReceiveValue(null);
                fileChooserCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException e) {
                    fileChooserCallback = null;
                    return false;
                }
            }
        });

        if (getIntent() != null) {
            pendingOpenTabId = getIntent().getStringExtra(ReminderReceiver.EXTRA_TAB_ID);
        }
        webView.loadUrl(baseUrl + "index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && webView != null) {
            final String tabId = intent.getStringExtra(ReminderReceiver.EXTRA_TAB_ID);
            if (tabId != null && !tabId.isEmpty()) {
                webView.evaluateJavascript(
                        "window.__onOpenCourseFromNotification && window.__onOpenCourseFromNotification(" + JSONObject.quote(tabId) + ");",
                        null
                );
            }
        }
    }

    private void applyImmersiveMode(boolean enable) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams wlp = getWindow().getAttributes();
                wlp.layoutInDisplayCutoutMode = enable
                        ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
                getWindow().setAttributes(wlp);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                getWindow().setDecorFitsSystemWindows(!enable);
                WindowInsetsController c = getWindow().getInsetsController();
                if (c != null) {
                    if (enable) {
                        c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    } else {
                        c.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    }
                }
            } else {
                View decor = getWindow().getDecorView();
                int flags = enable
                        ? (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN)
                        : View.SYSTEM_UI_FLAG_VISIBLE;
                decor.setSystemUiVisibility(flags);
            }
            if (enable) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (rootLayout != null) {
            rootLayout.post(() -> {
                rootLayout.requestLayout();
                if (customVideoView != null) customVideoView.requestLayout();
                if (webView != null) webView.requestLayout();
            });
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.evaluateJavascript("window.__flushPlaybackState && window.__flushPlaybackState();", null);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (customVideoView != null) {
            if (webView != null && webView.getWebChromeClient() != null) {
                webView.getWebChromeClient().onHideCustomView();
            } else {
                rootLayout.removeView(customVideoView);
                customVideoView = null;
                if (webView != null) webView.setVisibility(View.VISIBLE);
                if (customViewCallback != null) { customViewCallback.onCustomViewHidden(); customViewCallback = null; }
                applyImmersiveMode(false);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }
            return;
        }
        if (webView != null) {
            webView.evaluateJavascript("(window.__onAndroidBack && window.__onAndroidBack()) ? '1' : '0'", value -> {
                if (!"\"1\"".equals(value) && !"1".equals(value)) {
                    runOnUiThread(MainActivity.super::onBackPressed);
                }
            });
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQ_FILE_CHOOSER) {
            if (fileChooserCallback != null) {
                Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                fileChooserCallback.onReceiveValue(results);
                fileChooserCallback = null;
            }
            return;
        }

        if (requestCode == REQ_PICK_FOLDER) {
            final String tabId = pendingTabId;
            pendingTabId = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || tabId == null) return;
            final Uri treeUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                );
            } catch (SecurityException ignored) {
                sendNativeError("تعذّر حفظ الإذن الدائم للمجلد على هذا الجهاز.");
            }
            scanTreeAsync(tabId, treeUri, false);
            return;
        }

        if (requestCode == REQ_SAVE_IMAGE) {
            final byte[] img = pendingImageBytes;
            pendingImageBytes = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || img == null) return;
            try (OutputStream os = getContentResolver().openOutputStream(data.getData())) {
                if (os != null) {
                    os.write(img);
                    os.flush();
                }
            } catch (Exception e) {
                sendNativeError("تعذّر حفظ لقطة الشاشة.");
            }
            return;
        }

        if (requestCode == REQ_EXPORT_JSON) {
            final String payload = pendingExportJson;
            pendingExportJson = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || payload == null) return;
            try (OutputStream os = getContentResolver().openOutputStream(data.getData())) {
                if (os != null) {
                    os.write(payload.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } catch (Exception e) {
                sendNativeError("تعذّر حفظ ملف النسخة الاحتياطية.");
            }
        }
    }

    private void scanTreeAsync(final String tabId, final Uri treeUri, final boolean silent) {
        new Thread(() -> {
            JSONArray files = new JSONArray();
            try {
                String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                walkTree(getContentResolver(), treeUri, rootDocId, "", files);
            } catch (Exception e) {
                if (!silent) sendNativeError("تعذّر قراءة ملفات المجلد المحدد.");
                return;
            }
            final String filesJson = files.toString();
            final String optsJson = silent ? "{\"silent\":true}" : "{\"silent\":false}";
            final String js = "window.__onNativeFolderPicked && window.__onNativeFolderPicked("
                    + JSONObject.quote(tabId) + ","
                    + JSONObject.quote(treeUri.toString()) + ","
                    + JSONObject.quote(filesJson) + ","
                    + JSONObject.quote(optsJson) + ");";
            runOnUiThread(() -> {
                if (webView != null) webView.evaluateJavascript(js, null);
            });
        }, "khotaty-folder-scan").start();
    }

    private void walkTree(ContentResolver cr, Uri treeUri, String parentDocId, String relFolder, JSONArray out) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor c = cr.query(childrenUri, projection, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String docId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0L : c.getLong(3);
                if (name == null) continue;

                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    String sub = relFolder.isEmpty() ? name : (relFolder + " / " + name);
                    walkTree(cr, treeUri, docId, sub, out);
                } else {
                    boolean isVid = (mime != null && mime.startsWith("video/")) || VIDEO_EXT.matcher(name).find();
                    if (!isVid) continue;
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    JSONObject obj = new JSONObject();
                    obj.put("name", name);
                    obj.put("size", size);
                    obj.put("uri", docUri.toString());
                    obj.put("folder", relFolder.isEmpty() ? ROOT_SECTION_NAME : relFolder);
                    obj.put("streamUrl", server.makeStreamUrl(docUri, name));
                    out.put(obj);
                }
            }
        } catch (Exception ignored) {}
    }

    private boolean hasPersistedReadPermission(String treeUriStr) {
        try {
            Uri target = Uri.parse(treeUriStr);
            List<UriPermission> perms = getContentResolver().getPersistedUriPermissions();
            for (UriPermission p : perms) {
                if (p.isReadPermission() && target.equals(p.getUri())) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void sendNativeError(final String msg) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript("window.__onNativeError && window.__onNativeError(" + JSONObject.quote(msg) + ");", null);
            }
        });
    }

    private void openExternal(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(i);
        } catch (Exception ignored) {}
    }

    private final class Bridge {
        @JavascriptInterface
        public boolean isNative() {
            return true;
        }

        @JavascriptInterface
        public void setFullscreen(final boolean enabled) {
            runOnUiThread(() -> {
                jsFullscreenActive = enabled;
                applyImmersiveMode(enabled);
                setRequestedOrientation(enabled
                        ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                if (rootLayout != null) {
                    rootLayout.post(() -> {
                        rootLayout.requestLayout();
                        if (webView != null) webView.requestLayout();
                        if (customVideoView != null) customVideoView.requestLayout();
                    });
                }
            });
        }

        @JavascriptInterface
        public int getVersionCode() {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
                }
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
            } catch (Exception e) {
                return 1;
            }
        }

        @JavascriptInterface
        public String getVersionName() {
            try {
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception e) {
                return "1.0.0";
            }
        }

        @JavascriptInterface
        public void pickFolder(final String tabId) {
            runOnUiThread(() -> {
                pendingTabId = tabId;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                try {
                    startActivityForResult(intent, REQ_PICK_FOLDER);
                } catch (Exception e) {
                    pendingTabId = null;
                    sendNativeError("تعذّر فتح منتقي المجلدات.");
                }
            });
        }

        @JavascriptInterface
        public void scanPersistedFolder(final String tabId, final String treeUriStr) {
            scanPersistedFolder(tabId, treeUriStr, false);
        }

        @JavascriptInterface
        public void scanPersistedFolder(final String tabId, final String treeUriStr, final boolean silent) {
            if (treeUriStr == null || treeUriStr.isEmpty()) return;
            if (!hasPersistedReadPermission(treeUriStr)) {
                if (!silent) pickFolder(tabId);
                return;
            }
            scanTreeAsync(tabId, Uri.parse(treeUriStr), silent);
        }

        @JavascriptInterface
        public void releaseFolderPermission(final String treeUriStr) {
            try {
                getContentResolver().releasePersistableUriPermission(
                        Uri.parse(treeUriStr),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                );
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void saveState(final String json) {
            if (json == null) return;
            File target = new File(getFilesDir(), "khotaty-state.json");
            File tmp = new File(getFilesDir(), "khotaty-state.json.tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                fos.getFD().sync();
            } catch (IOException ignored) {
                tmp.delete();
                return;
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete();
                tmp.renameTo(target);
            }
        }

        @JavascriptInterface
        public String loadState() {
            File target = new File(getFilesDir(), "khotaty-state.json");
            if (!target.exists()) return "";
            try (FileInputStream fis = new FileInputStream(target);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                return "";
            }
        }

        @JavascriptInterface
        public void exportJson(final String filename, final String content) {
            runOnUiThread(() -> {
                pendingExportJson = content;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_TITLE, filename != null ? filename : "khotaty-backup.json");
                try {
                    startActivityForResult(intent, REQ_EXPORT_JSON);
                } catch (Exception e) {
                    pendingExportJson = null;
                    sendNativeError("تعذّر فتح نافذة حفظ الملف.");
                }
            });
        }

        @JavascriptInterface
        public void saveImageDataUrl(final String filename, final String dataUrl) {
            if (dataUrl == null || !dataUrl.contains(",")) return;
            runOnUiThread(() -> {
                try {
                    String b64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
                    pendingImageBytes = Base64.decode(b64, Base64.DEFAULT);
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("image/png");
                    intent.putExtra(Intent.EXTRA_TITLE, filename != null ? filename : "khotaty-shot.png");
                    startActivityForResult(intent, REQ_SAVE_IMAGE);
                } catch (Exception e) {
                    pendingImageBytes = null;
                    sendNativeError("تعذّر فتح نافذة حفظ الصورة.");
                }
            });
        }

        @JavascriptInterface
        public void scheduleAllAlarms(final String alarmsJson) {
            runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
                    }
                    AlarmScheduler.saveAndSchedule(MainActivity.this, alarmsJson);
                } catch (Exception e) {
                    sendNativeError("تعذّر جدولة الإشعارات اليومية.");
                }
            });
        }

        @JavascriptInterface
        public void scheduleDailyReminder(final int hour, final int minute, final boolean enabled) {
            runOnUiThread(() -> {
                try {
                    AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                    if (am == null) return;
                    Intent i = new Intent(MainActivity.this, ReminderReceiver.class);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
                    PendingIntent pi = PendingIntent.getBroadcast(MainActivity.this, 7700, i, flags);
                    if (!enabled) {
                        am.cancel(pi);
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
                    }
                    Calendar cal = Calendar.getInstance();
                    cal.set(Calendar.HOUR_OF_DAY, Math.max(0, Math.min(23, hour)));
                    cal.set(Calendar.MINUTE, Math.max(0, Math.min(59, minute)));
                    cal.set(Calendar.SECOND, 0);
                    cal.set(Calendar.MILLISECOND, 0);
                    if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
                        cal.add(Calendar.DAY_OF_YEAR, 1);
                    }
                    am.setInexactRepeating(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
                } catch (Exception e) {
                    sendNativeError("تعذّر ضبط التذكير اليومي.");
                }
            });
        }

        @JavascriptInterface
        public void openExternalUrl(final String url) {
            if (url == null || url.isEmpty()) return;
            runOnUiThread(() -> openExternal(url));
        }
    }
}
