package com.bravia.remote.proto;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Minimal zero-dependency protobuf wire-format encoder/decoder
 * plus varint length-delimited framing used by Android TV Remote v2.
 */
public final class ProtoCodec {
    public static final int WIRE_VARINT = 0;
    public static final int WIRE_64BIT = 1;
    public static final int WIRE_LENGTH_DELIMITED = 2;
    public static final int WIRE_32BIT = 5;

    private ProtoCodec() {}

    public static void writeFramed(OutputStream out, byte[] payload) throws IOException {
        writeRawVarint(out, payload.length);
        out.write(payload);
        out.flush();
    }

    public static byte[] readFramed(InputStream in) throws IOException {
        int len = (int) readRawVarint(in);
        if (len < 0 || len > 4 * 1024 * 1024) {
            throw new IOException("Invalid protobuf frame length: " + len);
        }
        byte[] buf = new byte[len];
        int offset = 0;
        while (offset < len) {
            int n = in.read(buf, offset, len - offset);
            if (n < 0) {
                throw new EOFException("Connection closed mid-frame");
            }
            offset += n;
        }
        return buf;
    }

    private static void writeRawVarint(OutputStream out, long value) throws IOException {
        long v = value;
        while (true) {
            if ((v & ~0x7FL) == 0) {
                out.write((int) v);
                return;
            }
            out.write(((int) v & 0x7F) | 0x80);
            v >>>= 7;
        }
    }

    private static long readRawVarint(InputStream in) throws IOException {
        int shift = 0;
        long result = 0;
        while (shift < 64) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("Stream closed");
            }
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
        throw new IOException("Malformed varint");
    }

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        public Writer writeVarint(int fieldNumber, long value) {
            writeTag(fieldNumber, WIRE_VARINT);
            writeRawVarintUnchecked(value);
            return this;
        }

        public Writer writeVarintIfNonZero(int fieldNumber, long value) {
            if (value != 0) writeVarint(fieldNumber, value);
            return this;
        }

        public Writer writeBool(int fieldNumber, boolean value) {
            return writeVarint(fieldNumber, value ? 1L : 0L);
        }

        public Writer writeString(int fieldNumber, String value) {
            if (value == null) return this;
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            return writeBytes(fieldNumber, bytes);
        }

        public Writer writeBytes(int fieldNumber, byte[] value) {
            if (value == null) return this;
            writeTag(fieldNumber, WIRE_LENGTH_DELIMITED);
            writeRawVarintUnchecked(value.length);
            out.write(value, 0, value.length);
            return this;
        }

        public Writer writeMessage(int fieldNumber, Writer nested) {
            if (nested == null) return this;
            return writeBytes(fieldNumber, nested.toByteArray());
        }

        private void writeTag(int fieldNumber, int wireType) {
            writeRawVarintUnchecked(((long) fieldNumber << 3) | wireType);
        }

        private void writeRawVarintUnchecked(long value) {
            long v = value;
            while (true) {
                if ((v & ~0x7FL) == 0) {
                    out.write((int) v);
                    return;
                }
                out.write(((int) v & 0x7F) | 0x80);
                v >>>= 7;
            }
        }

        public byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    public static final class Reader {
        private final byte[] buf;
        private int pos;
        private final int limit;

        public Reader(byte[] buf) {
            this(buf, 0, buf.length);
        }

        public Reader(byte[] buf, int offset, int length) {
            this.buf = buf;
            this.pos = offset;
            this.limit = offset + length;
        }

        public boolean hasNext() {
            return pos < limit;
        }

        public int readTag() throws IOException {
            if (pos >= limit) return 0;
            return (int) readVarint();
        }

        public static int fieldNumber(int tag) {
            return tag >>> 3;
        }

        public static int wireType(int tag) {
            return tag & 0x07;
        }

        public long readVarint() throws IOException {
            int shift = 0;
            long result = 0;
            while (shift < 64) {
                if (pos >= limit) {
                    throw new EOFException("Truncated varint");
                }
                int b = buf[pos++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
            throw new IOException("Malformed varint");
        }

        public byte[] readBytes() throws IOException {
            int len = (int) readVarint();
            if (len < 0 || pos + len > limit) {
                throw new IOException("Truncated length-delimited field: " + len);
            }
            byte[] slice = Arrays.copyOfRange(buf, pos, pos + len);
            pos += len;
            return slice;
        }

        public String readString() throws IOException {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        public Reader readNested() throws IOException {
            byte[] bytes = readBytes();
            return new Reader(bytes);
        }

        public void skip(int wireType) throws IOException {
            switch (wireType) {
                case WIRE_VARINT:
                    readVarint();
                    break;
                case WIRE_64BIT:
                    if (pos + 8 > limit) throw new EOFException("Truncated 64-bit field");
                    pos += 8;
                    break;
                case WIRE_LENGTH_DELIMITED:
                    int len = (int) readVarint();
                    if (len < 0 || pos + len > limit) throw new EOFException("Truncated bytes field");
                    pos += len;
                    break;
                case WIRE_32BIT:
                    if (pos + 4 > limit) throw new EOFException("Truncated 32-bit field");
                    pos += 4;
                    break;
                default:
                    throw new IOException("Unsupported wire type: " + wireType);
            }
        }
    }
}
