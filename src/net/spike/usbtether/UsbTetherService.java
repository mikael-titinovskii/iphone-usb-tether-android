package net.spike.usbtether;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLSocket;

public class UsbTetherService extends VpnService {
    static final String ACTION_STATUS = "net.spike.usbtether.VPN_STATUS";
    static final String ACTION_SUSTAINED = "net.spike.usbtether.SUSTAINED";
    static final String EXTRA_STATUS = "status";
    private static final String TAG = "USBTETHER";
    private static final int NOTIFICATION_ID = 7;

    private final AtomicReference<byte[]> gatewayMac = new AtomicReference<>();
    private final Object txLock = new Object();
    private volatile boolean running;
    private volatile int expectedIcmpSequence = -1;
    private boolean sustainedOnly;
    private Thread worker;
    private Thread rxWorker;
    private UsbDeviceConnection conn;
    private UsbInterface eth;
    private UsbInterface mux;
    private UsbEndpoint ethIn;
    private UsbEndpoint ethOut;
    private MuxSocket muxSocket;
    private SSLSocket tls;
    private ParcelFileDescriptor tun;
    private FileOutputStream tunOut;
    private CountDownLatch firstRx;
    private CountDownLatch arpReply;
    private CountDownLatch manualIcmpReply;
    private byte[] hostMac;
    private long txPackets;
    private long rxPackets;
    private int publicTxPackets;
    private int publicRxPackets;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        sustainedOnly = intent != null && ACTION_SUSTAINED.equals(intent.getAction());
        startForeground(NOTIFICATION_ID, notification("Connecting iPhone USB…"));
        if (worker == null || !worker.isAlive()) {
            worker = new Thread(this::runTether, "usb-tether");
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopTether();
        super.onDestroy();
    }

    @Override
    public void onRevoke() {
        stopTether();
        super.onRevoke();
    }

    private void runTether() {
        notifyStatus("Connecting iPhone USB…");
        try {
            setupUsb();
            if (sustainedOnly) {
                runSustainedIcmp();
                return;
            }
            establishTun();
            manualIcmpReply = new CountDownLatch(1);
            byte[] icmp = MainActivity.buildIcmp(hostMac, gatewayMac.get());
            int icmpWritten = writeEth(icmp, 3000);
            if (icmpWritten != icmp.length) throw new IllegalStateException("post-TUN manual ICMP write=" + icmpWritten);
            Log.i(TAG, "VPN post-TUN manual ICMP reply=" + manualIcmpReply.await(3, TimeUnit.SECONDS));
            Thread.sleep(250);
            notifyStatus("iPhone USB VPN connected");
            pumpOutbound();
        } catch (Exception e) {
            Log.e(TAG, "VPN worker failed", e);
            notifyStatus("VPN error: " + e.getMessage());
        } finally {
            stopTether();
            notifyStatus("VPN stopped");
            stopSelf();
        }
    }

