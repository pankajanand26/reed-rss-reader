package com.reed.rssreader;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/**
 * Disk-backed offline image cache stored in internal app storage.
 * Keys images by SHA-256 hash of URL with sidecar MIME metadata and
 * enforces both per-file (5 MB) and total cache (60 MB) LRU-style caps.
 */
public final class ImageCache {

    private static final long MAX_FILE_BYTES = 5L * 1024L * 1024L;   // 5 MB per image
    private static final long MAX_CACHE_BYTES = 60L * 1024L * 1024L; // 60 MB total cache
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int MAX_REDIRECTS = 5;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) ReedRSS/1.1";

    private final File cacheDir;
    private final Object pruneLock = new Object();

    public static final class CachedImage {
        public final String mimeType;
        public final InputStream stream;
        public final boolean fromCache;

        public CachedImage(String mimeType, InputStream stream, boolean fromCache) {
            this.mimeType = mimeType;
            this.stream = stream;
            this.fromCache = fromCache;
        }
    }

    public static final class Stats {
        public final int count;
        public final long bytes;

        public Stats(int count, long bytes) {
            this.count = count;
            this.bytes = bytes;
        }
    }

    public ImageCache(Context context) {
        this.cacheDir = new File(context.getFilesDir(), "img_cache");
        if (!this.cacheDir.exists()) {
            this.cacheDir.mkdirs();
        }
    }

    public CachedImage getOrFetch(String url, boolean saveToDisk) {
        if (url == null || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return null;
        }
        String key = sha256(url);
        File dataFile = new File(cacheDir, key + ".bin");
        File metaFile = new File(cacheDir, key + ".mime");

        // 1. Check disk cache first
        if (dataFile.exists() && dataFile.length() > 0) {
            try {
                // Touch mtime for simple LRU ordering
                dataFile.setLastModified(System.currentTimeMillis());
                String mime = readMime(metaFile, url);
                return new CachedImage(mime, new FileInputStream(dataFile), true);
            } catch (Exception ignored) {}
        }

        // 2. Fetch over network
        byte[] bytes;
        String mime;
        Fetched fetched = download(url);
        if (fetched == null || fetched.bytes.length == 0) {
            return null;
        }
        bytes = fetched.bytes;
        mime = fetched.mimeType;

        if (saveToDisk && bytes.length <= MAX_FILE_BYTES) {
            saveAtomic(dataFile, metaFile, bytes, mime);
            pruneIfNeeded();
        }

        return new CachedImage(mime, new ByteArrayInputStream(bytes), false);
    }

    public boolean prefetch(String url) {
        if (url == null || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return false;
        }
        String key = sha256(url);
        File dataFile = new File(cacheDir, key + ".bin");
        if (dataFile.exists() && dataFile.length() > 0) {
            return true;
        }
        File metaFile = new File(cacheDir, key + ".mime");
        Fetched fetched = download(url);
        if (fetched == null || fetched.bytes.length == 0 || fetched.bytes.length > MAX_FILE_BYTES) {
            return false;
        }
        saveAtomic(dataFile, metaFile, fetched.bytes, fetched.mimeType);
        pruneIfNeeded();
        return true;
    }

    public Stats stats() {
        File[] files = cacheDir.listFiles();
        if (files == null) return new Stats(0, 0);
        int count = 0;
        long total = 0;
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".bin")) {
                count++;
                total += f.length();
            }
        }
        return new Stats(count, total);
    }

    public void clear() {
        synchronized (pruneLock) {
            File[] files = cacheDir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f.isFile()) {
                    f.delete();
                }
            }
        }
    }

    private void pruneIfNeeded() {
        synchronized (pruneLock) {
            File[] files = cacheDir.listFiles((dir, name) -> name.endsWith(".bin"));
            if (files == null || files.length == 0) return;
            long total = 0;
            for (File f : files) {
                total += f.length();
            }
            if (total <= MAX_CACHE_BYTES) return;

            Arrays.sort(files, Comparator.comparingLong(File::lastModified));
            long target = (long) (MAX_CACHE_BYTES * 0.78);
            for (File f : files) {
                if (total <= target) break;
                long len = f.length();
                String base = f.getName().replace(".bin", "");
                if (f.delete()) {
                    total -= len;
                    new File(cacheDir, base + ".mime").delete();
                }
            }
        }
    }

    private void saveAtomic(File dataFile, File metaFile, byte[] bytes, String mime) {
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File tmp = new File(cacheDir, dataFile.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.flush();
        } catch (Exception e) {
            tmp.delete();
            return;
        }
        tmp.renameTo(dataFile);
        try (FileOutputStream fos = new FileOutputStream(metaFile)) {
            fos.write(mime.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    private String readMime(File metaFile, String fallbackUrl) {
        if (metaFile.exists() && metaFile.length() > 0 && metaFile.length() < 128) {
            try (FileInputStream fis = new FileInputStream(metaFile);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[128];
                int n = fis.read(buf);
                if (n > 0) {
                    String m = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                    if (!m.isEmpty()) return m;
                }
            } catch (Exception ignored) {}
        }
        return guessMime(fallbackUrl);
    }

    private static final class Fetched {
        final byte[] bytes;
        final String mimeType;

        Fetched(byte[] bytes, String mimeType) {
            this.bytes = bytes;
            this.mimeType = mimeType;
        }
    }

    private Fetched download(String initialUrl) {
        String current = initialUrl;
        HttpURLConnection conn = null;
        try {
            for (int i = 0; i <= MAX_REDIRECTS; i++) {
                URL u = new URL(current);
                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/jpeg,image/*;q=0.8,*/*;q=0.5");

                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) return null;
                    current = new URL(u, loc).toString();
                    continue;
                }

                if (code >= 400) return null;

                String ct = conn.getContentType();
                String mime = normalizeMime(ct, current);
                if (!mime.startsWith("image/")) {
                    // Skip HTML error pages pretending to be images
                    return null;
                }

                try (InputStream is = conn.getInputStream();
                     ByteArrayOutputStream out = new ByteArrayOutputStream(16384)) {
                    byte[] buf = new byte[8192];
                    int total = 0;
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        total += n;
                        if (total > MAX_FILE_BYTES) return null;
                        out.write(buf, 0, n);
                    }
                    return new Fetched(out.toByteArray(), mime);
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String normalizeMime(String contentType, String url) {
        if (contentType != null && !contentType.trim().isEmpty()) {
            String base = contentType.split(";")[0].trim().toLowerCase(Locale.US);
            if (base.startsWith("image/")) return base;
        }
        return guessMime(url);
    }

    private static String guessMime(String url) {
        String low = (url == null ? "" : url).toLowerCase(Locale.US);
        int q = low.indexOf('?');
        if (q >= 0) low = low.substring(0, q);
        if (low.endsWith(".png")) return "image/png";
        if (low.endsWith(".webp")) return "image/webp";
        if (low.endsWith(".gif")) return "image/gif";
        if (low.endsWith(".svg")) return "image/svg+xml";
        if (low.endsWith(".avif")) return "image/avif";
        return "image/jpeg";
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
