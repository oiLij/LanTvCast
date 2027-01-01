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

    public static String getBestLocalIp() {
        return getBestLocalIpv4();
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
                    if (!(addr instanceof Inet4Address)
                            || addr.isLoopbackAddress()
                            || addr.isLinkLocalAddress()) {
                        continue;
                    }
                    if (!isPrivateLanIpv4(addr.getAddress())) {
                        continue;
                    }
                    String ip = addr.getHostAddress();
                    if (ip == null || ip.isEmpty()) {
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
        String ip = getBestLocalIp();
        if (ip == null) {
            return null;
        }
        int lastDot = ip.lastIndexOf('.');
        if (lastDot <= 0) {
            return null;
        }
        return ip.substring(0, lastDot);
    }

    public static boolean isPrivateLanIpv4(byte[] addr) {
        if (addr == null || addr.length != 4) {
            return false;
        }
        int b0 = addr[0] & 0xFF;
        int b1 = addr[1] & 0xFF;
        int b2 = addr[2] & 0xFF;

        // Explicitly reject 192.0.0.0/24 (464XLAT CLAT e.g. 192.0.0.4)
        if (b0 == 192 && b1 == 0 && b2 == 0) {
            return false;
        }
        // Explicitly reject 100.64.0.0/10 (CGNAT)
        if (b0 == 100 && b1 >= 64 && b1 <= 127) {
            return false;
        }
        // Explicitly reject 169.254.0.0/16 (link-local) and 127.0.0.0/8 (loopback)
        if ((b0 == 169 && b1 == 254) || b0 == 127) {
            return false;
        }

        // Accept ONLY RFC 1918 private LAN ranges:
        // 192.168.0.0/16, 10.0.0.0/8, 172.16.0.0/12
        if (b0 == 192 && b1 == 168) {
            return true;
        }
        if (b0 == 10) {
            return true;
        }
        return b0 == 172 && b1 >= 16 && b1 <= 31;
    }

    private static boolean isExcludedInterface(String name) {
        return name.startsWith("rmnet")
                || name.startsWith("v4-")
                || name.startsWith("ccmni")
                || name.startsWith("clat")
                || name.startsWith("pdp")
                || name.startsWith("epdg")
                || name.startsWith("iwlan")
                || name.startsWith("tun")
                || name.startsWith("tap")
                || name.startsWith("ppp")
                || name.startsWith("dummy")
                || name.startsWith("lo")
                || name.startsWith("sit")
                || name.startsWith("ip6tnl");
    }

    private static boolean isExplicitHotspotInterface(String name) {
        return name.startsWith("ap")
                || name.startsWith("swlan")
                || name.startsWith("softap")
                || name.equals("wlan1")
                || name.startsWith("rndis");
    }

    private static boolean isHotspotInterface(String name, String ip) {
        return isExplicitHotspotInterface(name) || ip.startsWith("192.168.43.");
    }

    private static int scoreCandidate(String name, String ip) {
        // 1. Explicit hotspot / tethering interfaces
        if (isExplicitHotspotInterface(name)) {
            if (ip.startsWith("192.168.43.")) {
                return 105;
            }
            if (ip.startsWith("192.168.")) {
                return 102;
            }
            return 100;
        }
        // 2. Standard Wi-Fi
        if (name.equals("wlan0") || name.startsWith("wlan0:")) {
            if (ip.startsWith("192.168.")) {
                return 85;
            }
            return 80;
        }
        if (name.startsWith("wlan")) {
            return 70;
        }
        // 3. Other RFC1918 private LAN interfaces
        if (ip.startsWith("192.168.")) {
            return 55;
        }
        if (ip.startsWith("10.")) {
            return 50;
        }
        return 45;
    }
}
