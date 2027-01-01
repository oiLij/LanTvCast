package com.oilij.lantvcast.engine.dlna;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Xml;

import com.oilij.lantvcast.model.DlnaDevice;
import com.oilij.lantvcast.net.NetworkUtils;

import org.xmlpull.v1.XmlPullParser;

import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DlnaDiscovery {

    public interface DiscoveryListener {
        void onDeviceFound(DlnaDevice device);

        void onScanFinished();

        void onScanError(String message);
    }

    private static final int TCP_SCAN_TIMEOUT_MS = 450;
    private static final int XML_FETCH_TIMEOUT_MS = 1500;
    private static final String SSDP_ADDR = "239.255.255.250";
    private static final int SSDP_PORT = 1900;

    private final Context appContext;
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private volatile Thread activeScanThread;

    public DlnaDiscovery(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public boolean isScanning() {
        return scanning.get();
    }

    public void stopScan() {
        scanning.set(false);
        Thread t = activeScanThread;
        if (t != null) {
            t.interrupt();
        }
    }

    public void startScan(String savedOrManualIp, DiscoveryListener listener) {
        stopScan();
        scanning.set(true);

        Thread scanThread = new Thread(() -> {
            Set<String> seenKeys = ConcurrentHashMap.newKeySet();
            ExecutorService pool = Executors.newFixedThreadPool(36, r -> {
                Thread t = new Thread(r, "LanTvCast-DlnaScan");
                t.setDaemon(true);
                return t;
            });

            try {
                CountDownLatch phaseLatch = new CountDownLatch(3);

                // 1. Probe saved/manual IP first
                pool.execute(() -> {
                    try {
                        if (savedOrManualIp != null && !savedOrManualIp.trim().isEmpty()) {
                            probeIpOrUrl(savedOrManualIp.trim(), seenKeys, listener);
                        }
                    } finally {
                        phaseLatch.countDown();
                    }
                });

                // 2. SSDP M-SEARCH
                pool.execute(() -> {
                    try {
                        runSsdpSearch(seenKeys, listener, pool);
                    } finally {
                        phaseLatch.countDown();
                    }
                });

                // 3. Fast Hotspot Subnet :9197 TCP Scanner
                pool.execute(() -> {
                    try {
                        runSubnet9197Scan(seenKeys, listener, pool);
                    } finally {
                        phaseLatch.countDown();
                    }
                });

                phaseLatch.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Exception ex) {
                if (listener != null) {
                    listener.onScanError(ex.getMessage() != null ? ex.getMessage() : "Scan failed");
                }
            } finally {
                scanning.set(false);
                pool.shutdownNow();
                if (listener != null) {
                    listener.onScanFinished();
                }
            }
        }, "LanTvCast-DlnaCoordinator");
        scanThread.setDaemon(true);
        this.activeScanThread = scanThread;
        scanThread.start();
    }

    public void probeSingleTarget(String ipOrUrl, DiscoveryListener listener) {
        Thread t = new Thread(() -> {
            Set<String> seenKeys = ConcurrentHashMap.newKeySet();
            boolean found = probeIpOrUrl(ipOrUrl, seenKeys, listener);
            if (!found && listener != null) {
                listener.onScanError("No DLNA renderer found at " + ipOrUrl);
            }
            if (listener != null) {
                listener.onScanFinished();
            }
        }, "LanTvCast-DlnaProbe");
        t.setDaemon(true);
        t.start();
    }

    private boolean probeIpOrUrl(String rawInput, Set<String> seenKeys, DiscoveryListener listener) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return false;
        }
        String target = rawInput.trim();
        List<String> candidateUrls = new ArrayList<>();
        if (target.startsWith("http://") || target.startsWith("https://")) {
            candidateUrls.add(target);
        } else {
            String host = target;
            if (host.contains(":")) {
                candidateUrls.add("http://" + host + "/dmr");
                host = host.substring(0, host.indexOf(':'));
            }
            candidateUrls.add("http://" + host + ":9197/dmr");
            candidateUrls.add("http://" + host + ":7676/smp_15_");
            candidateUrls.add("http://" + host + ":7676/smp_18_");
            candidateUrls.add("http://" + host + ":7676/smp_2_");
        }

        for (String url : candidateUrls) {
            DlnaDevice device = fetchAndParseDevice(url);
            if (device != null && emitDevice(device, seenKeys, listener)) {
                return true;
            }
        }
        return false;
    }

    private void runSsdpSearch(
            Set<String> seenKeys,
            DiscoveryListener listener,
            ExecutorService pool) {
        WifiManager wifiManager = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock multicastLock = null;
        DatagramSocket socket = null;
        try {
            if (wifiManager != null) {
                multicastLock = wifiManager.createMulticastLock("LanTvCast-SSDP");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }

            socket = new DatagramSocket();
            socket.setBroadcast(true);
            socket.setSoTimeout(2500);

            InetAddress group = InetAddress.getByName(SSDP_ADDR);
            String[] searchTargets = new String[]{
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                    "urn:schemas-upnp-org:service:AVTransport:1"
            };
            for (String st : searchTargets) {
                String msg = "M-SEARCH * HTTP/1.1\r\n"
                        + "HOST: 239.255.255.250:1900\r\n"
                        + "MAN: \"ssdp:discover\"\r\n"
                        + "MX: 2\r\n"
                        + "ST: " + st + "\r\n\r\n";
                byte[] bytes = msg.getBytes(StandardCharsets.US_ASCII);
                socket.send(new DatagramPacket(bytes, bytes.length, group, SSDP_PORT));
            }

            long deadline = System.currentTimeMillis() + 3000L;
            byte[] buf = new byte[4096];
            Set<String> seenLocations = ConcurrentHashMap.newKeySet();

            while (scanning.get() && System.currentTimeMillis() < deadline) {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(packet);
                    String resp = new String(
                            packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
                    String location = extractHeader(resp, "LOCATION");
                    if (location != null && !location.isEmpty() && seenLocations.add(location)) {
                        pool.execute(() -> {
                            DlnaDevice dev = fetchAndParseDevice(location);
                            if (dev != null) {
                                emitDevice(dev, seenKeys, listener);
                            }
                        });
                    }
                } catch (Exception timeoutOrAbort) {
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (socket != null) {
                socket.close();
            }
            if (multicastLock != null && multicastLock.isHeld()) {
                try {
                    multicastLock.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void runSubnet9197Scan(
            Set<String> seenKeys,
            DiscoveryListener listener,
            ExecutorService parentPool) {
        String ownIp = NetworkUtils.getBestLocalIpv4();
        String prefix = NetworkUtils.getLocalSubnetPrefix();
        if (prefix == null || prefix.isEmpty()) {
            return;
        }

        ExecutorService tcpPool = Executors.newFixedThreadPool(32, r -> {
            Thread t = new Thread(r, "LanTvCast-Tcp9197");
            t.setDaemon(true);
            return t;
        });

        CountDownLatch latch = new CountDownLatch(254);
        for (int host = 1; host <= 254; host++) {
            final String candidateIp = prefix + "." + host;
            tcpPool.execute(() -> {
                try {
                    if (!scanning.get() || candidateIp.equals(ownIp)) {
                        return;
                    }
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(candidateIp, 9197), TCP_SCAN_TIMEOUT_MS);
                        String dmrUrl = "http://" + candidateIp + ":9197/dmr";
                        if (!parentPool.isShutdown()) {
                            parentPool.execute(() -> {
                                DlnaDevice dev = fetchAndParseDevice(dmrUrl);
                                if (dev != null) {
                                    emitDevice(dev, seenKeys, listener);
                                }
                            });
                        }
                    } catch (Exception ignored) {
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            tcpPool.shutdownNow();
        }
    }

    private static boolean emitDevice(
            DlnaDevice device,
            Set<String> seenKeys,
            DiscoveryListener listener) {
        if (device == null || device.getAvTransportControlUrl().isEmpty()) {
            return false;
        }
        if (seenKeys.add(device.getDedupeKey()) && listener != null) {
            listener.onDeviceFound(device);
            return true;
        }
        return false;
    }

    public static DlnaDevice fetchAndParseDevice(String locationUrl) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(locationUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(XML_FETCH_TIMEOUT_MS);
            conn.setReadTimeout(XML_FETCH_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() != 200) {
                return null;
            }

            try (InputStream is = conn.getInputStream()) {
                return parseDeviceDescription(locationUrl, url, is);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static DlnaDevice parseDeviceDescription(
            String locationUrl,
            URL baseUrl,
            InputStream xmlStream) throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        parser.setInput(xmlStream, null);

        String friendlyName = "";
        String manufacturer = "";
        String avTransportControlUrl = "";
        String renderingControlUrl = "";

        boolean inService = false;
        String currentServiceType = "";
        String currentControlUrl = "";

        URI baseUri = new URI(locationUrl);
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("service".equalsIgnoreCase(tag)) {
                    inService = true;
                    currentServiceType = "";
                    currentControlUrl = "";
                } else if ("friendlyName".equalsIgnoreCase(tag) && friendlyName.isEmpty()) {
                    friendlyName = safeNextText(parser);
                } else if ("manufacturer".equalsIgnoreCase(tag) && manufacturer.isEmpty()) {
                    manufacturer = safeNextText(parser);
                } else if (inService && "serviceType".equalsIgnoreCase(tag)) {
                    currentServiceType = safeNextText(parser);
                } else if (inService && "controlURL".equalsIgnoreCase(tag)) {
                    currentControlUrl = safeNextText(parser);
                }
            } else if (event == XmlPullParser.END_TAG) {
                if ("service".equalsIgnoreCase(parser.getName()) && inService) {
                    if (!currentControlUrl.isEmpty()) {
                        String resolved = baseUri.resolve(currentControlUrl).toString();
                        String lowerType = currentServiceType.toLowerCase(Locale.US);
                        if (lowerType.contains("avtransport")) {
                            avTransportControlUrl = resolved;
                        } else if (lowerType.contains("renderingcontrol")) {
                            renderingControlUrl = resolved;
                        }
                    }
                    inService = false;
                }
            }
            event = parser.next();
        }

        if (avTransportControlUrl.isEmpty()) {
            return null;
        }
        int port = baseUrl.getPort() > 0 ? baseUrl.getPort() : 80;
        return new DlnaDevice(
                friendlyName,
                baseUrl.getHost(),
                port,
                locationUrl,
                avTransportControlUrl,
                renderingControlUrl,
                manufacturer
        );
    }

    private static String safeNextText(XmlPullParser parser) {
        try {
            String text = parser.nextText();
            return text != null ? text.trim() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String extractHeader(String response, String headerName) {
        String[] lines = response.split("\r?\n");
        String prefix = headerName.toLowerCase(Locale.US) + ":";
        for (String line : lines) {
            if (line.toLowerCase(Locale.US).startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }
}
