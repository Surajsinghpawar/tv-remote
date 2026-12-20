package com.bravia.remote.tv;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sends UDP Wake-on-LAN magic packets to wake the Sony BRAVIA TV from deep standby.
 */
public final class WakeOnLan {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    public interface Callback {
        void onComplete(boolean success, String message);
    }

    private WakeOnLan() {}

    public static void sendAsync(String macAddress, String tvHost, Callback callback) {
        EXEC.execute(() -> {
            try {
                byte[] mac = parseMac(macAddress);
                byte[] packet = new byte[6 + 16 * mac.length];
                for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
                for (int i = 6; i < packet.length; i += mac.length) {
                    System.arraycopy(mac, 0, packet, i, mac.length);
                }

                String[] targets = buildTargets(tvHost);
                int[] ports = new int[]{9, 7};
                try (DatagramSocket socket = new DatagramSocket()) {
                    socket.setBroadcast(true);
                    for (String target : targets) {
                        if (target == null || target.isEmpty()) continue;
                        try {
                            InetAddress addr = InetAddress.getByName(target);
                            for (int port : ports) {
                                socket.send(new DatagramPacket(packet, packet.length, addr, port));
                            }
                        } catch (Exception ignored) {}
                    }
                }
                if (callback != null) callback.onComplete(true, "Wake packet sent to " + macAddress);
            } catch (Exception e) {
                if (callback != null) callback.onComplete(false, e.getMessage());
            }
        });
    }

    private static String[] buildTargets(String tvHost) {
        String subnetBroadcast = "";
        if (tvHost != null && tvHost.matches("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")) {
            int lastDot = tvHost.lastIndexOf('.');
            subnetBroadcast = tvHost.substring(0, lastDot + 1) + "255";
        }
        return new String[]{"255.255.255.255", subnetBroadcast, tvHost};
    }

    private static byte[] parseMac(String raw) {
        if (raw == null) throw new IllegalArgumentException("MAC address is empty");
        String cleaned = raw.trim().replace("-", ":").toUpperCase(Locale.US);
        String[] parts = cleaned.split(":");
        if (parts.length != 6) {
            throw new IllegalArgumentException("Invalid MAC format (expected AA:BB:CC:DD:EE:FF)");
        }
        byte[] bytes = new byte[6];
        for (int i = 0; i < 6; i++) {
            bytes[i] = (byte) Integer.parseInt(parts[i], 16);
        }
        return bytes;
    }
}
