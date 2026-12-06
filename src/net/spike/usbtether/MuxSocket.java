package net.spike.usbtether;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

final class MuxSocket extends Socket {
    private static final String TAG = "USBTETHER";
    private static final int MAX_PAYLOAD = 4096;

    private final UsbDeviceConnection conn;
    private final UsbEndpoint in;
    private final UsbEndpoint out;
    private final MuxInputStream input = new MuxInputStream();
    private final MuxOutputStream output = new MuxOutputStream();

    private int muxTx;
    private int muxRx;
    private int tcpSeq;
    private int tcpAck;
    private int soTimeout = 60000;
    private boolean closed;

    MuxSocket(UsbDeviceConnection conn, UsbEndpoint in, UsbEndpoint out) {
        this.conn = conn;
        this.in = in;
        this.out = out;
    }

    void connect() throws IOException {
        byte[] version = new byte[20];
        version[7] = 20;
        version[11] = 2;
        writeUsb(version);
        byte[] reply = readUsb(5000);
        if (reply.length < 20) throw new IOException("mux VERSION reply=" + reply.length);
        Log.i(TAG, "tls mux VERSION reply=" + reply.length);

        byte[] setup = new byte[17];
        MainActivity.putBE32(setup, 0, 2);
        MainActivity.putBE32(setup, 4, 17);
        MainActivity.putBE32(setup, 8, 0xfeedface);
        MainActivity.putBE16(setup, 12, 0);
        MainActivity.putBE16(setup, 14, 0xFFFF);
        setup[16] = 7;
        writeUsb(setup);

        int sport = 4;
        byte[] syn = new byte[36];
        MainActivity.putBE32(syn, 0, 6);
        MainActivity.putBE32(syn, 4, 36);
        MainActivity.putBE32(syn, 8, 0xfeedface);
        MainActivity.putBE16(syn, 12, 1);
        MainActivity.putBE16(syn, 14, 0xFFFF);
        MainActivity.putBE16(syn, 16, sport);
        MainActivity.putBE16(syn, 18, 62078);
        syn[28] = 0x50;
        syn[29] = 0x02;
        MainActivity.putBE16(syn, 30, 512);
        writeUsb(syn);

        reply = readUsb(5000);
        if (reply.length < 36 || (reply[29] & 0x12) != 0x12) {
            throw new IOException("mux SYN-ACK failed n=" + reply.length);
        }
        muxTx = 2;
        muxRx = MainActivity.BE16(reply, 14);
        tcpSeq = 1;
        tcpAck = 1;
        sendSegment(null, 0, 0);
        Log.i(TAG, "tls mux connected sport=" + sport);
    }

    @Override
    public InputStream getInputStream() {
        return input;
    }

    @Override
    public OutputStream getOutputStream() {
        return output;
    }

    @Override
    public synchronized void setSoTimeout(int timeout) {
        soTimeout = timeout;
    }

    @Override
    public synchronized int getSoTimeout() {
        return soTimeout;
    }

    @Override
    public boolean isConnected() {
        return true;
    }

    @Override
    public boolean isBound() {
        return true;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        closed = true;
    }

    private void writeUsb(byte[] data) throws IOException {
        int n = conn.bulkTransfer(out, data, data.length, 5000);
        if (n != data.length) throw new IOException("mux USB write " + n + "/" + data.length);
    }

    private byte[] readUsb(int timeout) throws IOException {
        byte[] buf = new byte[16384];
        long end = System.currentTimeMillis() + timeout;
        while (System.currentTimeMillis() < end) {
            int n = conn.bulkTransfer(in, buf, buf.length, Math.min(1000, timeout));
            if (n > 0) {
                byte[] result = new byte[n];
                System.arraycopy(buf, 0, result, 0, n);
                return result;
            }
        }
        throw new SocketTimeoutException("mux USB read timeout");
    }

    private synchronized void sendSegment(byte[] payload, int offset, int length) throws IOException {
        int total = 36 + length;
        byte[] packet = new byte[total];
        MainActivity.putBE32(packet, 0, 6);
        MainActivity.putBE32(packet, 4, total);
        MainActivity.putBE32(packet, 8, 0xfeedface);
        MainActivity.putBE16(packet, 12, muxTx++);
        MainActivity.putBE16(packet, 14, muxRx);
        MainActivity.putBE16(packet, 16, 4);
        MainActivity.putBE16(packet, 18, 62078);
        MainActivity.putBE32(packet, 20, tcpSeq);
        MainActivity.putBE32(packet, 24, tcpAck);
        packet[28] = 0x50;
        packet[29] = 0x10;
        MainActivity.putBE16(packet, 30, 512);
        if (length > 0) System.arraycopy(payload, offset, packet, 36, length);
        writeUsb(packet);
        tcpSeq += length;
    }

    private final class MuxOutputStream extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b});
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int chunk = Math.min(len, MAX_PAYLOAD);
                sendSegment(b, off, chunk);
                off += chunk;
                len -= chunk;
            }
        }
    }

    private final class MuxInputStream extends InputStream {
        private byte[] payload;
        private int position;

        @Override
        public int available() {
            return payload == null ? 0 : payload.length - position;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (available() == 0 && !fill()) return -1;
            int n = Math.min(len, available());
            System.arraycopy(payload, position, b, off, n);
            position += n;
            return n;
        }

        private boolean fill() throws IOException {
            long end = System.currentTimeMillis() + soTimeout;
            while (System.currentTimeMillis() < end) {
                byte[] frame;
                try {
                    frame = readUsb(Math.max(1, (int) Math.min(1000, end - System.currentTimeMillis())));
                } catch (SocketTimeoutException e) {
                    continue;
                }
                if (frame.length < 36) continue;
                int flags = frame[29] & 0xFF;
                int size = MainActivity.BE32(frame, 4) - 36;
                if ((flags & 0x04) != 0) {
                    String reason = size > 0 && frame.length >= 36 + size
                            ? new String(frame, 36, size, StandardCharsets.UTF_8) : "";
                    throw new IOException("mux RST " + reason);
                }
                if (size <= 0) continue;
                if (size > frame.length - 36) throw new IOException("short mux payload " + size);
                int sequence = MainActivity.BE32(frame, 20);
                payload = new byte[size];
                System.arraycopy(frame, 36, payload, 0, size);
                position = 0;
                tcpAck = sequence + size;
                sendSegment(null, 0, 0);
                return true;
            }
            throw new SocketTimeoutException("mux stream read timeout");
        }
    }
}
