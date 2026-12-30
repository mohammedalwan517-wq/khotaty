package app.khotaty.courses;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Localhost-only HTTP server (127.0.0.1) serving:
 * 1. Bundled app assets (index.html, manifest, icons) from a stable origin.
 * 2. Token-protected Range-capable streaming for permanent SAF content:// video URIs.
 * Zero extra storage is used — bytes stream directly from the user's original file.
 */
final class LocalServer {
    private static final int[] PORTS = {47391, 47392, 47393, 47394, 47395};
    private final Context context;
    private final String token;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private ServerSocket serverSocket;
    private volatile boolean running;
    private int port;

    LocalServer(Context context) {
        this.context = context.getApplicationContext();
        this.token = UUID.randomUUID().toString().replace("-", "");
    }

    int start() throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        IOException lastErr = null;
        for (int candidate : PORTS) {
            try {
                serverSocket = new ServerSocket(candidate, 32, loopback);
                port = candidate;
                break;
            } catch (IOException e) {
                lastErr = e;
            }
        }
        if (serverSocket == null) {
            try {
                serverSocket = new ServerSocket(0, 32, loopback);
                port = serverSocket.getLocalPort();
            } catch (IOException e) {
                throw lastErr != null ? lastErr : e;
            }
        }
        running = true;
        Thread acceptThread = new Thread(this::acceptLoop, "khotaty-local-server");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return port;
    }

    void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {}
        pool.shutdownNow();
    }

    String getBaseUrl() {
        return "http://127.0.0.1:" + port + "/";
    }

    String makeStreamUrl(Uri uri, String fileName) {
        try {
            String encUri = URLEncoder.encode(uri.toString(), "UTF-8");
            String encName = URLEncoder.encode(fileName != null ? fileName : "video.mp4", "UTF-8");
            return getBaseUrl() + "v/" + token + "?uri=" + encUri + "&name=" + encName;
        } catch (Exception e) {
            return "";
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket socket = serverSocket.accept();
                socket.setSoTimeout(30000);
                pool.execute(() -> handleClient(socket));
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket;
             InputStream in = new BufferedInputStream(s.getInputStream());
             OutputStream out = new BufferedOutputStream(s.getOutputStream())) {

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.ROOT);
            String fullTarget = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int idx = line.indexOf(':');
                if (idx > 0) {
                    headers.put(line.substring(0, idx).trim().toLowerCase(Locale.ROOT), line.substring(idx + 1).trim());
                }
            }

            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                sendSimple(out, "405 Method Not Allowed", "text/plain", "Method Not Allowed");
                return;
            }

            String path = fullTarget;
            String query = "";
            int qIdx = fullTarget.indexOf('?');
            if (qIdx >= 0) {
                path = fullTarget.substring(0, qIdx);
                query = fullTarget.substring(qIdx + 1);
            }

            if (path.startsWith("/v/")) {
                String reqToken = path.substring(3);
                if (!token.equals(reqToken)) {
                    sendSimple(out, "403 Forbidden", "text/plain", "Forbidden");
                    return;
                }
                Map<String, String> qs = parseQuery(query);
                String uriStr = qs.get("uri");
                String fileName = qs.get("name");
                if (uriStr == null || uriStr.isEmpty()) {
                    sendSimple(out, "400 Bad Request", "text/plain", "Missing uri");
                    return;
                }
                serveContentUri(out, method, Uri.parse(uriStr), fileName, headers.get("range"));
                return;
            }

            serveAsset(out, method, path);
        } catch (IOException ignored) {
            // Client closed/aborted connection (normal during video seeking).
        }
    }

    private void serveAsset(OutputStream out, String method, String path) throws IOException {
        String clean = path.equals("/") ? "index.html" : path.replaceFirst("^/+", "");
        if (clean.contains("..")) {
            sendSimple(out, "403 Forbidden", "text/plain", "Forbidden");
            return;
        }
        AssetManager am = context.getAssets();
        byte[] bytes;
        try (InputStream is = am.open(clean); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            bytes = bos.toByteArray();
        } catch (IOException e) {
            sendSimple(out, "404 Not Found", "text/plain", "Not Found");
            return;
        }

        String mime = guessMime(clean);
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + mime + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!"HEAD".equals(method)) out.write(bytes);
        out.flush();
    }

    private void serveContentUri(OutputStream out, String method, Uri uri, String fileName, String rangeHeader) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String mime = resolver.getType(uri);
        if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
            mime = guessMime(fileName != null ? fileName : uri.toString());
        }

        long totalLength = -1;
        AssetFileDescriptor afd = null;
        ParcelFileDescriptor pfd = null;
        FileInputStream fis = null;
        try {
            try {
                afd = resolver.openAssetFileDescriptor(uri, "r");
                if (afd != null) {
                    totalLength = afd.getLength();
                    if (totalLength < 0) {
                        totalLength = afd.getParcelFileDescriptor().getStatSize();
                    }
                    fis = afd.createInputStream();
                }
            } catch (Exception ignored) {
                pfd = resolver.openFileDescriptor(uri, "r");
                if (pfd != null) {
                    totalLength = pfd.getStatSize();
                    fis = new FileInputStream(pfd.getFileDescriptor());
                }
            }

            if (fis == null) {
                sendSimple(out, "404 Not Found", "text/plain", "File unavailable");
                return;
            }

            long start = 0;
            long end = totalLength > 0 ? totalLength - 1 : -1;
            boolean partial = false;

            if (rangeHeader != null && rangeHeader.startsWith("bytes=") && totalLength > 0) {
                String spec = rangeHeader.substring(6).trim();
                int comma = spec.indexOf(',');
                if (comma >= 0) spec = spec.substring(0, comma).trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String sPart = spec.substring(0, dash).trim();
                    String ePart = spec.substring(dash + 1).trim();
                    try {
                        if (!sPart.isEmpty()) {
                            start = Long.parseLong(sPart);
                            end = ePart.isEmpty() ? totalLength - 1 : Long.parseLong(ePart);
                        } else if (!ePart.isEmpty()) {
                            long suffix = Long.parseLong(ePart);
                            start = Math.max(0, totalLength - suffix);
                            end = totalLength - 1;
                        }
                        if (end >= totalLength) end = totalLength - 1;
                        if (start < 0 || start > end) {
                            String hdr416 = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                    + "Content-Range: bytes */" + totalLength + "\r\n"
                                    + "Connection: close\r\n\r\n";
                            out.write(hdr416.getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                            return;
                        }
                        partial = true;
                    } catch (NumberFormatException ignored) {}
                }
            }

            StringBuilder hdr = new StringBuilder();
            hdr.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            hdr.append("Content-Type: ").append(mime).append("\r\n");
            hdr.append("Accept-Ranges: bytes\r\n");
            hdr.append("Cache-Control: no-store\r\n");
            long contentLength = -1;
            if (totalLength >= 0 && end >= start) {
                contentLength = (end - start) + 1;
                hdr.append("Content-Length: ").append(contentLength).append("\r\n");
                if (partial) {
                    hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(totalLength).append("\r\n");
                }
            }
            hdr.append("Connection: close\r\n\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            if ("HEAD".equals(method)) return;

            if (start > 0) {
                try {
                    FileChannel ch = fis.getChannel();
                    ch.position(start);
                } catch (Exception e) {
                    long skipped = 0;
                    while (skipped < start) {
                        long n = fis.skip(start - skipped);
                        if (n <= 0) break;
                        skipped += n;
                    }
                }
            }

            byte[] buf = new byte[65536];
            long remaining = contentLength;
            while (contentLength < 0 || remaining > 0) {
                int toRead = contentLength < 0 ? buf.length : (int) Math.min(buf.length, remaining);
                int n = fis.read(buf, 0, toRead);
                if (n == -1) break;
                out.write(buf, 0, n);
                if (contentLength >= 0) remaining -= n;
            }
            out.flush();
        } finally {
            try { if (fis != null) fis.close(); } catch (IOException ignored) {}
            try { if (afd != null) afd.close(); } catch (IOException ignored) {}
            try { if (pfd != null) pfd.close(); } catch (IOException ignored) {}
        }
    }

    private static void sendSimple(OutputStream out, String status, String mime, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + mime + "; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
        }
        if (c == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                    String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                    map.put(k, v);
                } catch (Exception ignored) {}
            }
        }
        return map;
    }

    private static String guessMime(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".avi")) return "video/x-msvideo";
        if (lower.endsWith(".ogv") || lower.endsWith(".ogg")) return "video/ogg";
        if (lower.endsWith(".3gp")) return "video/3gpp";
        if (lower.endsWith(".wmv")) return "video/x-ms-wmv";
        return "application/octet-stream";
    }
}
