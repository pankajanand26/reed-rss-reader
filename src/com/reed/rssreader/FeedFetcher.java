package com.reed.rssreader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Lightweight, CORS-free HTTP/HTTPS fetcher built on HttpURLConnection.
 * Handles cross-protocol redirects, gzip compression, smart charset detection,
 * and byte-size limits for safe mobile RSS and article extraction.
 */
public final class FeedFetcher {

    private static final int MAX_REDIRECTS = 6;
    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 18000;
    private static final int MAX_BYTES = 4 * 1024 * 1024; // 4 MB cap
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) ReedRSS/1.0";

    private static final Pattern HEADER_CHARSET =
            Pattern.compile("charset=[\"']?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_ENCODING =
            Pattern.compile("encoding=[\"']([A-Za-z0-9_\\-]+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_META_CHARSET =
            Pattern.compile("<meta[^>]+charset=[\"']?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE);

    public static final class Result {
        public final boolean ok;
        public final int status;
        public final String finalUrl;
        public final String contentType;
        public final String body;
        public final String error;

        private Result(boolean ok, int status, String finalUrl, String contentType, String body, String error) {
            this.ok = ok;
            this.status = status;
            this.finalUrl = finalUrl;
            this.contentType = contentType;
            this.body = body;
            this.error = error;
        }

        public static Result success(int status, String finalUrl, String contentType, String body) {
            return new Result(true, status, finalUrl, contentType, body, null);
        }

        public static Result failure(int status, String finalUrl, String error) {
            return new Result(false, status, finalUrl, "", "", error);
        }
    }

    private FeedFetcher() {}

    public static Result fetch(String initialUrl) {
        if (initialUrl == null || initialUrl.trim().isEmpty()) {
            return Result.failure(0, "", "Empty URL");
        }
        String currentUrl = initialUrl.trim();
        if (!currentUrl.startsWith("http://") && !currentUrl.startsWith("https://")) {
            currentUrl = "https://" + currentUrl;
        }

        HttpURLConnection conn = null;
        try {
            for (int i = 0; i <= MAX_REDIRECTS; i++) {
                URL url = new URL(currentUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept",
                        "application/rss+xml, application/atom+xml, application/feed+json, application/xml, text/xml, text/html, */*;q=0.8");
                conn.setRequestProperty("Accept-Encoding", "gzip");
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");

                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) {
                        return Result.failure(code, currentUrl, "Redirect missing Location header");
                    }
                    currentUrl = new URL(url, loc).toString();
                    continue;
                }

                String contentType = conn.getContentType();
                if (contentType == null) contentType = "";
                String encoding = conn.getContentEncoding();

                if (code >= 400) {
                    return Result.failure(code, currentUrl, "HTTP " + code + " " + safeMessage(conn));
                }

                InputStream rawStream = conn.getInputStream();
                InputStream stream = rawStream;
                if (encoding != null && encoding.toLowerCase(Locale.US).contains("gzip")) {
                    stream = new GZIPInputStream(rawStream);
                }

                byte[] bytes = readLimited(stream);
                stream.close();

                Charset charset = detectCharset(contentType, bytes);
                String body = new String(bytes, charset);
                // Strip UTF-8 BOM if present
                if (!body.isEmpty() && body.charAt(0) == '\uFEFF') {
                    body = body.substring(1);
                }
                return Result.success(code, currentUrl, contentType, body);
            }
            return Result.failure(0, currentUrl, "Too many redirects");
        } catch (Exception e) {
            String msg = e.getMessage();
            if (msg == null || msg.trim().isEmpty()) {
                msg = e.getClass().getSimpleName();
            }
            return Result.failure(0, currentUrl, msg);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String safeMessage(HttpURLConnection conn) {
        try {
            String m = conn.getResponseMessage();
            return m == null ? "" : m;
        } catch (IOException e) {
            return "";
        }
    }

    private static byte[] readLimited(InputStream is) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            int allowed = Math.min(n, MAX_BYTES - total);
            if (allowed > 0) {
                out.write(buf, 0, allowed);
                total += allowed;
            }
            if (total >= MAX_BYTES) break;
        }
        return out.toByteArray();
    }

    private static Charset detectCharset(String contentType, byte[] bytes) {
        Charset cs = tryCharsetFromRegex(HEADER_CHARSET, contentType);
        if (cs != null) return cs;

        int sniffLen = Math.min(bytes.length, 1024);
        String head = new String(bytes, 0, sniffLen, StandardCharsets.ISO_8859_1);
        cs = tryCharsetFromRegex(XML_ENCODING, head);
        if (cs != null) return cs;
        cs = tryCharsetFromRegex(HTML_META_CHARSET, head);
        if (cs != null) return cs;

        return StandardCharsets.UTF_8;
    }

    private static Charset tryCharsetFromRegex(Pattern pattern, String input) {
        if (input == null || input.isEmpty()) return null;
        Matcher m = pattern.matcher(input);
        if (m.find()) {
            String name = m.group(1);
            try {
                if (name != null && Charset.isSupported(name)) {
                    return Charset.forName(name);
                }
            } catch (Exception ignored) {}
        }
        return null;
    }
}
