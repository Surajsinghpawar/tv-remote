package com.bravia.remote.adb;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-Java ADB over TCP (port 5555) client with multiplexed streams and native
 * ADB SYNC binary protocol (fast SEND / RECV for File Manager, APK/APKS/XAPK/APKM,
 * Screenshot, TV Recording, App Export, DNS, Screensaver, Power, and Shell).
 */
public final class AdbClient {
    public static final int DEFAULT_PORT = 5555;

    private static final int CMD_CNXN = 0x4e584e43;
    private static final int CMD_AUTH = 0x48545541;
    private static final int CMD_OPEN = 0x4e45504f;
    private static final int CMD_OKAY = 0x59414b4f;
    private static final int CMD_CLSE = 0x45534c43;
    private static final int CMD_WRTE = 0x45545257;

    private static final int AUTH_TYPE_TOKEN = 1;
    private static final int AUTH_TYPE_SIGNATURE = 2;
    private static final int AUTH_TYPE_RSAPUBLICKEY = 3;

    private static final int ADB_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 256 * 1024;
    private static final int SYNC_CHUNK = 60 * 1024;

    public interface ProgressListener {
        void onProgress(long transferred, long total);
    }

    public interface AuthPromptListener {
        void onAwaitingTvApproval();
    }

    private static final class AdbMsg {
        final int cmd, arg0, arg1;
        final byte[] data;

        AdbMsg(int cmd, int arg0, int arg1, byte[] data) {
            this.cmd = cmd;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.data = data == null ? new byte[0] : data;
        }
    }

    public static final class Stream {
        final int localId;
        volatile int remoteId = 0;
        final BlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>();
        final BlockingQueue<Integer> okayQueue = new LinkedBlockingQueue<>();
        public volatile boolean closed = false;
        private final AdbClient client;
        private byte[] pending = new byte[0];
        private int pendingPos = 0;

        Stream(AdbClient client, int localId) {
            this.client = client;
            this.localId = localId;
        }

        public void write(byte[] data) throws IOException, InterruptedException {
            if (closed) throw new IOException("ADB stream closed");
            int off = 0;
            while (off < data.length) {
                Integer ok = okayQueue.poll(30, TimeUnit.SECONDS);
                if (ok == null) throw new IOException("ADB write flow-control timeout");
                if (closed) throw new IOException("ADB stream closed");
                int chunk = Math.min(client.peerMaxData - 64, Math.min(60 * 1024, data.length - off));
                if (chunk <= 0) chunk = 4096;
                byte[] slice = new byte[chunk];
                System.arraycopy(data, off, slice, 0, chunk);
                client.sendPacket(CMD_WRTE, localId, remoteId, slice);
                off += chunk;
            }
        }

        public byte[] readExact(int len, long timeoutMs) throws IOException, InterruptedException {
            byte[] out = new byte[len];
            int got = 0;
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (got < len) {
                if (pendingPos < pending.length) {
                    int n = Math.min(len - got, pending.length - pendingPos);
                    System.arraycopy(pending, pendingPos, out, got, n);
                    pendingPos += n;
                    got += n;
                } else {
                    long rem = deadline - System.currentTimeMillis();
                    if (rem <= 0) throw new IOException("ADB read timeout");
                    byte[] chunk = incoming.poll(rem, TimeUnit.MILLISECONDS);
                    if (chunk == null) throw new IOException("ADB read timeout");
                    if (chunk.length == 0) throw new EOFException("ADB stream closed");
                    pending = chunk;
                    pendingPos = 0;
                }
            }
            return out;
        }

