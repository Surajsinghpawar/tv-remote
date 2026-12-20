package com.bravia.remote.tv;

import android.content.Context;

import com.bravia.remote.proto.ProtoCodec;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * Official Android TV Remote Protocol v2 pairing client (Polo over TLS port 6467).
 */
public final class PairingClient {
    public static final int PAIRING_PORT = 6467;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 15000;

    private static final int STATUS_OK = 200;
    private static final int ENCODING_HEX = 3;
    private static final int ROLE_INPUT = 1;

    public interface Listener {
        void onPinRequired(String serverName);
        void onPaired(String serverName);
        void onError(String message);
    }

    private final Context appContext;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private volatile InputStream in;
    private volatile X509Certificate serverCert;
    private volatile String serverName = "";
    private volatile boolean closed = false;

    public PairingClient(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void startPairing(String host, String clientName, Listener listener) {
        executor.execute(() -> {
            try {
                closed = false;
                SSLContext sslContext = ClientIdentity.createSslContext(appContext);
                Socket raw = new Socket();
                raw.connect(new InetSocketAddress(host, PAIRING_PORT), CONNECT_TIMEOUT_MS);
                raw.setSoTimeout(READ_TIMEOUT_MS);

                SSLSocket ssl = (SSLSocket) sslContext.getSocketFactory().createSocket(raw, host, PAIRING_PORT, true);
                ssl.setUseClientMode(true);
                ssl.startHandshake();

                Certificate[] peers = ssl.getSession().getPeerCertificates();
                if (peers == null || peers.length == 0 || !(peers[0] instanceof X509Certificate)) {
                    throw new IOException("TV did not present an X.509 certificate");
                }

                this.socket = ssl;
                this.serverCert = (X509Certificate) peers[0];
                this.out = ssl.getOutputStream();
                this.in = ssl.getInputStream();

                // 1. PairingRequest
                ProtoCodec.Writer req = baseMessage().writeMessage(10,
                        new ProtoCodec.Writer()
                                .writeString(1, "atvremote")
                                .writeString(2, clientName));
                ProtoCodec.writeFramed(out, req.toByteArray());

                // Wait for PairingRequestAck -> send Options -> wait for Options -> send Configuration -> wait for ConfigurationAck
                while (!closed) {
                    byte[] frame = ProtoCodec.readFramed(in);
                    OuterMsg msg = parseOuter(frame);
                    if (msg.status != STATUS_OK) {
                        throw new IOException("Pairing rejected by TV (status " + msg.status + ")");
                    }
                    if (msg.hasPairingRequestAck) {
                        if (msg.serverName != null && !msg.serverName.isEmpty()) {
                            serverName = msg.serverName;
                        }
                        ProtoCodec.Writer encoding = new ProtoCodec.Writer()
                                .writeVarint(1, ENCODING_HEX)
                                .writeVarint(2, 6);
                        ProtoCodec.Writer options = baseMessage().writeMessage(20,
                                new ProtoCodec.Writer()
                                        .writeMessage(1, encoding)
                                        .writeVarint(3, ROLE_INPUT));
                        ProtoCodec.writeFramed(out, options.toByteArray());
                    } else if (msg.hasOptions) {
                        ProtoCodec.Writer encoding = new ProtoCodec.Writer()
                                .writeVarint(1, ENCODING_HEX)
                                .writeVarint(2, 6);
                        ProtoCodec.Writer cfg = baseMessage().writeMessage(30,
                                new ProtoCodec.Writer()
                                        .writeMessage(1, encoding)
                                        .writeVarint(2, ROLE_INPUT));
                        ProtoCodec.writeFramed(out, cfg.toByteArray());
                    } else if (msg.hasConfigurationAck) {
                        listener.onPinRequired(serverName);
                        return;
                    } else {
                        throw new IOException("Unexpected pairing step message from TV");
                    }
                }
            } catch (Exception e) {
                if (!closed) {
                    close();
                    listener.onError(friendlyError(e));
                }
            }
        });
    }

    public void submitPin(String rawPin, Listener listener) {
        executor.execute(() -> {
            try {
                if (socket == null || out == null || in == null || serverCert == null) {
                    throw new IOException("Pairing session expired — tap Pair again");
                }
                String pin = rawPin == null ? "" : rawPin.trim().replace(" ", "").toUpperCase(Locale.US);
                if (pin.length() != 6 || !pin.matches("[0-9A-F]{6}")) {
                    listener.onError("Enter the exact 6-character hex PIN shown on the TV");
                    return;
                }

                X509Certificate clientCert = ClientIdentity.getClientCertificate(appContext);
                byte[] pinSuffix = hexToBytes(pin.substring(2));
                int expectedFirstByte = Integer.parseInt(pin.substring(0, 2), 16);

                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                sha.update(ClientIdentity.getModulusBytes(clientCert));
                sha.update(ClientIdentity.getExponentBytes(clientCert));
                sha.update(ClientIdentity.getModulusBytes(serverCert));
                sha.update(ClientIdentity.getExponentBytes(serverCert));
                sha.update(pinSuffix);
                byte[] secret = sha.digest();

                if ((secret[0] & 0xFF) != expectedFirstByte) {
                    listener.onError("PIN doesn't match — double check the code on your TV screen");
                    return;
                }

                ProtoCodec.Writer secretMsg = baseMessage().writeMessage(40,
                        new ProtoCodec.Writer().writeBytes(1, secret));
                ProtoCodec.writeFramed(out, secretMsg.toByteArray());

                byte[] reply = ProtoCodec.readFramed(in);
                OuterMsg ack = parseOuter(reply);
                if (ack.status != STATUS_OK || !ack.hasSecretAck) {
                    throw new IOException("TV declined pairing secret (status " + ack.status + ")");
                }

                String name = serverName;
                close();
                listener.onPaired(name);
            } catch (Exception e) {
                if (!closed) {
                    close();
                    listener.onError(friendlyError(e));
                }
            }
        });
    }

    public void close() {
        closed = true;
        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {}
        socket = null;
        out = null;
        in = null;
    }

    public void shutdown() {
        close();
        executor.shutdownNow();
    }

    private static ProtoCodec.Writer baseMessage() {
        return new ProtoCodec.Writer()
                .writeVarint(1, 2)
                .writeVarint(2, STATUS_OK);
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return out;
    }

    private static String friendlyError(Exception e) {
        String msg = e.getMessage();
        if (msg == null || msg.isEmpty()) return e.getClass().getSimpleName();
        String low = msg.toLowerCase();
        if (low.contains("ehostunreach") || low.contains("enetunreach")) {
            return "TV unreachable — check it's ON & on same Wi-Fi (for Fire TV, switch TV Type to Fire TV instead of pairing on 6467)";
        }
        if (low.contains("econnrefused")) {
            return "Port 6467 closed — for Fire TV/Roku/Samsung, tap the TV name pill & add as that TV type";
        }
        return msg;
    }

    private static final class OuterMsg {
        int status = 0;
        boolean hasPairingRequestAck;
        String serverName;
        boolean hasOptions;
        boolean hasConfigurationAck;
        boolean hasSecretAck;
    }

    private static OuterMsg parseOuter(byte[] data) throws IOException {
        OuterMsg m = new OuterMsg();
        ProtoCodec.Reader r = new ProtoCodec.Reader(data);
        while (r.hasNext()) {
            int tag = r.readTag();
            int fn = ProtoCodec.Reader.fieldNumber(tag);
            int wt = ProtoCodec.Reader.wireType(tag);
            switch (fn) {
                case 2:
                    m.status = (int) r.readVarint();
                    break;
                case 11: {
                    m.hasPairingRequestAck = true;
                    ProtoCodec.Reader sub = r.readNested();
                    while (sub.hasNext()) {
                        int st = sub.readTag();
                        if (ProtoCodec.Reader.fieldNumber(st) == 1) {
                            m.serverName = sub.readString();
                        } else {
                            sub.skip(ProtoCodec.Reader.wireType(st));
                        }
                    }
                    break;
                }
                case 20:
                    m.hasOptions = true;
                    r.skip(wt);
                    break;
                case 31:
                    m.hasConfigurationAck = true;
                    r.skip(wt);
                    break;
                case 41:
                    m.hasSecretAck = true;
                    r.skip(wt);
                    break;
                default:
                    r.skip(wt);
                    break;
            }
        }
        return m;
    }
}
