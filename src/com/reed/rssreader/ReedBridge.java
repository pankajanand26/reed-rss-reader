package com.reed.rssreader;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * JavaScript bridge exposing native Android capabilities to the Reed UI:
 * atomic file persistence, CORS-free background HTTP, offline image cache,
 * share sheet, haptics, browser handoff, system theme sync, and SAF file pickers.
 */
public final class ReedBridge {

    private static final String STATE_FILE = "reed_state.json";
    private final MainActivity activity;
    private final ImageCache imageCache;
    private final ReedTts tts;
    private final ExecutorService executor = Executors.newFixedThreadPool(6);
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(3);
    private volatile boolean cacheImagesEnabled = true;
    private volatile boolean readerOpen = false;
    private volatile boolean volumeScrollEnabled = true;

    public ReedBridge(MainActivity activity, ImageCache imageCache, ReedTts tts) {
        this.activity = activity;
        this.imageCache = imageCache;
        this.tts = tts;
    }

    public boolean isCacheImagesEnabled() {
        return cacheImagesEnabled;
    }

    public boolean isReaderOpen() {
        return readerOpen;
    }

    public boolean isVolumeScrollEnabled() {
        return volumeScrollEnabled;
    }

    public void shutdown() {
        executor.shutdownNow();
        imageExecutor.shutdownNow();
        tts.shutdown();
    }

    @JavascriptInterface
    public String loadState() {
        File file = new File(activity.getFilesDir(), STATE_FILE);
        if (!file.exists()) return "";
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    @JavascriptInterface
    public boolean saveState(String json) {
        if (json == null) return false;
        File dir = activity.getFilesDir();
        File tmp = new File(dir, STATE_FILE + ".tmp");
        File target = new File(dir, STATE_FILE);
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        } catch (Exception e) {
            return false;
        }
        boolean ok = tmp.renameTo(target);
        if (ok) {
            ReedWidgetProvider.updateAllWidgets(activity);
        }
        return ok;
    }

    @JavascriptInterface
    public void fetchUrlAsync(final String reqId, final String url) {
        executor.execute(() -> {
            FeedFetcher.Result r = FeedFetcher.fetch(url);
            try {
                JSONObject obj = new JSONObject();
                obj.put("ok", r.ok);
                obj.put("status", r.status);
                obj.put("finalUrl", r.finalUrl != null ? r.finalUrl : url);
                obj.put("contentType", r.contentType != null ? r.contentType : "");
                obj.put("body", r.body != null ? r.body : "");
                obj.put("error", r.error != null ? r.error : "");
                final String payload = obj.toString();
                final String safeId = JSONObject.quote(reqId);
                activity.evalJs("window.__reedHttpDone && window.__reedHttpDone(" + safeId + "," + payload + ");");
            } catch (Exception ignored) {
                final String safeId = JSONObject.quote(reqId);
                activity.evalJs("window.__reedHttpDone && window.__reedHttpDone(" + safeId + ",{ok:false,error:'Serialization error'});");
            }
        });
    }

    @JavascriptInterface
    public void setImageCacheEnabled(boolean enabled) {
        this.cacheImagesEnabled = enabled;
    }