        public byte[] readAll(long timeoutMs) throws IOException, InterruptedException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (pendingPos < pending.length) {
                bos.write(pending, pendingPos, pending.length - pendingPos);
                pendingPos = pending.length;
            }
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0) break;
                byte[] chunk = incoming.poll(rem, TimeUnit.MILLISECONDS);
                if (chunk == null) break;
                if (chunk.length == 0) break;
                bos.write(chunk);
            }
            return bos.toByteArray();
        }

        public void close() {
            if (!closed) {
                closed = true;
                incoming.offer(new byte[0]);
                okayQueue.offer(-1);
                client.streams.remove(localId);
                try {
                    if (remoteId != 0) {
                        client.sendPacket(CMD_CLSE, localId, remoteId, null);
                    }
                } catch (Exception ignored) {}
            }
        }
    }

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private final Object writeLock = new Object();
    private final AtomicInteger nextLocalId = new AtomicInteger(1);
    private final ConcurrentHashMap<Integer, Stream> streams = new ConcurrentHashMap<>();
    private volatile boolean connected = false;
    private volatile int peerMaxData = 64 * 1024;
    private volatile String deviceBanner = "";
    private Thread readerThread;

    public boolean isConnected() {
        return connected && socket != null && !socket.isClosed();
    }

    public String getDeviceBanner() {
        return deviceBanner;
    }

    public void connect(String host, int port, AdbKey key, AuthPromptListener authListener) throws Exception {
        close();
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host.trim(), port), 5000);
        s.setTcpNoDelay(true);
        s.setSoTimeout(45000); // allow time for user to tap Allow on TV
        this.socket = s;
        this.in = s.getInputStream();
        this.out = s.getOutputStream();

        byte[] banner = "host::features=shell_v2,cmd\0".getBytes(StandardCharsets.UTF_8);
        sendPacket(CMD_CNXN, ADB_VERSION, MAX_PAYLOAD, banner);

        boolean triedSignature = false;
        boolean sentPublicKey = false;

        while (true) {
            AdbMsg msg = readPacket();
            if (msg.cmd == CMD_AUTH && msg.arg0 == AUTH_TYPE_TOKEN) {
                if (!triedSignature) {
                    triedSignature = true;
                    byte[] sig = key.signToken(msg.data);
                    sendPacket(CMD_AUTH, AUTH_TYPE_SIGNATURE, 0, sig);
                } else if (!sentPublicKey) {
                    sentPublicKey = true;
                    if (authListener != null) authListener.onAwaitingTvApproval();
                    sendPacket(CMD_AUTH, AUTH_TYPE_RSAPUBLICKEY, 0, key.getPublicKeyPayload());
                } else {
                    throw new IOException("TV declined ADB authorization");
                }
            } else if (msg.cmd == CMD_CNXN) {
                this.peerMaxData = Math.max(4096, Math.min(msg.arg1, MAX_PAYLOAD));
                this.deviceBanner = new String(msg.data, StandardCharsets.UTF_8);
                this.connected = true;
                s.setSoTimeout(0);
                startReader();
                return;
            } else {
                throw new IOException("Unexpected ADB handshake command: 0x" + Integer.toHexString(msg.cmd));
            }
        }
    }

    private void startReader() {
        readerThread = new Thread(() -> {
            try {
                while (connected) {
                    AdbMsg msg = readPacket();
                    Stream st = streams.get(msg.arg1);
                    if (msg.cmd == CMD_OKAY) {
                        if (st != null) {
                            if (st.remoteId == 0) st.remoteId = msg.arg0;
                            st.okayQueue.offer(msg.arg0);
                        }
                    } else if (msg.cmd == CMD_WRTE) {
                        if (st != null) {
                            if (st.remoteId == 0) st.remoteId = msg.arg0;
                            st.incoming.offer(msg.data);
                            sendPacket(CMD_OKAY, st.localId, st.remoteId, null);
                        }
                    } else if (msg.cmd == CMD_CLSE) {
                        if (st != null) {
                            st.closed = true;
                            st.incoming.offer(new byte[0]);
                            st.okayQueue.offer(-1);
                            streams.remove(st.localId);
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                close();
            }
        }, "bravia-adb-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    public Stream openStream(String destination) throws IOException, InterruptedException {
        if (!isConnected()) throw new IOException("ADB not connected");
        int localId = nextLocalId.getAndIncrement();
        Stream st = new Stream(this, localId);
        streams.put(localId, st);
        byte[] dest = (destination + "\0").getBytes(StandardCharsets.UTF_8);
        sendPacket(CMD_OPEN, localId, 0, dest);
        Integer ok = st.okayQueue.poll(10, TimeUnit.SECONDS);
        if (ok == null || ok < 0) {
            streams.remove(localId);
            throw new IOException("Failed to open ADB stream: " + destination);
        }
        // Re-offer one OKAY credit so the first write() proceeds immediately
        st.okayQueue.offer(ok);
        return st;
    }

    public String shell(String command) throws IOException, InterruptedException {
        return shell(command, 25000);
    }

    public String shell(String command, long timeoutMs) throws IOException, InterruptedException {
        Stream st = openStream("shell:" + command);
        try {
            byte[] data = st.readAll(timeoutMs);
            return new String(data, StandardCharsets.UTF_8);
        } finally {
            st.close();
        }
    }

    public byte[] execRaw(String command, long timeoutMs) throws IOException, InterruptedException {
        Stream st = openStream("exec:" + command);
        try {
            return st.readAll(timeoutMs);
        } finally {
            st.close();
        }
    }

    /**
     * Streams a local InputStream straight onto the TV via ADB SYNC SEND protocol.
     */
    public void pushFile(InputStream src, long totalSize, String remotePath, int unixMode,
                         ProgressListener progress) throws IOException, InterruptedException {
        Stream st = openStream("sync:");
        try {
            byte[] spec = (remotePath + "," + unixMode).getBytes(StandardCharsets.UTF_8);
            ByteBuffer sendHdr = ByteBuffer.allocate(8 + spec.length).order(ByteOrder.LITTLE_ENDIAN);
            sendHdr.put("SEND".getBytes(StandardCharsets.US_ASCII));
            sendHdr.putInt(spec.length);
            sendHdr.put(spec);
            st.write(sendHdr.array());

            byte[] buf = new byte[SYNC_CHUNK];
            long sent = 0;
            int n;
            while ((n = src.read(buf)) >= 0) {
                if (n == 0) continue;
                ByteBuffer dataHdr = ByteBuffer.allocate(8 + n).order(ByteOrder.LITTLE_ENDIAN);
                dataHdr.put("DATA".getBytes(StandardCharsets.US_ASCII));
                dataHdr.putInt(n);
                dataHdr.put(buf, 0, n);
                st.write(dataHdr.array());
                sent += n;
                if (progress != null) progress.onProgress(sent, totalSize);
            }

            int mtime = (int) (System.currentTimeMillis() / 1000L);
            ByteBuffer done = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            done.put("DONE".getBytes(StandardCharsets.US_ASCII));
            done.putInt(mtime);
            st.write(done.array());

            byte[] replyHdr = st.readExact(8, 30000);
            String tag = new String(replyHdr, 0, 4, StandardCharsets.US_ASCII);
            int msgLen = ByteBuffer.wrap(replyHdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if ("FAIL".equals(tag)) {
                byte[] errBytes = msgLen > 0 ? st.readExact(msgLen, 5000) : new byte[0];
                throw new IOException("Upload failed: " + new String(errBytes, StandardCharsets.UTF_8));
            }
            if (!"OKAY".equals(tag)) {
                throw new IOException("Unexpected SYNC reply: " + tag);
            }

            try {
                ByteBuffer quit = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                quit.put("QUIT".getBytes(StandardCharsets.US_ASCII)).putInt(0);
                st.write(quit.array());
            } catch (Exception ignored) {}
        } finally {
            st.close();
        }
    }

    /**
     * Pulls a remote TV file straight into an OutputStream via ADB SYNC RECV protocol.
     */
    public long pullFile(String remotePath, OutputStream dst, ProgressListener progress)
            throws IOException, InterruptedException {
        Stream st = openStream("sync:");
        try {
            byte[] pathBytes = remotePath.getBytes(StandardCharsets.UTF_8);
            ByteBuffer recvHdr = ByteBuffer.allocate(8 + pathBytes.length).order(ByteOrder.LITTLE_ENDIAN);
            recvHdr.put("RECV".getBytes(StandardCharsets.US_ASCII));
            recvHdr.putInt(pathBytes.length);
            recvHdr.put(pathBytes);
            st.write(recvHdr.array());

            long total = 0;
            while (true) {
                byte[] hdr = st.readExact(8, 30000);
                String tag = new String(hdr, 0, 4, StandardCharsets.US_ASCII);
                int len = ByteBuffer.wrap(hdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if ("DATA".equals(tag)) {
                    byte[] chunk = st.readExact(len, 30000);
                    dst.write(chunk);
                    total += len;
                    if (progress != null) progress.onProgress(total, -1);
                } else if ("DONE".equals(tag)) {
                    dst.flush();
                    break;
                } else if ("FAIL".equals(tag)) {
                    byte[] err = len > 0 ? st.readExact(len, 5000) : new byte[0];
                    throw new IOException("Download failed: " + new String(err, StandardCharsets.UTF_8));
                } else {
                    throw new IOException("Unexpected SYNC reply: " + tag);
                }
            }
            try {
                ByteBuffer quit = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                quit.put("QUIT".getBytes(StandardCharsets.US_ASCII)).putInt(0);
                st.write(quit.array());
            } catch (Exception ignored) {}
            return total;
        } finally {
            st.close();
        }
    }

    public void close() {
        connected = false;
        for (Stream st : streams.values()) {
            st.closed = true;
            st.incoming.offer(new byte[0]);
            st.okayQueue.offer(-1);
        }
        streams.clear();
        Socket s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private void sendPacket(int cmd, int arg0, int arg1, byte[] data) throws IOException {
        byte[] payload = data == null ? new byte[0] : data;
        int sum = 0;
        for (byte b : payload) sum += (b & 0xFF);

        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(payload.length);
        hdr.putInt(sum);
        hdr.putInt(cmd ^ 0xFFFFFFFF);

        synchronized (writeLock) {
            OutputStream o = this.out;
            if (o == null) throw new IOException("ADB socket closed");
            o.write(hdr.array());
            if (payload.length > 0) o.write(payload);
            o.flush();
        }
    }

    private AdbMsg readPacket() throws IOException {
        byte[] hdr = readFully(24);
        ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = bb.getInt();
        int arg0 = bb.getInt();
        int arg1 = bb.getInt();
        int len = bb.getInt();
        bb.getInt(); // checksum
        bb.getInt(); // magic
        if (len < 0 || len > 1024 * 1024) {
            throw new IOException("Invalid ADB payload size: " + len);
        }
        byte[] data = len > 0 ? readFully(len) : new byte[0];
        return new AdbMsg(cmd, arg0, arg1, data);
    }

    private byte[] readFully(int len) throws IOException {
        InputStream stream = this.in;
        if (stream == null) throw new EOFException("ADB input closed");
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = stream.read(buf, off, len - off);
            if (n < 0) throw new EOFException("ADB connection closed");
            off += n;
        }
        return buf;
    }
}
