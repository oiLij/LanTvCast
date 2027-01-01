package com.oilij.lantvcast.net;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;

public final class NetworkUtils {

    private NetworkUtils() {
    }

    public static final class InterfaceInfo {
        public final String ip;
        public final String interfaceName;
        public final boolean isHotspot;

        public InterfaceInfo(String ip, String interfaceName, boolean isHotspot) {
            this.ip = ip;
            this.interfaceName = interfaceName;
            this.isHotspot = isHotspot;
        }
    }

    public static String getBestLocalIpv4() {
        InterfaceInfo info = getBestLocalInterface();
        return info != null ? info.ip : null;
    }

    public static InterfaceInfo getBestLocalInterface() {
        InterfaceInfo best = null;
        int bestScore = -1;

        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) {
                return null;
            }
            for (NetworkInterface nif : Collections.list(interfaces)) {
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.US);
                if (isExcludedInterface(name)) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) {
                        continue;
                    }
                    String ip = addr.getHostAddress();
                    if (ip == null || ip.startsWith("169.254.")) {
                        continue;
                    }
                    int score = scoreCandidate(name, ip);
                    if (score > bestScore) {
                        bestScore = score;
                        best = new InterfaceInfo(ip, nif.getName(), isHotspotInterface(name, ip));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    public static String getLocalSubnetPrefix() {
        String ip = getBestLocalIpv4();
        if (ip == null) {
            return null;
        }
        int lastDot = ip.lastIndexOf('.');
        if (lastDot <= 0) {
            return null;
        }
        return ip.substring(0, lastDot);
    }

    private static boolean isExcludedInterface(String name) {
        return name.startsWith("rmnet")
                || name.startsWith("v4-rmnet")
                || name.startsWith("ccmni")
                || name.startsWith("pdp")
                || name.startsWith("tun")
                || name.startsWith("tap")
                || name.startsWith("dummy")
                || name.startsWith("lo");
    }

    private static boolean isHotspotInterface(String name, String ip) {
        return name.startsWith("ap")
                || name.startsWith("swlan")
                || name.startsWith("softap")
                || name.equals("wlan1")
                || ip.startsWith("192.168.43.");
    }

    private static int scoreCandidate(String name, String ip) {
        boolean hotspotIface = name.startsWith("ap")
                || name.startsWith("swlan")
                || name.startsWith("softap")
                || name.equals("wlan1");
        if (hotspotIface && ip.startsWith("192.168.43.")) {
            return 100;
        }
        if (hotspotIface && ip.startsWith("192.168.")) {
            return 95;
        }
        if (hotspotIface) {
            return 90;
        }
        if (ip.startsWith("192.168.43.")) {
            return 85;
        }
        if (name.startsWith("wlan0") && ip.startsWith("192.168.")) {
            return 75;
        }
        if (name.startsWith("wlan")) {
            return 70;
        }
        if (ip.startsWith("192.168.")) {
            return 60;
        }
        if (isPrivateRfc1918(ip)) {
            return 40;
        }
        return 10;
    }

    private static boolean isPrivateRfc1918(String ip) {
        if (ip.startsWith("10.")) {
            return true;
        }
        if (ip.startsWith("172.")) {
            String[] parts = ip.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return ip.startsWith("192.168.");
    }
}
