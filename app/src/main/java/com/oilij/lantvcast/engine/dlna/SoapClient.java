package com.oilij.lantvcast.engine.dlna;

import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.util.MediaUriHelper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SoapClient {

    public static final String SERVICE_AV_TRANSPORT =
            "urn:schemas-upnp-org:service:AVTransport:1";
    public static final String SERVICE_RENDERING_CONTROL =
            "urn:schemas-upnp-org:service:RenderingControl:1";
    private static final String DLNA_PROTOCOL_FEATURES =
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    private static final int TIMEOUT_MS = 3000;

    public static final class SoapHttpException extends IOException {
        public final int statusCode;

        public SoapHttpException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }
    }

    public static final class PositionInfo {
        public final long relTimeMs;
        public final long durationMs;

        public PositionInfo(long relTimeMs, long durationMs) {
            this.relTimeMs = Math.max(0L, relTimeMs);
            this.durationMs = Math.max(0L, durationMs);
        }
    }

    private SoapClient() {
    }

    public static void setAVTransportURI(
            String controlUrl,
            String streamUrl,
            MediaItem item,
            boolean includeDidlMetadata) throws IOException {
        String escapedMetadata = includeDidlMetadata
                ? xmlEscape(buildDidlLiteXml(streamUrl, item))
                : "";
        String body = "<u:SetAVTransportURI xmlns:u=\"" + SERVICE_AV_TRANSPORT + "\">"
                + "<InstanceID>0</InstanceID>"
                + "<CurrentURI>" + xmlEscape(streamUrl) + "</CurrentURI>"
                + "<CurrentURIMetaData>" + escapedMetadata + "</CurrentURIMetaData>"
                + "</u:SetAVTransportURI>";
        postSoap(controlUrl, SERVICE_AV_TRANSPORT, "SetAVTransportURI", body);
    }

    public static void play(String controlUrl) throws IOException {
        String body = "<u:Play xmlns:u=\"" + SERVICE_AV_TRANSPORT + "\">"
                + "<InstanceID>0</InstanceID>"
                + "<Speed>1</Speed>"
                + "</u:Play>";
        postSoap(controlUrl, SERVICE_AV_TRANSPORT, "Play", body);
    }

    public static void pause(String controlUrl) throws IOException {
        String body = "<u:Pause xmlns:u=\"" + SERVICE_AV_TRANSPORT + "\">"
                + "<InstanceID>0</InstanceID>"
                + "</u:Pause>";
        postSoap(controlUrl, SERVICE_AV_TRANSPORT, "Pause", body);
    }

    public static void stop(String controlUrl) throws IOException {
        String body = "<u:Stop xmlns:u=\"" + SERVICE_AV_TRANSPORT + "\">"
                + "<InstanceID>0</InstanceID>"
                + "</u:Stop>";
        postSoap(controlUrl, SERVICE_AV_TRANSPORT, "Stop", body);
    }

    public static void seek(String controlUrl, long positionMs) throws IOException {
        String target = MediaUriHelper.formatDuration(Math.max(0L, positionMs));
        String body = "<u:Seek xmlns:u=\"" + SERVICE_AV_TRANSPORT + "\">"
                + "<InstanceID>0</InstanceID>"
                + "<Unit>REL_TIME</Unit>"
                + "<Target>" + target + "</Target>"
                + "</u:Seek>";
        postSoap(controlUrl, SERVICE_AV_TRANSPORT, "Seek", body);
    }

    public static PositionInfo getPositionInfo(String controlUrl) throws IOException {
        String body = "<u:GetPositionInfo xmlns:u=\"" + SERVICE_AV_TRANSPORT + "\">"
                + "<InstanceID>0</InstanceID>"
                + "</u:GetPositionInfo>";
        String xml = postSoap(controlUrl, SERVICE_AV_TRANSPORT, "GetPositionInfo", body);
        long relMs = parseDurationToMs(extractTagValue(xml, "RelTime"));
        long durMs = parseDurationToMs(extractTagValue(xml, "TrackDuration"));
        return new PositionInfo(relMs, durMs);
    }

    public static String getTransportInfo(String controlUrl) throws IOException {
        String body = "<u:GetTransportInfo xmlns:u=\"" + SERVICE_AV_TRANSPORT + "\">"
                + "<InstanceID>0</InstanceID>"
                + "</u:GetTransportInfo>";
        String xml = postSoap(controlUrl, SERVICE_AV_TRANSPORT, "GetTransportInfo", body);
        return extractTagValue(xml, "CurrentTransportState");
    }

    public static int getVolume(String renderingControlUrl) throws IOException {
        if (renderingControlUrl == null || renderingControlUrl.isEmpty()) {
            return -1;
        }
        String body = "<u:GetVolume xmlns:u=\"" + SERVICE_RENDERING_CONTROL + "\">"
                + "<InstanceID>0</InstanceID>"
                + "<Channel>Master</Channel>"
                + "</u:GetVolume>";
        String xml = postSoap(renderingControlUrl, SERVICE_RENDERING_CONTROL, "GetVolume", body);
        String raw = extractTagValue(xml, "CurrentVolume");
        try {
            return Math.max(0, Math.min(100, Integer.parseInt(raw)));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    public static void setVolume(String renderingControlUrl, int percent) throws IOException {
        if (renderingControlUrl == null || renderingControlUrl.isEmpty()) {
            return;
        }
        int clamped = Math.max(0, Math.min(100, percent));
        String body = "<u:SetVolume xmlns:u=\"" + SERVICE_RENDERING_CONTROL + "\">"
                + "<InstanceID>0</InstanceID>"
                + "<Channel>Master</Channel>"
                + "<DesiredVolume>" + clamped + "</DesiredVolume>"
                + "</u:SetVolume>";
        postSoap(renderingControlUrl, SERVICE_RENDERING_CONTROL, "SetVolume", body);
    }

    private static String buildDidlLiteXml(String streamUrl, MediaItem item) {
        String title = item != null ? item.getDisplayName() : "Movie";
        String mime = item != null ? item.getMimeType() : "video/mp4";
        long size = item != null ? item.getFileSizeBytes() : 0L;
        String protocolInfo = "http-get:*:" + mime + ":" + DLNA_PROTOCOL_FEATURES;
        String sizeAttr = size > 0L ? " size=\"" + size + "\"" : "";

        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>" + xmlEscape(title) + "</dc:title>"
                + "<upnp:class>object.item.videoItem.movie</upnp:class>"
                + "<res protocolInfo=\"" + xmlEscape(protocolInfo) + "\"" + sizeAttr + ">"
                + xmlEscape(streamUrl)
                + "</res>"
                + "</item>"
                + "</DIDL-Lite>";
    }

    private static String postSoap(
            String controlUrl,
            String serviceType,
            String action,
            String bodyXml) throws IOException {
        String envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body>" + bodyXml + "</s:Body>"
                + "</s:Envelope>";

        byte[] payload = envelope.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = null;
        try {
            URL url = new URL(controlUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            conn.setRequestProperty("SOAPACTION", "\"" + serviceType + "#" + action + "\"");
            conn.setFixedLengthStreamingMode(payload.length);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String resp = readFully(stream);
            if (code >= 400) {
                throw new SoapHttpException(code, action + " failed with HTTP " + code);
            }
            return resp;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readFully(InputStream is) throws IOException {
        if (is == null) {
            return "";
        }
        try (InputStream in = is) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toString(StandardCharsets.UTF_8.name());
        }
    }

    public static String xmlEscape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&apos;");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

    private static String extractTagValue(String xml, String tagName) {
        if (xml == null || xml.isEmpty()) {
            return "";
        }
        Pattern pattern = Pattern.compile(
                "<(?:[a-zA-Z0-9_]+:)?" + Pattern.quote(tagName) + "\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_]+:)?" + Pattern.quote(tagName) + ">",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Matcher matcher = pattern.matcher(xml);
        if (matcher.find()) {
            String val = matcher.group(1);
            return val != null ? val.trim() : "";
        }
        return "";
    }

    public static long parseDurationToMs(String hhmmss) {
        if (hhmmss == null || hhmmss.isEmpty() || "NOT_IMPLEMENTED".equalsIgnoreCase(hhmmss)) {
            return 0L;
        }
        String[] parts = hhmmss.trim().split(":");
        if (parts.length != 3) {
            return 0L;
        }
        try {
            long hours = Long.parseLong(parts[0]);
            long minutes = Long.parseLong(parts[1]);
            String secPart = parts[2];
            int dot = secPart.indexOf('.');
            long seconds;
            long millis = 0L;
            if (dot >= 0) {
                seconds = Long.parseLong(secPart.substring(0, dot));
                String frac = secPart.substring(dot + 1);
                if (frac.length() > 3) frac = frac.substring(0, 3);
                while (frac.length() < 3) frac += "0";
                millis = Long.parseLong(frac);
            } else {
                seconds = Long.parseLong(secPart);
            }
            return ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L + millis;
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }
}
