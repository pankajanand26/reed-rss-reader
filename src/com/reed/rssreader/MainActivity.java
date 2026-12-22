package com.reed.rssreader;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Single-activity host for Reed RSS Reader.
 * Configures hardware-accelerated WebView, edge-to-edge safe insets,
 * transparent offline image cache interception, system bar theming,
 * share-to-subscribe intents, and SAF OPML / Markdown file pickers.
 */
public class MainActivity extends Activity {

    private static final int REQ_OPML_IMPORT = 4101;
    private static final int REQ_FILE_EXPORT = 4102;
    private static final int REQ_BACKUP_IMPORT = 4103;
    private static final String IMG_PROXY_HOST = "reed-img.local";
    private static final Pattern URL_PATTERN =
            Pattern.compile("https?://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE);

    private WebView webView;
    private ImageCache imageCache;
    private ReedTts tts;
    private ReedBridge bridge;
    private String pendingSharedUrl = "";
    private String pendingOpenArticleId = "";
    private String pendingExportContent = "";
    private String pendingExportSuccessMsg = "File saved";
    private boolean pageReady = false;
    private int lastSafeTopDp = 0;
    private int lastSafeBottomDp = 0;
    private int lastImeBottomDp = 0;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        extractSharedUrl(getIntent());

        imageCache = new ImageCache(this);
        tts = new ReedTts(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#FAFAF8"));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.TRANSPARENT);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setLoadsImagesAutomatically(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setAllowFileAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        settings.setMediaPlaybackRequiresUserGesture(true);

        bridge = new ReedBridge(this, imageCache, tts);
        webView.addJavascriptInterface(bridge, "ReedNative");

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && IMG_PROXY_HOST.equalsIgnoreCase(uri.getHost())) {
                    String target = uri.getQueryParameter("u");
                    if (target != null && (target.startsWith("http://") || target.startsWith("https://"))) {
                        ImageCache.CachedImage img = imageCache.getOrFetch(target, bridge.isCacheImagesEnabled());
                        if (img != null) {
                            Map<String, String> headers = new HashMap<>();
                            headers.put("Cache-Control", "public, max-age=31536000");
                            headers.put("Access-Control-Allow-Origin", "*");
                            headers.put("X-Reed-Cache", img.fromCache ? "HIT" : "MISS");
                            return new WebResourceResponse(
                                    img.mimeType,
                                    null,
                                    200,
                                    "OK",
                                    headers,
                                    img.stream
                            );
                        }
                    }
                    return new WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            404,
                            "Not Found",
                            null,
                            new ByteArrayInputStream(new byte[0])
                    );
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) return false;
                String scheme = uri.getScheme();
                if ("file".equalsIgnoreCase(scheme)) return false;
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                        || "mailto".equalsIgnoreCase(scheme)) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                        startActivity(intent);
                    } catch (Exception ignored) {}
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                pushInsetsToJs();
                if (!pendingSharedUrl.isEmpty()) {
                    String u = pendingSharedUrl;
                    pendingSharedUrl = "";
                    evalJs("window.__reedIncomingUrl && window.__reedIncomingUrl(" + JSONObject.quote(u) + ");");
                }
                if (!pendingOpenArticleId.isEmpty()) {
                    String artId = pendingOpenArticleId;
                    pendingOpenArticleId = "";
                    evalJs("window.__reedOpenArticle && window.__reedOpenArticle(" + JSONObject.quote(artId) + ");");
                }
            }
        });

        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));
        setContentView(root);

        setupEdgeToEdgeInsets(root);

        boolean sysDark = bridge.isSystemDark();
        applySystemBars(sysDark ? "#111110" : "#FAFAF8", !sysDark);

        webView.loadUrl("file:///android_asset/www/index.html");
    }

    private void setupEdgeToEdgeInsets(View root) {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
        } else {
            root.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            );
        }

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            float density = getResources().getDisplayMetrics().density;
            int topPx;
            int bottomPx;
            int imePx = 0;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets sys = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                );
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                topPx = sys.top;
                bottomPx = sys.bottom;
                imePx = Math.max(0, ime.bottom - sys.bottom);
            } else {
                topPx = insets.getSystemWindowInsetTop();
                bottomPx = insets.getSystemWindowInsetBottom();
            }

            lastSafeTopDp = Math.round(topPx / density);
            lastSafeBottomDp = Math.round(bottomPx / density);
            lastImeBottomDp = Math.round(imePx / density);
            pushInsetsToJs();
            return insets;
        });
    }

    private void pushInsetsToJs() {
        if (!pageReady) return;
        evalJs(
                "document.documentElement.style.setProperty('--safe-top','" + lastSafeTopDp + "px');"
                        + "document.documentElement.style.setProperty('--safe-bottom','" + lastSafeBottomDp + "px');"
                        + "document.documentElement.style.setProperty('--ime-bottom','" + lastImeBottomDp + "px');"
        );
    }

    public void applySystemBars(final String bgHex, final boolean lightIcons) {
        runOnUiThread(() -> {
            try {
                int color = Color.parseColor(bgHex);
                Window window = getWindow();
                window.getDecorView().setBackgroundColor(color);
                if (webView != null) {
                    webView.setBackgroundColor(color);
                }
                if (Build.VERSION.SDK_INT < 35) {
                    window.setStatusBarColor(color);
                    window.setNavigationBarColor(color);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowInsetsController ctrl = window.getInsetsController();
                    if (ctrl != null) {
                        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        ctrl.setSystemBarsAppearance(lightIcons ? mask : 0, mask);
                    }
                } else {
                    View decor = window.getDecorView();
                    int flags = decor.getSystemUiVisibility();
                    if (lightIcons) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                    } else {
                        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                    }
                    decor.setSystemUiVisibility(flags);
                }
            } catch (Exception ignored) {}
        });
    }

    public void performHaptic(final String kind) {
        runOnUiThread(() -> {
            if (webView == null) return;
            int constant = HapticFeedbackConstants.CLOCK_TICK;
            if ("medium".equals(kind)) {
                constant = HapticFeedbackConstants.VIRTUAL_KEY;
            } else if ("confirm".equals(kind) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                constant = HapticFeedbackConstants.CONFIRM;
            }
            webView.performHapticFeedback(constant, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        });
    }

    public void evalJs(final String script) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript(script, null);
            }
        });
    }

    public void launchOpmlImport() {
        runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "text/xml", "application/xml", "text/x-opml", "application/octet-stream", "*/*"
                });
                startActivityForResult(intent, REQ_OPML_IMPORT);
            } catch (Exception e) {
                evalJs("window.__reedToast && window.__reedToast('Unable to open file picker');");
            }
        });
    }

    public void launchFileExport(final String filename, final String mimeType, final String content, final String successMsg) {
        pendingExportContent = content;
        pendingExportSuccessMsg = successMsg != null ? successMsg : "File saved";
        runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType(mimeType != null ? mimeType : "text/plain");
                intent.putExtra(Intent.EXTRA_TITLE, filename);
                startActivityForResult(intent, REQ_FILE_EXPORT);
            } catch (Exception e) {
                evalJs("window.__reedToast && window.__reedToast('Unable to open save dialog');");
            }
        });
    }

    public void launchBackupImport() {
        runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "application/json", "text/plain", "application/octet-stream", "*/*"
                });
                startActivityForResult(intent, REQ_BACKUP_IMPORT);
            } catch (Exception e) {
                evalJs("window.__reedToast && window.__reedToast('Unable to open file picker');");
            }
        });
    }

    public String consumePendingSharedUrl() {
        String u = pendingSharedUrl;
        pendingSharedUrl = "";
        return u;
    }

    public String consumePendingOpenArticleId() {
        String id = pendingOpenArticleId;
        pendingOpenArticleId = "";
        return id;
    }

    private void extractSharedUrl(Intent intent) {
        if (intent == null) return;
        String artId = intent.getStringExtra(ReedWidgetProvider.EXTRA_ARTICLE_ID);
        if (artId != null && !artId.isEmpty()) {
            pendingOpenArticleId = artId;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null) {
                Matcher m = URL_PATTERN.matcher(text);
                if (m.find()) {
                    pendingSharedUrl = m.group(0);
                }
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        extractSharedUrl(intent);
        if (pageReady && !pendingSharedUrl.isEmpty()) {
            String u = pendingSharedUrl;
            pendingSharedUrl = "";
            evalJs("window.__reedIncomingUrl && window.__reedIncomingUrl(" + JSONObject.quote(u) + ");");
        }
        if (pageReady && !pendingOpenArticleId.isEmpty()) {
            String artId = pendingOpenArticleId;
            pendingOpenArticleId = "";
            evalJs("window.__reedOpenArticle && window.__reedOpenArticle(" + JSONObject.quote(artId) + ");");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (requestCode == REQ_OPML_IMPORT) {
            try (InputStream is = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (is == null) return;
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                String xml = new String(out.toByteArray(), StandardCharsets.UTF_8);
                evalJs("window.__reedOpmlImported && window.__reedOpmlImported(" + JSONObject.quote(xml) + ");");
            } catch (Exception e) {
                evalJs("window.__reedToast && window.__reedToast('Could not read OPML file');");
            }
        } else if (requestCode == REQ_BACKUP_IMPORT) {
            try (InputStream is = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (is == null) return;
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
                evalJs("window.__reedBackupImported && window.__reedBackupImported(" + JSONObject.quote(json) + ");");
            } catch (Exception e) {
                evalJs("window.__reedToast && window.__reedToast('Could not read backup file');");
            }
        } else if (requestCode == REQ_FILE_EXPORT) {
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) return;
                os.write(pendingExportContent.getBytes(StandardCharsets.UTF_8));
                os.flush();
                pendingExportContent = "";
                evalJs("window.__reedToast && window.__reedToast(" + JSONObject.quote(pendingExportSuccessMsg) + ");");
            } catch (Exception e) {
                evalJs("window.__reedToast && window.__reedToast('Could not save file');");
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean dark = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        evalJs("window.__reedSystemThemeChanged && window.__reedSystemThemeChanged(" + dark + ");");
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (bridge != null
                && pageReady
                && bridge.isReaderOpen()
                && bridge.isVolumeScrollEnabled()
                && (tts == null || !tts.isSpeaking())
                && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                int dir = (code == KeyEvent.KEYCODE_VOLUME_DOWN) ? 1 : -1;
                evalJs("window.__reedVolumeScroll && window.__reedVolumeScroll(" + dir + ");");
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (webView != null && pageReady) {
            webView.evaluateJavascript("window.__reedBack ? window.__reedBack() : false", value -> {
                if (!"true".equals(value)) {
                    runOnUiThread(MainActivity.super::onBackPressed);
                }
            });
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (bridge != null) {
            bridge.shutdown();
        }
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }
}