    @JavascriptInterface
    public void prefetchImagesAsync(final String urlsJson) {
        if (!cacheImagesEnabled || urlsJson == null || urlsJson.isEmpty()) return;
        imageExecutor.execute(() -> {
            try {
                JSONArray arr = new JSONArray(urlsJson);
                int limit = Math.min(arr.length(), 40);
                for (int i = 0; i < limit; i++) {
                    String u = arr.optString(i, "");
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        imageCache.prefetch(u);
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    @JavascriptInterface
    public String getImageCacheStats() {
        try {
            ImageCache.Stats s = imageCache.stats();
            JSONObject obj = new JSONObject();
            obj.put("count", s.count);
            obj.put("bytes", s.bytes);
            return obj.toString();
        } catch (Exception e) {
            return "{\"count\":0,\"bytes\":0}";
        }
    }

    @JavascriptInterface
    public void clearImageCache() {
        imageCache.clear();
    }

    @JavascriptInterface
    public void openExternal(String url) {
        if (url == null || url.trim().isEmpty()) return;
        final String u = url.trim();
        activity.runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
            } catch (Exception ignored) {}
        });
    }

    @JavascriptInterface
    public void shareText(String title, String text) {
        activity.runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("text/plain");
                if (title != null && !title.isEmpty()) {
                    intent.putExtra(Intent.EXTRA_SUBJECT, title);
                }
                intent.putExtra(Intent.EXTRA_TEXT, text != null ? text : "");
                activity.startActivity(Intent.createChooser(intent, title != null && !title.isEmpty() ? title : "Share"));
            } catch (Exception ignored) {}
        });
    }

    @JavascriptInterface
    public void copyToClipboard(String text) {
        activity.runOnUiThread(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Reed", text != null ? text : ""));
                }
            } catch (Exception ignored) {}
        });
    }

    @JavascriptInterface
    public void haptic(String kind) {
        activity.performHaptic(kind != null ? kind : "light");
    }

    @JavascriptInterface
    public void setSystemTheme(String bgHex, boolean lightIcons) {
        activity.applySystemBars(bgHex, lightIcons);
    }

    @JavascriptInterface
    public boolean isSystemDark() {
        int mode = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    @JavascriptInterface
    public boolean isOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager) activity.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    @JavascriptInterface
    public void pickOpmlImport() {
        activity.launchOpmlImport();
    }

    @JavascriptInterface
    public void exportOpmlFile(String filename, String xmlContent) {
        activity.launchFileExport(
                (filename != null && !filename.trim().isEmpty()) ? filename.trim() : "reed-feeds.opml",
                "text/xml",
                xmlContent != null ? xmlContent : "",
                "OPML exported successfully"
        );
    }

    @JavascriptInterface
    public void exportMarkdownFile(String filename, String mdContent) {
        activity.launchFileExport(
                (filename != null && !filename.trim().isEmpty()) ? filename.trim() : "reed-highlights.md",
                "text/markdown",
                mdContent != null ? mdContent : "",
                "Markdown exported successfully"
        );
    }

    @JavascriptInterface
    public String consumePendingSharedUrl() {
        return activity.consumePendingSharedUrl();
    }

    @JavascriptInterface
    public String consumePendingOpenArticleId() {
        return activity.consumePendingOpenArticleId();
    }

    @JavascriptInterface
    public void pickBackupImport() {
        activity.launchBackupImport();
    }

    @JavascriptInterface
    public void exportBackupFile(String filename, String jsonContent) {
        activity.launchFileExport(
                (filename != null && !filename.trim().isEmpty()) ? filename.trim() : "reed-backup.json",
                "application/json",
                jsonContent != null ? jsonContent : "{}",
                "Backup saved successfully"
        );
    }

    @JavascriptInterface
    public void setReaderOpen(boolean open) {
        this.readerOpen = open;
    }

    @JavascriptInterface
    public void setVolumeScrollEnabled(boolean enabled) {
        this.volumeScrollEnabled = enabled;
    }

    @JavascriptInterface
    public void ttsStart(String paragraphsJson, int startIndex, float rate) {
        tts.start(paragraphsJson, startIndex, rate);
    }

    @JavascriptInterface
    public void ttsPause() {
        tts.pause();
    }

    @JavascriptInterface
    public void ttsResume() {
        tts.resume();
    }

    @JavascriptInterface
    public void ttsSkip(int delta) {
        tts.skip(delta);
    }

    @JavascriptInterface
    public void ttsSetRate(float rate) {
        tts.setRate(rate);
    }

    @JavascriptInterface
    public void ttsStop() {
        tts.stop();
    }
}
