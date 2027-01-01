package com.oilij.lantvcast.server;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class HttpRangeServer {

    private static final int BUFFER_SIZE = 65536;
    private static final int MAX_POST_BODY_BYTES = 16384;
    private static final String DLNA_STREAMING_FEATURES =
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    private static final String DLNA_INTERACTIVE_FEATURES =
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000";

    private final Context appContext;
    private final WebReceiverState webReceiverState;
    private final AtomicInteger activeConnections = new AtomicInteger(0);
    private final AtomicLong bytesServed = new AtomicLong(0L);

    private volatile boolean running = false;
    private volatile MediaItem currentItem;
    private ServerSocket serverSocket;
    private ExecutorService clientExecutor;
    private Thread acceptThread;
    private int boundPort = -1;

    public HttpRangeServer(Context context, WebReceiverState webReceiverState) {
        this.appContext = context.getApplicationContext();
        this.webReceiverState = webReceiverState;
    }

    public synchronized void start(int preferredPort) throws IOException {
        if (running && serverSocket != null && !serverSocket.isClosed()) {
            return;
        }

        ServerSocket socket = bindServerSocket(preferredPort);
        this.serverSocket = socket;
        this.boundPort = socket.getLocalPort();
        this.running = true;

        this.clientExecutor = Executors.newFixedThreadPool(12, r -> {
            Thread t = new Thread(r, "LanTvCast-HttpWorker");
            t.setDaemon(true);
            return t;
        });

        this.acceptThread = new Thread(this::acceptLoop, "LanTvCast-HttpAccept");
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (clientExecutor != null) {
            clientExecutor.shutdownNow();
            clientExecutor = null;
        }
        boundPort = -1;
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return boundPort;
    }

    public int getActiveConnections() {
        return activeConnections.get();
    }

    public long getBytesServed() {
        return bytesServed.get();
    }

    public void setCurrentItem(MediaItem item) {
        this.currentItem = item;
    }

    public MediaItem getCurrentItem() {
        return currentItem;
    }

    private ServerSocket bindServerSocket(int preferredPort) throws IOException {
        int[] candidates = new int[]{preferredPort, 8080, 8081, 8082, 8083, 8084, 8085, 0};
        IOException lastEx = null;
        for (int port : candidates) {
            if (port < 0) continue;
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress("0.0.0.0", port), 64);
                return ss;
            } catch (IOException ex) {
                lastEx = ex;
            }
        }
        throw lastEx != null ? lastEx : new IOException("Unable to bind HTTP server port");
    }

    private void acceptLoop() {
        while (running && serverSocket != null && !serverSocket.isClosed()) {
            try {
                Socket client = serverSocket.accept();
                client.setTcpNoDelay(true);
                client.setSoTimeout(30000);
                ExecutorService exec = this.clientExecutor;
                if (exec != null && !exec.isShutdown()) {
                    exec.execute(() -> handleClient(client));
                } else {
                    client.close();
                }
            } catch (IOException ignored) {
                if (!running) {
                    break;
                }
            }
        }
    }

    private void handleClient(Socket client) {
        activeConnections.incrementAndGet();
        try (Socket sock = client) {
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream(), 8192);
            OutputStream out = sock.getOutputStream();

            String requestLine = readHttpLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeSimpleResponse(out, 400, "Bad Request", "text/plain", "Bad Request");
                return;
            }

            String method = parts[0].toUpperCase(Locale.US);
            String rawTarget = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readHttpLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
                    String val = line.substring(colon + 1).trim();
                    headers.put(key, val);
                }
            }

            if ("OPTIONS".equals(method)) {
                writeOptionsResponse(out);
                return;
            }

            String path = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }

            if ("GET".equals(method) && "/health".equals(path)) {
                String json = "{\"status\":\"ok\",\"port\":" + boundPort
                        + ",\"activeConnections\":" + activeConnections.get()
                        + ",\"bytesServed\":" + bytesServed.get() + "}";
                writeSimpleResponse(out, 200, "OK", "application/json; charset=utf-8", json);
            } else if ("GET".equals(method) && "/tv".equals(path)) {
                writeSimpleResponse(out, 200, "OK", "text/html; charset=utf-8", WebReceiverHtml.getHtml());
            } else if ("GET".equals(method) && "/api/poll".equals(path)) {
                long lastSeq = parseQueryLong(query, "lastSeq", 0L);
                String json = webReceiverState.buildPollResponseJson(lastSeq);
                writeSimpleResponse(out, 200, "OK", "application/json; charset=utf-8", json);
            } else if ("GET".equals(method) && "/api/queue".equals(path)) {
                String json = webReceiverState.buildQueueJson();
                writeSimpleResponse(out, 200, "OK", "application/json; charset=utf-8", json);
            } else if ("POST".equals(method) && "/api/select".equals(path)) {
                int contentLength = parseIntSafe(headers.get("content-length"), 0);
                String body = readBody(in, Math.min(contentLength, MAX_POST_BODY_BYTES));
                boolean ok = webReceiverState.handleSelectJson(body);
                if (ok) {
                    writeSimpleResponse(out, 200, "OK", "application/json; charset=utf-8", "{\"ok\":true}");
                } else {
                    writeSimpleResponse(out, 400, "Bad Request", "application/json; charset=utf-8", "{\"ok\":false}");
                }
            } else if ("POST".equals(method) && "/api/report".equals(path)) {
                int contentLength = parseIntSafe(headers.get("content-length"), 0);
                String body = readBody(in, Math.min(contentLength, MAX_POST_BODY_BYTES));
                webReceiverState.updateTelemetryFromJson(body);
                writeSimpleResponse(out, 200, "OK", "application/json; charset=utf-8", "{\"ok\":true}");
            } else if (("GET".equals(method) || "HEAD".equals(method)) && path.startsWith("/stream/")) {
                handleStreamRequest(method, path, headers, out);
            } else {
                writeSimpleResponse(out, 404, "Not Found", "text/plain", "Not Found");
            }
        } catch (IOException ignored) {
            // Client abort / broken pipe / connection reset during TV scrubbing is normal.
        } finally {
            activeConnections.decrementAndGet();
        }
    }

    private void handleStreamRequest(
            String method,
            String path,
            Map<String, String> headers,
            OutputStream out) throws IOException {
        MediaItem item = this.currentItem;
        if (item == null || item.getVideoUri() == null) {
            writeSimpleResponse(out, 404, "Not Found", "text/plain", "No active media");
            return;
        }
        String expectedPrefix = "/stream/" + item.getStreamToken() + "/";
        if (!path.startsWith(expectedPrefix)) {
            writeSimpleResponse(out, 404, "Not Found", "text/plain", "Stream token expired");
            return;
        }

        Uri uri = item.getVideoUri();
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            serveLocalFile(method, item, new File(uri.getPath()), headers, out);
        } else {
            serveContentUri(method, item, uri, headers, out);
        }
    }

    private void serveLocalFile(
            String method,
            MediaItem item,
            File file,
            Map<String, String> headers,
            OutputStream out) throws IOException {
        if (!file.exists() || !file.isFile() || !file.canRead()) {
            writeSimpleResponse(out, 404, "Not Found", "text/plain", "Unable to open media");
            return;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long totalLength = item.getFileSizeBytes() > 0L ? item.getFileSizeBytes() : raf.length();
            if (totalLength <= 0L) {
                totalLength = raf.length();
            }
            if (totalLength <= 0L) {
                writeSimpleResponse(out, 500, "Internal Server Error", "text/plain", "Unknown file size");
                return;
            }

            long[] range = resolveRequestedRange(headers, totalLength, out);
            if (range == null) {
                return;
            }
            long start = range[0];
            long end = range[1];
            boolean isPartial = range[2] == 1L;
            long contentLength = (end - start) + 1L;

            writeStreamHeaders(out, item, isPartial, start, end, totalLength, contentLength);
            if ("HEAD".equals(method)) {
                return;
            }

            raf.seek(start);
            byte[] buffer = new byte[BUFFER_SIZE];
            long remaining = contentLength;
            while (remaining > 0L && running && !Thread.currentThread().isInterrupted()) {
                int toRead = (int) Math.min(buffer.length, remaining);
                int read = raf.read(buffer, 0, toRead);
                if (read == -1) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
                bytesServed.addAndGet(read);
            }
            out.flush();
        }
    }

    private void serveContentUri(
            String method,
            MediaItem item,
            Uri uri,
            Map<String, String> headers,
            OutputStream out) throws IOException {
        long totalLength = item.getFileSizeBytes();
        ContentResolver resolver = appContext.getContentResolver();
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
            if (pfd == null) {
                writeSimpleResponse(out, 404, "Not Found", "text/plain", "Unable to open media");
                return;
            }
            if (totalLength <= 0L) {
                long statSize = pfd.getStatSize();
                if (statSize > 0L) {
                    totalLength = statSize;
                }
            }
            if (totalLength <= 0L) {
                writeSimpleResponse(out, 500, "Internal Server Error", "text/plain", "Unknown file size");
                return;
            }

            long[] range = resolveRequestedRange(headers, totalLength, out);
            if (range == null) {
                return;
            }
            long start = range[0];
            long end = range[1];
            boolean isPartial = range[2] == 1L;
            long contentLength = (end - start) + 1L;

            writeStreamHeaders(out, item, isPartial, start, end, totalLength, contentLength);
            if ("HEAD".equals(method)) {
                return;
            }

            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                seekInputStream(fis, start);
                byte[] buffer = new byte[BUFFER_SIZE];
                long remaining = contentLength;
                while (remaining > 0L && running && !Thread.currentThread().isInterrupted()) {
                    int toRead = (int) Math.min(buffer.length, remaining);
                    int read = fis.read(buffer, 0, toRead);
                    if (read == -1) {
                        break;
                    }
                    out.write(buffer, 0, read);
                    remaining -= read;
                    bytesServed.addAndGet(read);
                }
                out.flush();
            }
        }
    }

    private static long[] resolveRequestedRange(
            Map<String, String> headers,
            long totalLength,
            OutputStream out) throws IOException {
        String rangeHeader = headers.get("range");
        long start = 0L;
        long end = totalLength - 1L;
        boolean isPartial = false;

        if (rangeHeader != null && !rangeHeader.isEmpty()) {
            long[] parsed = parseByteRange(rangeHeader, totalLength);
            if (parsed == null) {
                writeRangeNotSatisfiable(out, totalLength);
                return null;
            }
            start = parsed[0];
            end = parsed[1];
            isPartial = true;
        }
        return new long[]{start, end, isPartial ? 1L : 0L};
    }

    private static void writeStreamHeaders(
            OutputStream out,
            MediaItem item,
            boolean isPartial,
            long start,
            long end,
            long totalLength,
            long contentLength) throws IOException {
        boolean isImage = item.getMediaType() == MediaType.IMAGE;
        String transferMode = isImage ? "Interactive" : "Streaming";
        String contentFeatures = isImage ? DLNA_INTERACTIVE_FEATURES : DLNA_STREAMING_FEATURES;

        StringBuilder hdr = new StringBuilder();
        if (isPartial) {
            hdr.append("HTTP/1.1 206 Partial Content\r\n");
            hdr.append("Content-Range: bytes ").append(start).append("-").append(end)
                    .append("/").append(totalLength).append("\r\n");
        } else {
            hdr.append("HTTP/1.1 200 OK\r\n");
        }
        hdr.append("Accept-Ranges: bytes\r\n");
        hdr.append("Content-Type: ").append(item.getMimeType()).append("\r\n");
        hdr.append("Content-Length: ").append(contentLength).append("\r\n");
        hdr.append("transferMode.dlna.org: ").append(transferMode).append("\r\n");
        hdr.append("contentFeatures.dlna.org: ").append(contentFeatures).append("\r\n");
        hdr.append("Access-Control-Allow-Origin: *\r\n");
        hdr.append("Connection: close\r\n\r\n");

        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void seekInputStream(FileInputStream fis, long startOffset) throws IOException {
        if (startOffset <= 0L) {
            return;
        }
        try {
            FileChannel channel = fis.getChannel();
            channel.position(startOffset);
            return;
        } catch (IOException ignored) {
            // Fall back to loop-skip only if channel is non-seekable.
        }
        long remaining = startOffset;
        byte[] skipBuf = new byte[8192];
        while (remaining > 0L) {
            long skipped = fis.skip(remaining);
            if (skipped > 0L) {
                remaining -= skipped;
            } else {
                int read = fis.read(skipBuf, 0, (int) Math.min(skipBuf.length, remaining));
                if (read <= 0) {
                    break;
                }
                remaining -= read;
            }
        }
    }

    private static long[] parseByteRange(String rangeHeader, long totalLength) {
        String value = rangeHeader.trim().toLowerCase(Locale.US);
        if (!value.startsWith("bytes=")) {
            return null;
        }
        String spec = value.substring(6).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) {
            spec = spec.substring(0, comma).trim();
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }

        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();

        try {
            long start;
            long end;
            if (startPart.isEmpty()) {
                long suffixLen = Long.parseLong(endPart);
                if (suffixLen <= 0L) {
                    return null;
                }
                start = Math.max(0L, totalLength - suffixLen);
                end = totalLength - 1L;
            } else {
                start = Long.parseLong(startPart);
                if (start < 0L || start >= totalLength) {
                    return null;
                }
                if (endPart.isEmpty()) {
                    end = totalLength - 1L;
                } else {
                    end = Long.parseLong(endPart);
                    if (end < start) {
                        return null;
                    }
                    if (end >= totalLength) {
                        end = totalLength - 1L;
                    }
                }
            }
            return new long[]{start, end};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void writeRangeNotSatisfiable(OutputStream out, long totalLength) throws IOException {
        String response = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                + "Content-Range: bytes */" + totalLength + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeOptionsResponse(OutputStream out) throws IOException {
        String response = "HTTP/1.1 204 No Content\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, HEAD, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type, Range\r\n"
                + "Connection: close\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeSimpleResponse(
            OutputStream out,
            int code,
            String reason,
            String contentType,
            String body) throws IOException {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bodyBytes);
        out.flush();
    }

    private static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        boolean sawChar = false;
        while ((b = in.read()) != -1) {
            sawChar = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
            }
            if (baos.size() > 8192) {
                break;
            }
        }
        if (!sawChar && baos.size() == 0) {
            return null;
        }
        return baos.toString(StandardCharsets.US_ASCII.name());
    }

    private static String readBody(InputStream in, int length) throws IOException {
        if (length <= 0) {
            return "";
        }
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(buf, offset, length - offset);
            if (read == -1) {
                break;
            }
            offset += read;
        }
        return new String(buf, 0, offset, StandardCharsets.UTF_8);
    }

    private static long parseQueryLong(String query, String key, long fallback) {
        if (query == null || query.isEmpty()) {
            return fallback;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                try {
                    return Long.parseLong(pair.substring(eq + 1));
                } catch (NumberFormatException ignored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private static int parseIntSafe(String raw, int fallback) {
        if (raw == null || raw.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