    private void setupUsb() throws Exception {
        UsbManager usb = (UsbManager) getSystemService(USB_SERVICE);
        UsbDevice device = null;
        for (UsbDevice candidate : usb.getDeviceList().values()) {
            if (candidate.getVendorId() == 0x05AC && candidate.getProductId() == 0x12A8) {
                device = candidate;
                break;
            }
        }
        if (device == null) throw new IllegalStateException("iPhone not attached");
        if (!usb.hasPermission(device)) throw new SecurityException("USB permission not granted");
        conn = usb.openDevice(device);
        if (conn == null) throw new IllegalStateException("openDevice failed");

        UsbConfiguration config = null;
        for (int i = 0; i < device.getConfigurationCount(); i++) {
            UsbConfiguration candidate = device.getConfiguration(i);
            for (int j = 0; j < candidate.getInterfaceCount(); j++) {
                UsbInterface iface = candidate.getInterface(j);
                if (iface.getInterfaceClass() == 255 && iface.getInterfaceSubclass() == 253
                        && iface.getAlternateSetting() == 1) {
                    config = candidate;
                    eth = iface;
                    break;
                }
            }
        }
        if (config == null) throw new IllegalStateException("AppleUSBEthernet not found");
        if (!conn.setConfiguration(config)) throw new IllegalStateException("setConfiguration failed");
        if (!conn.claimInterface(eth, true) || !conn.setInterface(eth)) {
            throw new IllegalStateException("claim AppleUSBEthernet failed");
        }
        for (int i = 0; i < config.getInterfaceCount(); i++) {
            UsbInterface iface = config.getInterface(i);
            if (iface.getInterfaceClass() == 255 && iface.getInterfaceSubclass() == 254) mux = iface;
        }
        if (mux == null || !conn.claimInterface(mux, true)) {
            throw new IllegalStateException("claim USB mux failed");
        }

        UsbEndpoint muxIn = null;
        UsbEndpoint muxOut = null;
        for (int i = 0; i < mux.getEndpointCount(); i++) {
            UsbEndpoint endpoint = mux.getEndpoint(i);
            if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) muxIn = endpoint;
                else muxOut = endpoint;
            }
        }
        if (muxIn == null || muxOut == null) throw new IllegalStateException("mux endpoints missing");
        muxSocket = new MuxSocket(conn, muxIn, muxOut);
        muxSocket.connect();
        startSession();

        for (int i = 0; i < eth.getEndpointCount(); i++) {
            UsbEndpoint endpoint = eth.getEndpoint(i);
            if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) ethIn = endpoint;
                else ethOut = endpoint;
            }
        }
        if (ethIn == null || ethOut == null) throw new IllegalStateException("Ethernet endpoints missing");
        if (!conn.setInterface(eth)) throw new IllegalStateException("setInterface failed");
        hostMac = readHostMac();
        Log.i(TAG, "VPN host MAC=" + MainActivity.hex(hostMac, 0, hostMac.length));

        firstRx = new CountDownLatch(1);
        arpReply = new CountDownLatch(1);
        manualIcmpReply = new CountDownLatch(1);
        running = true;
        rxWorker = new Thread(this::pumpInbound, "usb-ethernet-rx");
        rxWorker.start();
        if (!firstRx.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("no initial Ethernet RX");

        byte[] carrier = new byte[0x40];
        int carrierLength = conn.controlTransfer(0xC0, 0x45, 0, 2, carrier, carrier.length, 2000);
        Log.i(TAG, "VPN carrier=" + MainActivity.hex(carrier, 0, Math.max(0, carrierLength)));
        byte[] arp = MainActivity.buildArp(hostMac);
        int written = writeEth(arp, 3000);
        if (written != arp.length) throw new IllegalStateException("ARP write failed=" + written);
        if (!arpReply.await(3, TimeUnit.SECONDS) || gatewayMac.get() == null) {
            throw new IllegalStateException("gateway ARP failed");
        }
        Log.i(TAG, "VPN gateway MAC=" + MainActivity.hex(gatewayMac.get(), 0, 6));

        expectedIcmpSequence = 1;
        byte[] icmp = MainActivity.buildIcmp(hostMac, gatewayMac.get(), expectedIcmpSequence);
        int icmpWritten = writeEth(icmp, 3000);
        if (icmpWritten != icmp.length) throw new IllegalStateException("manual ICMP write=" + icmpWritten);
        if (!manualIcmpReply.await(3, TimeUnit.SECONDS)) {
            throw new IllegalStateException("manual ICMP timeout before TUN");
        }
        Log.i(TAG, "VPN manual ICMP succeeded before TUN");
    }

    private void runSustainedIcmp() throws Exception {
        notifyStatus("Sustained ICMP test");
        int received = 0;
        for (int sequence = 1; sequence <= 50 && running; sequence++) {
            expectedIcmpSequence = sequence;
            manualIcmpReply = new CountDownLatch(1);
            byte[] icmp = MainActivity.buildIcmp(hostMac, gatewayMac.get(), sequence);
            int written = writeEth(icmp, 1000);
            boolean reply = written == icmp.length
                    && manualIcmpReply.await(1, TimeUnit.SECONDS);
            if (reply) received++;
            Log.i(TAG, "VPN sustained seq=" + sequence + " write=" + written
                    + " reply=" + reply + " total=" + received);
            Thread.sleep(150);
        }
        Log.i(TAG, "VPN sustained done replies=" + received + "/50");
    }

    private void startSession() throws Exception {
        String start = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict>"
                + "<key>Label</key><string>usbtether</string>"
                + "<key>Request</key><string>StartSession</string>"
                + "<key>HostID</key><string>" + ApplePairRecord.HOST_ID + "</string>"
                + "<key>SystemBUID</key><string>" + ApplePairRecord.SYSTEM_BUID + "</string>"
                + "</dict></plist>";
        MainActivity.writePlist(muxSocket.getOutputStream(), start);
        String session = MainActivity.readPlist(muxSocket.getInputStream());
        if (session == null || session.contains("<key>Error</key>")) {
            throw new IllegalStateException("StartSession failed=" + session);
        }
        tls = TlsSupport.createSocket(muxSocket);
        tls.setSoTimeout(15000);
        tls.startHandshake();
        Log.i(TAG, "VPN TLS=" + tls.getSession().getProtocol()
                + " " + tls.getSession().getCipherSuite());

        String query = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict>"
                + "<key>Label</key><string>usbtether</string>"
                + "<key>Request</key><string>GetValue</string>"
                + "<key>Key</key><string>ProductVersion</string>"
                + "</dict></plist>";
        MainActivity.writePlist(tls.getOutputStream(), query);
        String response = MainActivity.readPlist(tls.getInputStream());
        if (response == null || !response.contains("<key>Value</key>")) {
            throw new IllegalStateException("encrypted GetValue failed");
        }
    }

    private byte[] readHostMac() throws Exception {
        byte[] buffer = new byte[0x40];
        int length = conn.controlTransfer(0xC0, 0x00, 0, 2, buffer, buffer.length, 2000);
        if (length < 6) throw new IllegalStateException("MAC read failed=" + length);
        byte[] mac = new byte[6];
        System.arraycopy(buffer, 0, mac, 0, 6);
        return mac;
    }

    private void establishTun() throws Exception {
        Builder builder = new Builder()
                .setSession("iPhone USB")
                .setMtu(1500)
                .addAddress("172.20.10.2", 28)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("172.20.10.1")
                .addDisallowedApplication(getPackageName());
        tun = builder.establish();
        if (tun == null) throw new IllegalStateException("VpnService.establish returned null");
        tunOut = new FileOutputStream(tun.getFileDescriptor());
        Log.i(TAG, "VPN TUN established 172.20.10.2/28");
    }

    private void pumpOutbound() throws Exception {
        FileInputStream tunIn = new FileInputStream(tun.getFileDescriptor());
        byte[] packet = new byte[1500];
        while (running) {
            int length = tunIn.read(packet);
            if (length <= 0) continue;
            if ((packet[0] & 0xF0) != 0x40) continue;
            byte[] frame = new byte[Math.max(60, 14 + length)];
            System.arraycopy(gatewayMac.get(), 0, frame, 0, 6);
            System.arraycopy(hostMac, 0, frame, 6, 6);
            frame[12] = 0x08;
            frame[13] = 0x00;
            System.arraycopy(packet, 0, frame, 14, length);
            if (packet[9] == 1) Log.i(TAG, "VPN ICMP TX n=" + frame.length);
            boolean localGateway = (packet[16] & 0xFF) == 172 && (packet[17] & 0xFF) == 20
                    && (packet[18] & 0xFF) == 10 && (packet[19] & 0xFF) == 1;
            if (!localGateway && publicTxPackets++ < 5) {
                Log.i(TAG, "VPN public TX n=" + length);
            }
            int written = writeEth(frame, 3000);
            if (written == frame.length) {
                txPackets++;
                if (txPackets <= 3) Log.i(TAG, "VPN outbound IPv4 n=" + length);
            } else {
                Log.w(TAG, "VPN TX write=" + written + "/" + frame.length);
            }
        }
    }

    private void pumpInbound() {
        byte[] packet = new byte[65536];
        while (running) {
            int length = conn.bulkTransfer(ethIn, packet, packet.length, 1000);
            if (length < 0) continue;
            if (firstRx != null) firstRx.countDown();
            if (length == 0) continue;
            if (length == 4) Log.i(TAG, "VPN Ethernet status=" + MainActivity.hex(packet, 0, length));
            try {
                if (length == 4 && packet[0] == 0 && packet[1] == 1) {
                } else if (length >= 108 && packet[0] == 'N' && packet[1] == 'C'
                        && packet[2] == 'M' && packet[3] == 'H') {
                    processNcm(packet, length);
                } else if (length > 2) {
                    processFrame(packet, 2, length - 2);
                }
            } catch (Exception e) {
                Log.w(TAG, "VPN RX parse/write failed", e);
            }
        }
    }

    private void processNcm(byte[] buffer, int length) throws Exception {
        int ndpIndex = little16(buffer, 10);
        if (ndpIndex < 12 || ndpIndex + 96 > length
                || buffer[ndpIndex] != 'N' || buffer[ndpIndex + 1] != 'C'
                || buffer[ndpIndex + 2] != 'M' || buffer[ndpIndex + 3] != '0') {
            return;
        }
        int dpe = ndpIndex + 8;
        for (int i = 0; i < 22 && dpe + 4 <= length; i++, dpe += 4) {
            int index = little16(buffer, dpe);
            int size = little16(buffer, dpe + 2);
            if (index == 0 && size == 0) return;
            if (index >= 108 && size > 0 && index + size <= length) {
                processFrame(buffer, index, size);
            }
        }
    }

    private void processFrame(byte[] frame, int offset, int length) throws Exception {
        if (length < 14) return;
        int type = ((frame[offset + 12] & 0xFF) << 8) | (frame[offset + 13] & 0xFF);
        if (type == 0x0806 && length >= 42) {
            int opcode = MainActivity.BE16(frame, offset + 20);
            if (opcode == 1 && (frame[offset + 38] & 0xFF) == 172
                    && (frame[offset + 39] & 0xFF) == 20 && (frame[offset + 40] & 0xFF) == 10
                    && (frame[offset + 41] & 0xFF) == 2) {
                byte[] peerMac = new byte[6];
                byte[] peerIp = new byte[4];
                System.arraycopy(frame, offset + 22, peerMac, 0, 6);
                System.arraycopy(frame, offset + 28, peerIp, 0, 4);
                byte[] reply = buildArpReply(hostMac, peerMac, peerIp);
                int sent = writeEth(reply, 1000);
                Log.i(TAG, "VPN ARP request from " + dotted(peerIp) + " reply=" + sent);
                return;
            }
            if (opcode == 2 && (frame[offset + 28] & 0xFF) == 172
                    && (frame[offset + 29] & 0xFF) == 20 && (frame[offset + 30] & 0xFF) == 10
                    && (frame[offset + 31] & 0xFF) == 1) {
                byte[] address = new byte[6];
                System.arraycopy(frame, offset + 22, address, 0, 6);
                gatewayMac.set(address);
                if (arpReply != null) arpReply.countDown();
                return;
            }
        }
        if (type == 0x0800 && !matchesHostMac(frame, offset)) return;
        if (type != 0x0800) return;
        if (length >= 42 && frame[offset + 23] == 1) {
            int sequence = MainActivity.BE16(frame, offset + 40);
            Log.i(TAG, "VPN ICMP RX n=" + length + " seq=" + sequence);
            if (frame[offset + 34] == 0 && sequence == expectedIcmpSequence
                    && (frame[offset + 26] & 0xFF) == 172
                    && (frame[offset + 27] & 0xFF) == 20 && (frame[offset + 28] & 0xFF) == 10
                    && (frame[offset + 29] & 0xFF) == 1 && manualIcmpReply != null) {
                manualIcmpReply.countDown();
            }
        }
        if (tunOut == null) return;
        boolean localGateway = (frame[offset + 26] & 0xFF) == 172 && (frame[offset + 27] & 0xFF) == 20
                && (frame[offset + 28] & 0xFF) == 10 && (frame[offset + 29] & 0xFF) == 1;
        if (!localGateway && publicRxPackets++ < 5) {
            Log.i(TAG, "VPN public RX n=" + (length - 14));
        }
        tunOut.write(frame, offset + 14, length - 14);
        rxPackets++;
        if (rxPackets <= 3) Log.i(TAG, "VPN inbound IPv4 n=" + (length - 14));
    }

    private byte[] buildArpReply(byte[] mac, byte[] peerMac, byte[] peerIp) {
        byte[] frame = new byte[60];
        System.arraycopy(peerMac, 0, frame, 0, 6);
        System.arraycopy(mac, 0, frame, 6, 6);
        frame[12] = 0x08;
        frame[13] = 0x06;
        MainActivity.putBE16(frame, 14, 1);
        frame[16] = 0x08;
        frame[17] = 0x00;
        frame[18] = 6;
        frame[19] = 4;
        MainActivity.putBE16(frame, 20, 2);
        System.arraycopy(mac, 0, frame, 22, 6);
        frame[28] = (byte) 172;
        frame[29] = 20;
        frame[30] = 10;
        frame[31] = 2;
        System.arraycopy(peerMac, 0, frame, 32, 6);
        System.arraycopy(peerIp, 0, frame, 38, 4);
        return frame;
    }

    private int writeEth(byte[] frame, int timeout) {
        synchronized (txLock) {
            return conn.bulkTransfer(ethOut, frame, frame.length, timeout);
        }
    }

    private boolean matchesHostMac(byte[] frame, int offset) {
        if (hostMac == null) return false;
        for (int i = 0; i < 6; i++) {
            if (frame[offset + i] != hostMac[i]) return false;
        }
        return true;
    }

    private static String dotted(byte[] address) {
        if (address == null || address.length != 4) return "0.0.0.0";
        return (address[0] & 0xFF) + "." + (address[1] & 0xFF) + "."
                + (address[2] & 0xFF) + "." + (address[3] & 0xFF);
    }

    private static int little16(byte[] buffer, int offset) {
        return (buffer[offset] & 0xFF) | ((buffer[offset + 1] & 0xFF) << 8);
    }

    private void stopTether() {
        running = false;
        if (tun != null) {
            try { tun.close(); } catch (Exception ignored) { }
            tun = null;
        }
        tunOut = null;
        if (tls != null) {
            try { tls.setSoTimeout(500); tls.close(); } catch (Exception ignored) { }
            tls = null;
        }
        if (muxSocket != null) {
            muxSocket.close();
            muxSocket = null;
        }
        if (conn != null) {
            if (eth != null) conn.releaseInterface(eth);
            if (mux != null) conn.releaseInterface(mux);
            conn.close();
            conn = null;
        }
        eth = null;
        mux = null;
        stopForeground(true);
    }

    private void notifyStatus(String status) {
        Intent intent = new Intent(ACTION_STATUS).setPackage(getPackageName())
                .putExtra(EXTRA_STATUS, status);
        sendBroadcast(intent);
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.notify(NOTIFICATION_ID, notification(status));
    }

    private Notification notification(String text) {
        String channelId = "usb_tether";
        NotificationChannel channel = new NotificationChannel(channelId, "iPhone USB tethering",
                NotificationManager.IMPORTANCE_LOW);
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(channel);
        PendingIntent pending = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, channelId)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("iPhone USB tethering")
                .setContentText(text)
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
    }
}
