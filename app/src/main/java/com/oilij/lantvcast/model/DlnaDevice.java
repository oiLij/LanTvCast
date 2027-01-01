package com.oilij.lantvcast.model;

import java.util.Objects;

public final class DlnaDevice {

    private final String friendlyName;
    private final String ip;
    private final int port;
    private final String locationUrl;
    private final String avTransportControlUrl;
    private final String renderingControlUrl;
    private final String manufacturer;

    public DlnaDevice(
            String friendlyName,
            String ip,
            int port,
            String locationUrl,
            String avTransportControlUrl,
            String renderingControlUrl,
            String manufacturer) {
        this.friendlyName = (friendlyName != null && !friendlyName.trim().isEmpty())
                ? friendlyName.trim()
                : ("DLNA TV (" + ip + ")");
        this.ip = ip != null ? ip : "";
        this.port = port;
        this.locationUrl = locationUrl != null ? locationUrl : "";
        this.avTransportControlUrl = avTransportControlUrl != null ? avTransportControlUrl : "";
        this.renderingControlUrl = renderingControlUrl != null ? renderingControlUrl : "";
        this.manufacturer = manufacturer != null ? manufacturer : "";
    }

    public String getFriendlyName() {
        return friendlyName;
    }

    public String getIp() {
        return ip;
    }

    public int getPort() {
        return port;
    }

    public String getLocationUrl() {
        return locationUrl;
    }

    public String getAvTransportControlUrl() {
        return avTransportControlUrl;
    }

    public String getRenderingControlUrl() {
        return renderingControlUrl;
    }

    public String getManufacturer() {
        return manufacturer;
    }

    public String getDedupeKey() {
        return ip + ":" + avTransportControlUrl;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DlnaDevice)) return false;
        DlnaDevice that = (DlnaDevice) o;
        return port == that.port
                && Objects.equals(ip, that.ip)
                && Objects.equals(avTransportControlUrl, that.avTransportControlUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(ip, port, avTransportControlUrl);
    }
}
