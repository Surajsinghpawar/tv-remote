package com.bravia.remote.tv;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Universal Smart TV discovery:
 *   1. mDNS (_androidtvremote2._tcp.) for Google TV / Android TV
 *   2. Fast parallel Wi-Fi /24 scan detecting:
 *      - Google TV / Android TV (port 6467)
 *      - Amazon Fire TV (port 5555 without 6467)
 *      - Roku TV / Stick (port 8060 ECP)
 *      - Samsung Tizen TV (ports 8001 / 8002)
 */
public final class TvDiscovery {
    private static final String SERVICE_TYPE = "_androidtvremote2._tcp.";

    public static final class FoundTv {
        public final String name;
        public final String host;
        public final int port;
        public final String type;

        public FoundTv(String name, String host, int port, String type) {
            this.name = name;
            this.host = host;
            this.port = port;
            this.type = type;
        }

        public String getTypeLabel() {
            switch (type) {
                case TvProfile.TYPE_FIRE_TV: return "Fire TV";
                case TvProfile.TYPE_ROKU: return "Roku";
                case TvProfile.TYPE_SAMSUNG: return "Samsung";
                case TvProfile.TYPE_LG: return "LG webOS";
                default: return "Google TV";
            }
        }
    }

    public interface Listener {
        void onTvFound(FoundTv tv);
        void onError(String message);
    }

    private final NsdManager nsdManager;
    private final WifiManager wifiManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WifiManager.MulticastLock multicastLock;
    private NsdManager.DiscoveryListener discoveryListener;
    private final Map<String, FoundTv> foundByHost = new LinkedHashMap<>();
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private ExecutorService scanExec;

    public TvDiscovery(Context context) {
        this.nsdManager = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        this.wifiManager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    }

    public synchronized void start(Listener listener) {
        stop();
        foundByHost.clear();
        scanning.set(true);

        // 1. mDNS scan for Google TV / Android TV
        if (nsdManager != null) {
            try {
                if (wifiManager != null) {
                    multicastLock = wifiManager.createMulticastLock("bravia-remote-mdns");
                    multicastLock.setReferenceCounted(false);
                    multicastLock.acquire();
                }
            } catch (Exception ignored) {}

            discoveryListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) {}
                @Override public void onServiceFound(NsdServiceInfo serviceInfo) {
                    if (serviceInfo != null) resolveSafe(serviceInfo, listener);
                }
                @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}
                @Override public void onDiscoveryStopped(String serviceType) {}
                @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
                @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            };
            try {
                nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
            } catch (Exception ignored) {}
        }

        // 2. Fast parallel LAN port scan for Fire TV, Roku, Samsung, and Google TV
        String prefix = findLocalSubnetPrefix();
        if (prefix != null) {
            scanExec = Executors.newFixedThreadPool(24);
            for (int i = 1; i <= 254; i++) {
                final String ip = prefix + i;
                scanExec.execute(() -> {
                    if (!scanning.get()) return;
                    if (isPortOpen(ip, 6467, 750)) {
                        emit(new FoundTv("Google TV", ip, 6467, TvProfile.TYPE_ANDROID_TV), listener);
                    } else if (isPortOpen(ip, 8060, 750)) {
                        emit(new FoundTv("Roku TV", ip, 8060, TvProfile.TYPE_ROKU), listener);
                    } else if (isPortOpen(ip, 8002, 750) || isPortOpen(ip, 8001, 750)) {
                        emit(new FoundTv("Samsung TV", ip, 8002, TvProfile.TYPE_SAMSUNG), listener);
                    } else if (isPortOpen(ip, 3001, 750) || isPortOpen(ip, 3000, 750)) {
                        emit(new FoundTv("LG webOS TV", ip, 3001, TvProfile.TYPE_LG), listener);
                    } else if (isPortOpen(ip, 5555, 750)) {
                        emit(new FoundTv("Fire TV / ADB Device", ip, 5555, TvProfile.TYPE_FIRE_TV), listener);
                    }
                });
            }
        }
    }

    private void emit(FoundTv tv, Listener listener) {
        synchronized (this) {
            if (!scanning.get()) return;
            FoundTv existing = foundByHost.get(tv.host);
            if (existing != null) {
                // Keep richer mDNS name over generic port-scan name
                if (!"Google TV".equals(existing.name) || "Google TV".equals(tv.name)) return;
            }
            foundByHost.put(tv.host, tv);
        }
        mainHandler.post(() -> listener.onTvFound(tv));
    }

    private static boolean isPortOpen(String ip, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String findLocalSubnetPrefix() {
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName().toLowerCase();
                if (!name.startsWith("wlan") && !name.startsWith("eth") && !name.startsWith("ap")) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && ip.contains(".")) {
                            return ip.substring(0, ip.lastIndexOf('.') + 1);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    @SuppressWarnings("deprecation")
    private void resolveSafe(NsdServiceInfo serviceInfo, Listener listener) {
        try {
            nsdManager.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo info, int errorCode) {}
                @Override public void onServiceResolved(NsdServiceInfo info) {
                    InetAddress addr = info.getHost();
                    if (addr == null) return;
                    String host = addr.getHostAddress();
                    if (host == null || host.isEmpty()) return;
                    String name = info.getServiceName() == null ? host : info.getServiceName();
                    emit(new FoundTv(name, host, info.getPort(), TvProfile.TYPE_ANDROID_TV), listener);
                }
            });
        } catch (Exception ignored) {}
    }

    public synchronized void stop() {
        scanning.set(false);
        if (scanExec != null) {
            scanExec.shutdownNow();
            scanExec = null;
        }
        if (nsdManager != null && discoveryListener != null) {
            try { nsdManager.stopServiceDiscovery(discoveryListener); } catch (Exception ignored) {}
        }
        discoveryListener = null;
        if (multicastLock != null) {
            try { if (multicastLock.isHeld()) multicastLock.release(); } catch (Exception ignored) {}
            multicastLock = null;
        }
    }
}
