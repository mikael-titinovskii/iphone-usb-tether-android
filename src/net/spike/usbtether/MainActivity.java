package net.spike.usbtether;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;

import java.util.Locale;

public class MainActivity extends Activity {
    private static final String TAG = "USBTETHER";
    private static final String ACTION = "net.spike.usbtether.USB_PERMISSION";
    private static final int APPLE_VID = 0x05AC;
    private static final int IPHONE_PID = 0x12A8;

    private UsbManager usb;
    private UsbDevice dev;
    private boolean receiverRegistered;
    private boolean testStarted;
    private android.widget.TextView vpnStatus;

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            vpnStatus.setText(intent.getStringExtra(UsbTetherService.EXTRA_STATUS));
        }
    };

    private final BroadcastReceiver permissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            Log.i(TAG, "permission granted=" + granted);
            if (granted) {
                runRequestedTest();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        usb = (UsbManager) getSystemService(Context.USB_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);
        root.setBackgroundColor(android.graphics.Color.BLACK);
        getWindow().setStatusBarColor(android.graphics.Color.BLACK);
        getWindow().setNavigationBarColor(android.graphics.Color.BLACK);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars());
                view.setPadding(48, 48 + bars.top, 48, 48 + bars.bottom);
                return insets;
            });
        } else {
            root.setFitsSystemWindows(true);
        }

        vpnStatus = new android.widget.TextView(this);
        vpnStatus.setText("VPN stopped");
        vpnStatus.setTextColor(0xFFF2F2F2);
        vpnStatus.setTextSize(18);
        vpnStatus.setPadding(0, 0, 0, 24);
        root.addView(vpnStatus);
        root.addView(uiButton("Start iPhone USB VPN", this::beginVpn));
        root.addView(uiButton("Stop VPN", () -> stopService(new Intent(this, UsbTetherService.class))));
        root.addView(uiButton("Pin shortcut to Home", this::pinShortcut));
        root.addView(button("Enumerate", this::testEnumerate));
        root.addView(button("B: config 4 + carrier", this::testCarrier));
        root.addView(button("C: ARP + ICMP", this::testLink));
        root.addView(button("A: mode switch 1..5", this::testModes));

        setContentView(root);

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(permissionReceiver, new IntentFilter(ACTION), Context.RECEIVER_EXPORTED);
            registerReceiver(statusReceiver, new IntentFilter(UsbTetherService.ACTION_STATUS), Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(permissionReceiver, new IntentFilter(ACTION));
            registerReceiver(statusReceiver, new IntentFilter(UsbTetherService.ACTION_STATUS));
        }
        receiverRegistered = true;

        findDevice();
    }

    private void pinShortcut() {
        android.content.pm.ShortcutManager manager =
                getSystemService(android.content.pm.ShortcutManager.class);
        if (manager == null || !manager.isRequestPinShortcutSupported()) {
            Log.e(TAG, "pin shortcut not supported");
            return;
        }
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                192, 192, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
        android.graphics.Paint paint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFF4ADE80);
        paint.setStyle(android.graphics.Paint.Style.STROKE);
        paint.setStrokeWidth(7);
        canvas.drawCircle(96, 96, 78, paint);
        paint.setStyle(android.graphics.Paint.Style.FILL);
        paint.setTextSize(58);
        paint.setTextAlign(android.graphics.Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        canvas.drawText("USB", 96, 115, paint);

        Intent launch = new Intent(this, MainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        android.content.pm.ShortcutInfo shortcut =
                new android.content.pm.ShortcutInfo.Builder(this, "usb_vpn")
                        .setShortLabel("USB VPN")
                        .setLongLabel("Start iPhone USB VPN")
                        .setIcon(android.graphics.drawable.Icon.createWithBitmap(bitmap))
                        .setIntent(launch)
                        .build();
        Log.i(TAG, "request pin shortcut");
        manager.requestPinShortcut(shortcut, null);
    }

    private Button button(String text, Runnable action) {
        Button b = uiButton(text, () -> new Thread(action).start());
        return b;
    }

    private Button uiButton(String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(0xFFEDEDED);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF1A1A1A));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void beginVpn() {
        Intent consent = android.net.VpnService.prepare(this);
        if (consent != null) {
            startActivityForResult(consent, 100);
        } else {
            startVpnService();
        }
    }

    private void startVpnService() {
        startForegroundService(new Intent(this, UsbTetherService.class));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 100 && resultCode == RESULT_OK) startVpnService();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        testStarted = false;
        runRequestedTest();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (dev != null && usb.hasPermission(dev)) {
            Log.i(TAG, "onResume: permission present");
            runRequestedTest();
        }
    }

    @Override
    protected void onDestroy() {
        if (receiverRegistered) {
            unregisterReceiver(permissionReceiver);
            unregisterReceiver(statusReceiver);
            receiverRegistered = false;
        }
        super.onDestroy();
    }

    private void findDevice() {
        dev = null;
        for (UsbDevice d : usb.getDeviceList().values()) {
            Log.i(TAG, "device " + d.getDeviceName() + " vid=" + d.getVendorId()
                    + " pid=" + d.getProductId() + " configs=" + d.getConfigurationCount()
                    + " name=" + d.getProductName());
            if (d.getVendorId() == APPLE_VID && d.getProductId() == IPHONE_PID) {
                dev = d;
            }
        }
        if (dev == null) {
            Log.e(TAG, "no iPhone found");
            return;
        }
        if (!usb.hasPermission(dev)) {
            Log.i(TAG, "requesting permission");
            PendingIntent pi = PendingIntent.getBroadcast(this, 0,
                    new Intent(ACTION).setPackage(getPackageName()), PendingIntent.FLAG_MUTABLE);
            usb.requestPermission(dev, pi);
        } else {
            Log.i(TAG, "already have permission");
            runRequestedTest();
        }
    }

    private void runRequestedTest() {
        Intent i = getIntent();
        String test = i != null ? i.getStringExtra("test") : null;
        Log.i(TAG, "runRequestedTest test=" + test);
        if (test == null) return;
        if (testStarted) { Log.i(TAG, "test already started"); return; }
        testStarted = true;
        switch (test) {
            case "enumerate": new Thread(this::testEnumerate).start(); break;
            case "carrier": new Thread(this::testCarrier).start(); break;
            case "link": new Thread(this::testLink).start(); break;
            case "modes": new Thread(this::testModes).start(); break;
            case "cfg5": new Thread(this::testConfig5).start(); break;
            case "mux": new Thread(this::testMux).start(); break;
            case "muxver": new Thread(this::testMuxVersion).start(); break;
            case "muxtcp": new Thread(this::testMuxTcp).start(); break;
            case "pair": new Thread(this::testPair).start(); break;
            case "tlslink": new Thread(this::testTlsLink).start(); break;
            case "sustained": startForegroundService(new Intent(this, UsbTetherService.class)
                    .setAction(UsbTetherService.ACTION_SUSTAINED)); break;
            case "reset": new Thread(this::testUsbReset).start(); break;
            case "pin": pinShortcut(); break;
            case "vpn": beginVpn(); break;
            case "stopvpn": stopService(new Intent(this, UsbTetherService.class)); break;
            default: Log.e(TAG, "unknown test " + test);
        }
    }

    private UsbDeviceConnection open() {
        if (dev == null) {
            Log.e(TAG, "no device");
            return null;
        }
        UsbDeviceConnection c = usb.openDevice(dev);
        if (c == null) Log.e(TAG, "openDevice returned null");
        return c;
    }

    private UsbConfiguration findConfig4(UsbInterface[] outIface) {
        for (int i = 0; i < dev.getConfigurationCount(); i++) {
            UsbConfiguration cfg = dev.getConfiguration(i);
            for (int j = 0; j < cfg.getInterfaceCount(); j++) {
                UsbInterface f = cfg.getInterface(j);
                if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 253
                        && f.getAlternateSetting() == 1) {
                    outIface[0] = f;
                    return cfg;
                }
            }
        }
        return null;
    }

    private void testEnumerate() {
        Log.i(TAG, "=== ENUMERATE ===");
        if (dev == null) { findDevice(); if (dev == null) return; }
        int n = dev.getConfigurationCount();
        Log.i(TAG, "configuration count=" + n);
        for (int i = 0; i < n; i++) {
            UsbConfiguration cfg = dev.getConfiguration(i);
            Log.i(TAG, "config[" + i + "] id=" + cfg.getId() + " name=" + cfg.getName()
                    + " interfaces=" + cfg.getInterfaceCount());
            for (int j = 0; j < cfg.getInterfaceCount(); j++) {
                UsbInterface f = cfg.getInterface(j);
                Log.i(TAG, "   iface id=" + f.getId() + " alt=" + f.getAlternateSetting()
                        + " class=" + f.getInterfaceClass() + " sub=" + f.getInterfaceSubclass()
                        + " proto=" + f.getInterfaceProtocol() + " name=" + f.getName()
                        + " endpoints=" + f.getEndpointCount());
            }
        }
    }

    private void testCarrier() {
        Log.i(TAG, "=== CARRIER PROBE ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbInterface[] holder = new UsbInterface[1];
        UsbConfiguration cfg = findConfig4(holder);
        if (cfg == null) { Log.e(TAG, "AppleUSBEthernet alt 1 not found"); conn.close(); return; }
        Log.i(TAG, "config id=" + cfg.getId() + " iface=" + holder[0].getId());
        Log.i(TAG, "setConfiguration=" + conn.setConfiguration(cfg));
        Log.i(TAG, "claimInterface=" + conn.claimInterface(holder[0], true));

        byte[] buf = new byte[0x40];
        int ret = conn.controlTransfer(0xC0, 0x45, 0, 2, buf, buf.length, 2000);
        Log.i(TAG, "carrier ret=" + ret + " buf=" + hex(buf, 0, Math.max(0, ret)));
        int mac = conn.controlTransfer(0xC0, 0x00, 0, 2, buf, buf.length, 2000);
        Log.i(TAG, "mac ret=" + mac + " buf=" + hex(buf, 0, Math.max(0, mac)));

        conn.releaseInterface(holder[0]);
        conn.close();
    }

    private void testLink() {
        Log.i(TAG, "=== LINK TEST (ARP + ICMP) ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbInterface[] holder = new UsbInterface[1];
        UsbConfiguration cfg = findConfig4(holder);
        if (cfg == null) { Log.e(TAG, "interface not found"); conn.close(); return; }
        conn.setConfiguration(cfg);
        if (!conn.claimInterface(holder[0], true)) {
            Log.e(TAG, "claim failed");
            conn.close();
            return;
        }

        UsbInterface mux = null;
        for (int j = 0; j < cfg.getInterfaceCount(); j++) {
            UsbInterface f = cfg.getInterface(j);
            if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 254) mux = f;
        }
        if (mux != null) Log.i(TAG, "mux claim=" + conn.claimInterface(mux, true));

        byte[] ctrl = new byte[0x40];
        int macLen = conn.controlTransfer(0xC0, 0x00, 0, 2, ctrl, ctrl.length, 2000);
        if (macLen < 6) {
            Log.e(TAG, "mac read failed: " + macLen);
            conn.releaseInterface(holder[0]);
            conn.close();
            return;
        }
        byte[] mac = new byte[6];
        System.arraycopy(ctrl, 0, mac, 0, 6);
        Log.i(TAG, "host mac=" + hex(mac, 0, 6));

        int ncm = conn.controlTransfer(0x41, 0x04, 0, 2, new byte[0], 0, 2000);
        Log.i(TAG, "enable_ncm ret=" + ncm);
        Log.i(TAG, "setInterface(alt 1)=" + conn.setInterface(holder[0]));

        UsbEndpoint in = null, out = null;
        for (int i = 0; i < holder[0].getEndpointCount(); i++) {
            UsbEndpoint ep = holder[0].getEndpoint(i);
            Log.i(TAG, "endpoint addr=0x" + Integer.toHexString(ep.getAddress())
                    + " type=" + ep.getType() + " dir=" + ep.getDirection()
                    + " max=" + ep.getMaxPacketSize());
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
            }
        }
        if (in == null || out == null) {
            Log.e(TAG, "bulk endpoints missing");
            conn.releaseInterface(holder[0]);
            conn.close();
            return;
        }

        byte[] ctrl2 = new byte[0x40];
        int carrier = conn.controlTransfer(0xC0, 0x45, 0, 2, ctrl2, ctrl2.length, 2000);
        Log.i(TAG, "carrier ret=" + carrier + " buf=" + hex(ctrl2, 0, Math.max(0, carrier)));

        final UsbDeviceConnection fconn = conn;
        final UsbEndpoint fin = in;
        Thread rxThread = new Thread(() -> drain(fconn, fin, 8000, "RX"));
        rxThread.start();
        try { Thread.sleep(300); } catch (InterruptedException ignored) { }

        byte[] arp = buildArp(mac);
        Log.i(TAG, "TX arp " + arp.length + " bytes: " + hex(arp, 0, arp.length));
        Log.i(TAG, "bulk out -> " + conn.bulkTransfer(out, arp, arp.length, 2000));

        try { rxThread.join(9000); } catch (InterruptedException ignored) { }

        conn.releaseInterface(holder[0]);
        conn.close();
        Log.i(TAG, "=== LINK TEST DONE ===");
    }

    private void drain(UsbDeviceConnection conn, UsbEndpoint in, int millis, String label) {
        byte[] rx = new byte[65536];
        long end = System.currentTimeMillis() + millis;
        int count = 0;
        while (System.currentTimeMillis() < end) {
            int n = conn.bulkTransfer(in, rx, rx.length, 1000);
            if (n < 0) continue;
            count++;
            Log.i(TAG, label + " rx n=" + n + " " + hex(rx, 0, Math.min(n, 64)));
        }
        Log.i(TAG, label + " rx urbs=" + count);
    }

    private byte[] drainFirst(UsbDeviceConnection conn, UsbEndpoint in, int millis, String label) {
        byte[] rx = new byte[65536];
        long end = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < end) {
            int n = conn.bulkTransfer(in, rx, rx.length, 1000);
            if (n <= 0) continue;
            Log.i(TAG, label + " rx n=" + n + " " + hex(rx, 0, Math.min(n, 64)));
            if (n == 4 && rx[0] == 0 && rx[1] == 1) continue;
            if (n > 2) {
                byte[] frame = new byte[n - 2];
                System.arraycopy(rx, 2, frame, 0, n - 2);
                return frame;
            }
        }
        return null;
    }

    static byte[] buildArp(byte[] mac) {
        byte[] b = new byte[60];
        for (int i = 0; i < 6; i++) b[i] = (byte) 0xFF;
        System.arraycopy(mac, 0, b, 6, 6);
        b[12] = 0x08; b[13] = 0x06;
        b[14] = 0x00; b[15] = 0x01;
        b[16] = 0x08; b[17] = 0x00;
        b[18] = 6; b[19] = 4;
        b[20] = 0x00; b[21] = 0x01;
        System.arraycopy(mac, 0, b, 22, 6);
        b[28] = (byte) 172; b[29] = 20; b[30] = 10; b[31] = 2;
        b[38] = (byte) 172; b[39] = 20; b[40] = 10; b[41] = 1;
        return b;
    }

    static byte[] buildIcmp(byte[] mac, byte[] gatewayMac) {
        return buildIcmp(mac, gatewayMac, 1);
    }

    static byte[] buildIcmp(byte[] mac, byte[] gatewayMac, int sequence) {
        int payload = 56;
        byte[] b = new byte[Math.max(60, 14 + 20 + 8 + payload)];
        System.arraycopy(gatewayMac, 0, b, 0, 6);
        System.arraycopy(mac, 0, b, 6, 6);
        b[12] = 0x08; b[13] = 0x00;

        int ip = 14;
        b[ip] = 0x45;
        b[ip + 2] = (byte) ((20 + 8 + payload) >> 8);
        b[ip + 3] = (byte) (20 + 8 + payload);
        b[ip + 4] = 0x12; b[ip + 5] = 0x34;
        b[ip + 6] = 0x40;
        b[ip + 8] = 64;
        b[ip + 9] = 1;
        b[ip + 12] = (byte) 172; b[ip + 13] = 20; b[ip + 14] = 10; b[ip + 15] = 2;
        b[ip + 16] = (byte) 172; b[ip + 17] = 20; b[ip + 18] = 10; b[ip + 19] = 1;
        int ipSum = checksum(b, ip, 20);
        b[ip + 10] = (byte) (ipSum >> 8);
        b[ip + 11] = (byte) ipSum;

        int ic = ip + 20;
        b[ic] = 8;
        b[ic + 4] = 0x00; b[ic + 5] = 0x01;
        b[ic + 6] = (byte) (sequence >> 8);
        b[ic + 7] = (byte) sequence;
        for (int i = 0; i < payload; i++) b[ic + 8 + i] = (byte) ('a' + i);
        int icSum = checksum(b, ic, 8 + payload);
        b[ic + 2] = (byte) (icSum >> 8);
        b[ic + 3] = (byte) icSum;
        return b;
    }

    static int checksum(byte[] b, int off, int len) {
        long sum = 0;
        for (int i = 0; i < len; i += 2) {
            int hi = b[off + i] & 0xFF;
            int lo = (i + 1 < len) ? b[off + i + 1] & 0xFF : 0;
            sum += (hi << 8) | lo;
        }
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (int) (~sum) & 0xFFFF;
    }

    static String hex(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = off; i < off + len && i < b.length; i++) {
            sb.append(String.format(Locale.US, "%02x ", b[i]));
        }
        return sb.toString();
    }

    private void testTlsLink() {
        Log.i(TAG, "=== TLS + RX-FIRST LINK TEST ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbInterface eth = null;
        UsbInterface mux = null;
        MuxSocket muxSocket = null;
        javax.net.ssl.SSLSocket tls = null;
        try {
            UsbInterface[] holder = new UsbInterface[1];
            UsbConfiguration cfg = findConfig4(holder);
            if (cfg == null) { Log.e(TAG, "no config 4"); return; }
            eth = holder[0];
            Log.i(TAG, "config=" + conn.setConfiguration(cfg));
            Log.i(TAG, "eth claim=" + conn.claimInterface(eth, true)
                    + " alt=" + conn.setInterface(eth));
            for (int j = 0; j < cfg.getInterfaceCount(); j++) {
                UsbInterface f = cfg.getInterface(j);
                if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 254) mux = f;
            }
            if (mux == null) { Log.e(TAG, "no mux"); return; }
            Log.i(TAG, "mux claim=" + conn.claimInterface(mux, true));

            UsbEndpoint muxIn = null, muxOut = null;
            for (int i = 0; i < mux.getEndpointCount(); i++) {
                UsbEndpoint ep = mux.getEndpoint(i);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) muxIn = ep; else muxOut = ep;
                }
            }
            if (muxIn == null || muxOut == null) { Log.e(TAG, "no mux endpoints"); return; }

            muxSocket = new MuxSocket(conn, muxIn, muxOut);
            muxSocket.connect();
            String start = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict>"
                    + "<key>Label</key><string>usbtether</string>"
                    + "<key>Request</key><string>StartSession</string>"
                    + "<key>HostID</key><string>" + ApplePairRecord.HOST_ID + "</string>"
                    + "<key>SystemBUID</key><string>" + ApplePairRecord.SYSTEM_BUID + "</string>"
                    + "</dict></plist>";
            writePlist(muxSocket.getOutputStream(), start);
            String session = readPlist(muxSocket.getInputStream());
            Log.i(TAG, "plain StartSession response=" + session);
            if (session == null || session.contains("<key>Error</key>")) return;

            tls = TlsSupport.createSocket(muxSocket);
            tls.setSoTimeout(15000);
            tls.startHandshake();
            Log.i(TAG, "TLS OK protocol=" + tls.getSession().getProtocol()
                    + " cipher=" + tls.getSession().getCipherSuite());

            String query = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict>"
                    + "<key>Label</key><string>usbtether</string>"
                    + "<key>Request</key><string>GetValue</string>"
                    + "<key>Key</key><string>ProductVersion</string>"
                    + "</dict></plist>";
            writePlist(tls.getOutputStream(), query);
            String encryptedResponse = readPlist(tls.getInputStream());
            Log.i(TAG, "encrypted GetValue response=" + encryptedResponse);
            if (encryptedResponse == null || !encryptedResponse.contains("27.2.1")) {
                Log.e(TAG, "encrypted session validation failed");
                return;
            }

            UsbEndpoint ethIn = null, ethOut = null;
            Log.i(TAG, "eth alt again=" + conn.setInterface(eth));
            for (int i = 0; i < eth.getEndpointCount(); i++) {
                UsbEndpoint ep = eth.getEndpoint(i);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) ethIn = ep; else ethOut = ep;
                }
            }
            if (ethIn == null || ethOut == null) { Log.e(TAG, "no ethernet endpoints"); return; }
            byte[] ctrl = new byte[0x40];
            int macLen = conn.controlTransfer(0xC0, 0x00, 0, 2, ctrl, ctrl.length, 2000);
            if (macLen < 6) { Log.e(TAG, "MAC read failed=" + macLen); return; }
            byte[] mac = new byte[6];
            System.arraycopy(ctrl, 0, mac, 0, 6);
            Log.i(TAG, "host mac=" + hex(mac, 0, 6));

            final java.util.concurrent.CountDownLatch firstRx = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch arpReply = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch icmpReply = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicBoolean stopRx = new java.util.concurrent.atomic.AtomicBoolean();
            final java.util.concurrent.atomic.AtomicReference<byte[]> gatewayMac = new java.util.concurrent.atomic.AtomicReference<>();
            final UsbDeviceConnection rxConn = conn;
            final UsbEndpoint rxEndpoint = ethIn;
            Thread rxThread = new Thread(() -> {
                byte[] rx = new byte[65536];
                int count = 0;
                long end = System.currentTimeMillis() + 20000;
                while (!stopRx.get() && System.currentTimeMillis() < end) {
                    int n = rxConn.bulkTransfer(rxEndpoint, rx, rx.length, 500);
                    if (n >= 0) {
                        count++;
                        firstRx.countDown();
                    }
                    if (n == 4) Log.i(TAG, "eth control=" + hex(rx, 0, n));
                    if (n >= 44 && (rx[14] & 0xFF) == 0x08 && (rx[15] & 0xFF) == 0x06
                            && rx[22] == 0 && rx[23] == 2
                            && (rx[30] & 0xFF) == 172 && (rx[31] & 0xFF) == 20
                            && (rx[32] & 0xFF) == 10 && (rx[33] & 0xFF) == 1) {
                        byte[] address = new byte[6];
                        System.arraycopy(rx, 24, address, 0, 6);
                        gatewayMac.set(address);
                        Log.i(TAG, "ARP reply gateway mac=" + hex(address, 0, 6));
                        arpReply.countDown();
                    }
                    if (n >= 38 && (rx[14] & 0xFF) == 0x08 && (rx[15] & 0xFF) == 0x00
                            && rx[25] == 1 && rx[36] == 0
                            && (rx[28] & 0xFF) == 172 && (rx[29] & 0xFF) == 20
                            && (rx[30] & 0xFF) == 10 && (rx[31] & 0xFF) == 1) {
                        Log.i(TAG, "ICMP echo reply from 172.20.10.1 n=" + n);
                        icmpReply.countDown();
                    }
                }
                Log.i(TAG, "eth RX final urbs=" + count);
            }, "eth-rx");
            rxThread.start();
            boolean sawRx = firstRx.await(3, java.util.concurrent.TimeUnit.SECONDS);
            Log.i(TAG, "initial eth RX observed=" + sawRx);

            byte[] carrier = new byte[0x40];
            int carrierLen = conn.controlTransfer(0xC0, 0x45, 0, 2, carrier, carrier.length, 2000);
            Log.i(TAG, "carrier ret=" + carrierLen + " buf="
                    + hex(carrier, 0, Math.max(0, carrierLen)));
            byte[] arp = buildArp(mac);
            int arpResult = conn.bulkTransfer(ethOut, arp, arp.length, 3000);
            Log.i(TAG, "RX-first ARP write=" + arpResult + " length=" + arp.length);
            boolean gotArp = arpReply.await(3, java.util.concurrent.TimeUnit.SECONDS);
            Log.i(TAG, "ARP exchange success=" + gotArp);
            if (gotArp) {
                byte[] icmp = buildIcmp(mac, gatewayMac.get());
                int icmpResult = conn.bulkTransfer(ethOut, icmp, icmp.length, 3000);
                Log.i(TAG, "ICMP echo write=" + icmpResult + " length=" + icmp.length);
                Log.i(TAG, "ICMP exchange success=" + icmpReply.await(3, java.util.concurrent.TimeUnit.SECONDS));
            }
            stopRx.set(true);
            rxThread.join(3000);
        } catch (Exception e) {
            Log.e(TAG, "TLS link failure", e);
        } finally {
            if (tls != null) {
                try { tls.setSoTimeout(1000); tls.close(); } catch (Exception ignored) { }
            }
            if (muxSocket != null) muxSocket.close();
            if (eth != null) conn.releaseInterface(eth);
            if (mux != null) conn.releaseInterface(mux);
            conn.close();
            Log.i(TAG, "=== TLS LINK TEST DONE ===");
        }
    }

    static void writePlist(java.io.OutputStream out, String xml) throws java.io.IOException {
        byte[] body = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] frame = new byte[4 + body.length];
        putBE32(frame, 0, body.length);
        System.arraycopy(body, 0, frame, 4, body.length);
        out.write(frame);
        out.flush();
    }

    static String readPlist(java.io.InputStream in) throws java.io.IOException {
        byte[] header = readStreamExact(in, 4);
        if (header == null) return null;
        int length = BE32(header, 0);
        if (length <= 0 || length > 1048576) throw new java.io.IOException("bad plist length=" + length);
        byte[] body = readStreamExact(in, length);
        return body == null ? null : new String(body, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] readStreamExact(java.io.InputStream in, int length) throws java.io.IOException {
        byte[] result = new byte[length];
        int offset = 0;
        while (offset < length) {
            int n = in.read(result, offset, length - offset);
            if (n < 0) return null;
            offset += n;
        }
        return result;
    }

    private void testPair() {
        Log.i(TAG, "=== PAIR ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbInterface[] holder = new UsbInterface[1];
        UsbConfiguration cfg = findConfig4(holder);
        if (cfg == null) { Log.e(TAG, "no config 4"); conn.close(); return; }
        conn.setConfiguration(cfg);
        conn.claimInterface(holder[0], true);
        conn.setInterface(holder[0]);
        UsbInterface mux = null;
        for (int j = 0; j < cfg.getInterfaceCount(); j++) {
            UsbInterface f = cfg.getInterface(j);
            if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 254) mux = f;
        }
        if (mux == null) { Log.e(TAG, "no mux"); conn.close(); return; }
        conn.claimInterface(mux, true);
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < mux.getEndpointCount(); i++) {
            UsbEndpoint ep = mux.getEndpoint(i);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
            }
        }
        if (in == null || out == null) { Log.e(TAG, "no mux eps"); conn.close(); return; }

        byte[] v = new byte[20];
        v[7] = 20;
        v[11] = 2;
        conn.bulkTransfer(out, v, v.length, 3000);
        byte[] vb = new byte[64];
        int vn = conn.bulkTransfer(in, vb, vb.length, 4000);
        Log.i(TAG, "ver reply n=" + vn);

        byte[] s = new byte[17];
        putBE32(s, 0, 2);
        putBE32(s, 4, 17);
        putBE32(s, 8, 0xfeedface);
        putBE16(s, 12, 0);
        putBE16(s, 14, 0xFFFF);
        s[16] = 7;
        conn.bulkTransfer(out, s, 17, 3000);

        int sport = 3;
        byte[] outBuf = new byte[16384];
        int total = tcpPacket(outBuf, 1, 0xFFFF, sport, 0, 0, 0x02, null);
        conn.bulkTransfer(out, outBuf, total, 3000);
        byte[] buf = new byte[8192];
        int n = conn.bulkTransfer(in, buf, buf.length, 4000);
        Log.i(TAG, "syn reply n=" + n);
        if (n < 36 || (buf[29] & 0x12) != 0x12) {
            Log.w(TAG, "no syn-ack");
            conn.close();
            return;
        }

        int muxTx = 2, muxRx = BE16(buf, 14);
        int tcpSeq = 1, tcpAck = 1;
        total = tcpPacket(outBuf, muxTx++, muxRx, sport, tcpSeq, tcpAck, 0x10, null);
        conn.bulkTransfer(out, outBuf, total, 3000);

        String hostId = ApplePairRecord.HOST_ID;
        String buid = ApplePairRecord.SYSTEM_BUID;
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict>"
                + "<key>Label</key><string>usbtether</string>"
                + "<key>Request</key><string>StartSession</string>"
                + "<key>HostID</key><string>" + hostId + "</string>"
                + "<key>SystemBUID</key><string>" + buid + "</string>"
                + "</dict></plist>";
        byte[] x = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] pl = new byte[4 + x.length];
        pl[0] = (byte) (x.length >> 24);
        pl[1] = (byte) (x.length >> 16);
        pl[2] = (byte) (x.length >> 8);
        pl[3] = (byte) x.length;
        System.arraycopy(x, 0, pl, 4, x.length);
        total = tcpPacket(outBuf, muxTx++, muxRx, sport, tcpSeq, tcpAck, 0x10, pl);
        Log.i(TAG, "pair write=" + conn.bulkTransfer(out, outBuf, total, 3000));
        tcpSeq += pl.length;

        java.io.ByteArrayOutputStream acc = new java.io.ByteArrayOutputStream();
        long end = System.currentTimeMillis() + 60000;
        while (System.currentTimeMillis() < end) {
            int rn = conn.bulkTransfer(in, buf, buf.length, 2000);
            if (rn < 36) continue;
            int fl = buf[29] & 0xFF;
            int rseq = BE32(buf, 20);
            int psize = BE32(buf, 4) - 36;
            if ((fl & 0x04) != 0) {
                Log.i(TAG, "RST: " + new String(buf, 36, Math.max(0, psize),
                        java.nio.charset.StandardCharsets.UTF_8));
                break;
            }
            if (psize > 0 && rn >= 36 + psize) {
                acc.write(buf, 36, psize);
                tcpAck = rseq + psize;
                total = tcpPacket(outBuf, muxTx++, muxRx, sport, tcpSeq, tcpAck, 0x10, null);
                conn.bulkTransfer(out, outBuf, total, 2000);
                String sofar = new String(acc.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                if (sofar.contains("</plist>")) break;
            }
        }
        Log.i(TAG, "session response: " + new String(acc.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));

        UsbEndpoint ethIn = null, ethOut = null;
        for (int i = 0; i < holder[0].getEndpointCount(); i++) {
            UsbEndpoint ep = holder[0].getEndpoint(i);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) ethIn = ep; else ethOut = ep;
            }
        }
        if (ethIn != null && ethOut != null) {
            Log.i(TAG, "eth alt again=" + conn.setInterface(holder[0]));
            byte[] car = new byte[0x40];
            int carRet = conn.controlTransfer(0xC0, 0x45, 0, 2, car, car.length, 2000);
            Log.i(TAG, "carrier ret=" + carRet + " buf=" + hex(car, 0, Math.max(0, carRet)));
            byte[] ctrl = new byte[0x40];
            int macLen = conn.controlTransfer(0xC0, 0x00, 0, 2, ctrl, ctrl.length, 2000);
            if (macLen >= 6) {
                byte[] mac = new byte[6];
                System.arraycopy(ctrl, 0, mac, 0, 6);
                byte[] arp = buildArp(mac);
                Log.i(TAG, "arp write=" + conn.bulkTransfer(ethOut, arp, arp.length, 2000));
                long e2 = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < e2) {
                    byte[] rx = new byte[4096];
                    int rn = conn.bulkTransfer(ethIn, rx, rx.length, 1500);
                    if (rn > 0) Log.i(TAG, "eth rx n=" + rn + " " + hex(rx, 0, Math.min(rn, 64)));
                }
                UsbInterface alt2 = null;
                for (int j = 0; j < cfg.getInterfaceCount(); j++) {
                    UsbInterface f = cfg.getInterface(j);
                    if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 253
                            && f.getAlternateSetting() == 2) alt2 = f;
                }
                if (alt2 != null) {
                    Log.i(TAG, "alt2 set=" + conn.setInterface(alt2));
                    Log.i(TAG, "arp2 write=" + conn.bulkTransfer(ethOut, arp, arp.length, 2000));
                    long e3 = System.currentTimeMillis() + 4000;
                    while (System.currentTimeMillis() < e3) {
                        byte[] rx2 = new byte[4096];
                        int rn2 = conn.bulkTransfer(ethIn, rx2, rx2.length, 1500);
                        if (rn2 > 0) Log.i(TAG, "eth2 rx n=" + rn2 + " " + hex(rx2, 0, Math.min(rn2, 64)));
                    }
                }
            }
        }
        conn.close();
        Log.i(TAG, "=== SESSION DONE ===");
    }

    private void testMuxTcp() {
        Log.i(TAG, "=== MUX SETUP + SYN ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbInterface[] holder = new UsbInterface[1];
        UsbConfiguration cfg = findConfig4(holder);
        if (cfg == null) { Log.e(TAG, "no config 4"); conn.close(); return; }
        conn.setConfiguration(cfg);
        conn.claimInterface(holder[0], true);
        conn.setInterface(holder[0]);
        UsbInterface mux = null;
        for (int j = 0; j < cfg.getInterfaceCount(); j++) {
            UsbInterface f = cfg.getInterface(j);
            if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 254) mux = f;
        }
        if (mux == null) { Log.e(TAG, "no mux"); conn.close(); return; }
        conn.claimInterface(mux, true);
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < mux.getEndpointCount(); i++) {
            UsbEndpoint ep = mux.getEndpoint(i);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
            }
        }
        if (in == null || out == null) { Log.e(TAG, "no mux eps"); conn.close(); return; }

        byte[] v = new byte[20];
        v[7] = 20;
        v[11] = 2;
        conn.bulkTransfer(out, v, v.length, 3000);
        byte[] vb = new byte[64];
        int vn = conn.bulkTransfer(in, vb, vb.length, 4000);
        Log.i(TAG, "ver reply n=" + vn);

        byte[] s = new byte[17];
        putBE32(s, 0, 2);
        putBE32(s, 4, 17);
        putBE32(s, 8, 0xfeedface);
        putBE16(s, 12, 0);
        putBE16(s, 14, 0xFFFF);
        s[16] = 7;
        Log.i(TAG, "setup write=" + conn.bulkTransfer(out, s, s.length, 3000));

        byte[] p = new byte[36];
        putBE32(p, 0, 6);
        putBE32(p, 4, 36);
        putBE32(p, 8, 0xfeedface);
        putBE16(p, 12, 1);
        putBE16(p, 14, 0xFFFF);
        putBE16(p, 16, 2);
        putBE16(p, 18, 62078);
        putBE32(p, 20, 0);
        putBE32(p, 24, 0);
        p[28] = 0x50;
        p[29] = 0x02;
        putBE16(p, 30, 512);
        Log.i(TAG, "syn write=" + conn.bulkTransfer(out, p, p.length, 3000));

        byte[] buf = new byte[4096];
        int n = conn.bulkTransfer(in, buf, buf.length, 4000);
        Log.i(TAG, "syn reply n=" + n + " " + hex(buf, 0, Math.max(0, n)));
        if (n >= 36) {
            Log.i(TAG, "  mux proto=" + BE32(buf, 0) + " len=" + BE32(buf, 4)
                    + " magic=0x" + Integer.toHexString(BE32(buf, 8))
                    + " tx=" + BE16(buf, 12) + " rx=" + BE16(buf, 14));
            Log.i(TAG, "  tcp sport=" + BE16(buf, 16) + " dport=" + BE16(buf, 18)
                    + " seq=" + BE32(buf, 20) + " ack=" + BE32(buf, 24)
                    + " flags=0x" + Integer.toHexString(buf[29] & 0xFF)
                    + " win=" + BE16(buf, 30));
        }
        if (n >= 36 && (buf[29] & 0x12) == 0x12) {
            int muxTx = 2, muxRx = BE16(buf, 14);
            int tcpSeq = 1, tcpAck = 1;
            byte[] outBuf = new byte[4096];
            int total = tcpPacket(outBuf, muxTx++, muxRx, 2, tcpSeq, tcpAck, 0x10, null);
            Log.i(TAG, "ack write=" + conn.bulkTransfer(out, outBuf, total, 3000));

            String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict>"
                    + "<key>Label</key><string>usbtether</string>"
                    + "<key>Request</key><string>QueryType</string></dict></plist>";
            byte[] x = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] pl = new byte[4 + x.length];
            pl[0] = (byte) (x.length >> 24);
            pl[1] = (byte) (x.length >> 16);
            pl[2] = (byte) (x.length >> 8);
            pl[3] = (byte) x.length;
            System.arraycopy(x, 0, pl, 4, x.length);
            total = tcpPacket(outBuf, muxTx++, muxRx, 2, tcpSeq, tcpAck, 0x10, pl);
            Log.i(TAG, "query write=" + conn.bulkTransfer(out, outBuf, total, 3000));
            tcpSeq += pl.length;

            java.io.ByteArrayOutputStream acc = new java.io.ByteArrayOutputStream();
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end) {
                int rn = conn.bulkTransfer(in, buf, buf.length, 1000);
                if (rn < 36) continue;
                int fl = buf[29] & 0xFF;
                int rseq = BE32(buf, 20);
                int rack = BE32(buf, 24);
                int psize = BE32(buf, 4) - 36;
                Log.i(TAG, "rx flags=0x" + Integer.toHexString(fl) + " seq=" + rseq
                        + " ack=" + rack + " plen=" + psize);
                if ((fl & 0x04) != 0) {
                    String reason = new String(buf, 36, Math.max(0, psize), java.nio.charset.StandardCharsets.UTF_8);
                    Log.i(TAG, "  RST reason: " + reason);
                    break;
                }
                if (psize > 0 && rn >= 36 + psize) {
                    acc.write(buf, 36, psize);
                    tcpAck = rseq + psize;
                    total = tcpPacket(outBuf, muxTx++, muxRx, 2, tcpSeq, tcpAck, 0x10, null);
                    conn.bulkTransfer(out, outBuf, total, 2000);
                }
            }
            byte[] all = acc.toByteArray();
            Log.i(TAG, "stream bytes=" + all.length);
            if (all.length > 4) {
                int plen = ((all[0] & 0xFF) << 24) | ((all[1] & 0xFF) << 16)
                        | ((all[2] & 0xFF) << 8) | (all[3] & 0xFF);
                int bodyLen = Math.min(plen, all.length - 4);
                Log.i(TAG, "plist len=" + plen + " body="
                        + new String(all, 4, bodyLen, java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        conn.close();
        Log.i(TAG, "=== MUX SETUP+SYN DONE ===");
    }

    private static int tcpPacket(byte[] b, int muxTx, int muxRx, int sport,
                                 int tcpSeq, int tcpAck, int flags, byte[] payload) {
        int total = 36 + (payload != null ? payload.length : 0);
        putBE32(b, 0, 6);
        putBE32(b, 4, total);
        putBE32(b, 8, 0xfeedface);
        putBE16(b, 12, muxTx);
        putBE16(b, 14, muxRx);
        putBE16(b, 16, sport);
        putBE16(b, 18, 62078);
        putBE32(b, 20, tcpSeq);
        putBE32(b, 24, tcpAck);
        b[28] = 0x50;
        b[29] = (byte) flags;
        putBE16(b, 30, 512);
        if (payload != null) System.arraycopy(payload, 0, b, 36, payload.length);
        return total;
    }

    static void putBE32(byte[] b, int off, int v) {
        b[off] = (byte) (v >> 24);
        b[off + 1] = (byte) (v >> 16);
        b[off + 2] = (byte) (v >> 8);
        b[off + 3] = (byte) v;
    }

    static void putBE16(byte[] b, int off, int v) {
        b[off] = (byte) (v >> 8);
        b[off + 1] = (byte) v;
    }

    static int BE16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private void testMuxVersion() {
        Log.i(TAG, "=== MUX VERSION HANDSHAKE ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbInterface[] holder = new UsbInterface[1];
        UsbConfiguration cfg = findConfig4(holder);
        if (cfg == null) { Log.e(TAG, "no config 4"); conn.close(); return; }
        conn.setConfiguration(cfg);
        conn.claimInterface(holder[0], true);
        conn.setInterface(holder[0]);
        UsbInterface mux = null;
        for (int j = 0; j < cfg.getInterfaceCount(); j++) {
            UsbInterface f = cfg.getInterface(j);
            if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 254) mux = f;
        }
        if (mux == null) { Log.e(TAG, "no mux"); conn.close(); return; }
        conn.claimInterface(mux, true);
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < mux.getEndpointCount(); i++) {
            UsbEndpoint ep = mux.getEndpoint(i);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
            }
        }
        if (in == null || out == null) { Log.e(TAG, "no mux eps"); conn.close(); return; }
        Log.i(TAG, "mux in=0x" + Integer.toHexString(in.getAddress())
                + " out=0x" + Integer.toHexString(out.getAddress()));

        byte[] p = new byte[20];
        p[7] = 20;
        p[11] = 2;
        Log.i(TAG, "version write=" + conn.bulkTransfer(out, p, p.length, 3000));
        byte[] buf = new byte[4096];
        int n = conn.bulkTransfer(in, buf, buf.length, 4000);
        Log.i(TAG, "version reply n=" + n + " " + hex(buf, 0, Math.max(0, n)));
        if (n >= 20) {
            Log.i(TAG, "  protocol=" + BE32(buf, 0) + " length=" + BE32(buf, 4)
                    + " major=" + BE32(buf, 8) + " minor=" + BE32(buf, 12));
        }
        conn.close();
        Log.i(TAG, "=== MUX VERSION DONE ===");
    }

    static int BE32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private void testMux() {
        Log.i(TAG, "=== MUX / LOCKDOWN ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbInterface[] holder = new UsbInterface[1];
        UsbConfiguration cfg = findConfig4(holder);
        if (cfg == null) { Log.e(TAG, "no config 4"); conn.close(); return; }
        conn.setConfiguration(cfg);
        Log.i(TAG, "eth claim=" + conn.claimInterface(holder[0], true));
        Log.i(TAG, "eth alt=" + conn.setInterface(holder[0]));

        UsbInterface mux = null;
        for (int j = 0; j < cfg.getInterfaceCount(); j++) {
            UsbInterface f = cfg.getInterface(j);
            if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 254) mux = f;
        }
        if (mux == null) { Log.e(TAG, "no mux iface"); conn.close(); return; }
        Log.i(TAG, "mux claim=" + conn.claimInterface(mux, true) + " alt=" + mux.getAlternateSetting());
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < mux.getEndpointCount(); i++) {
            UsbEndpoint ep = mux.getEndpoint(i);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
            }
        }
        if (in == null || out == null) { Log.e(TAG, "no mux endpoints"); conn.close(); return; }
        Log.i(TAG, "mux in=0x" + Integer.toHexString(in.getAddress())
                + " out=0x" + Integer.toHexString(out.getAddress()));

        byte[] req = new byte[18];
        putLE32(req, 0, 18);
        putLE32(req, 4, 0);
        putLE32(req, 8, 2);
        putLE32(req, 12, 1);
        req[16] = (byte) 0xF2;
        req[17] = (byte) 0x2E;
        Log.i(TAG, "connect write=" + conn.bulkTransfer(out, req, req.length, 3000));

        byte[] hdr = readExact(conn, in, 16, 4000);
        if (hdr == null) { Log.w(TAG, "no mux reply"); conn.close(); return; }
        int len = LE32(hdr, 0), ver = LE32(hdr, 4), msg = LE32(hdr, 8), tag = LE32(hdr, 12);
        Log.i(TAG, "mux reply len=" + len + " ver=" + ver + " msg=" + msg + " tag=" + tag);
        if (len > 16) {
            byte[] body = readExact(conn, in, len - 16, 2000);
            int res = (body != null && body.length >= 4) ? LE32(body, 0) : -1;
            Log.i(TAG, "mux result=" + res);
            if (res != 0) { conn.close(); return; }
        }

        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict>"
                + "<key>Label</key><string>usbtether</string>"
                + "<key>Request</key><string>QueryType</string></dict></plist>";
        byte[] x = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] frame = new byte[4 + x.length];
        frame[0] = (byte) (x.length >> 24);
        frame[1] = (byte) (x.length >> 16);
        frame[2] = (byte) (x.length >> 8);
        frame[3] = (byte) x.length;
        System.arraycopy(x, 0, frame, 4, x.length);
        Log.i(TAG, "query write=" + conn.bulkTransfer(out, frame, frame.length, 3000));

        byte[] rb = readExact(conn, in, 4, 4000);
        if (rb == null) { Log.w(TAG, "no plist length"); conn.close(); return; }
        int plen = ((rb[0] & 0xFF) << 24) | ((rb[1] & 0xFF) << 16) | ((rb[2] & 0xFF) << 8) | (rb[3] & 0xFF);
        Log.i(TAG, "plist len=" + plen);
        if (plen > 0 && plen < 65536) {
            byte[] pl = readExact(conn, in, plen, 4000);
            if (pl != null) Log.i(TAG, "lockdown: " + new String(pl, java.nio.charset.StandardCharsets.UTF_8));
        }
        conn.close();
        Log.i(TAG, "=== MUX DONE ===");
    }

    private static void putLE32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    private static int LE32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static byte[] readExact(UsbDeviceConnection c, UsbEndpoint ep, int len, int timeout) {
        byte[] out = new byte[len];
        int got = 0;
        long end = System.currentTimeMillis() + timeout;
        while (got < len && System.currentTimeMillis() < end) {
            byte[] tmp = new byte[len - got];
            int n = c.bulkTransfer(ep, tmp, tmp.length, 1000);
            if (n > 0) {
                System.arraycopy(tmp, 0, out, got, n);
                got += n;
            }
        }
        return got == len ? out : null;
    }

    private void testUsbReset() {
        Log.i(TAG, "=== USB RESET ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        int result = UsbReset.reset(conn.getFileDescriptor());
        Log.i(TAG, "USB reset result=" + result);
        conn.close();
    }

    private void testConfig5() {
        Log.i(TAG, "=== SELECT CONFIG 5 (Valeria/NCM) ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        UsbConfiguration target = null;
        for (int i = 0; i < dev.getConfigurationCount(); i++) {
            UsbConfiguration c = dev.getConfiguration(i);
            Log.i(TAG, "cfg " + c.getId() + " " + c.getName());
            if (c.getId() == 5) target = c;
        }
        if (target == null) { Log.e(TAG, "config 5 missing"); conn.close(); return; }
        Log.i(TAG, "setConfiguration(id 5)=" + conn.setConfiguration(target));
        try { Thread.sleep(4000); } catch (InterruptedException ignored) { }
        conn.close();
        Log.i(TAG, "=== CONFIG 5 DONE ===");
    }

    private void testModes() {
        Log.i(TAG, "=== MODE SWITCH ===");
        UsbDeviceConnection conn = open();
        if (conn == null) return;
        for (int mode = 1; mode <= 5; mode++) {
            byte[] buf = new byte[1];
            int ret = conn.controlTransfer(0xC0, 0x52, 0, mode, buf, 1, 2000);
            Log.i(TAG, "switch mode=" + mode + " ret=" + ret
                    + " byte=" + (ret > 0 ? (buf[0] & 0xFF) : -1));
            try {
                Thread.sleep(2500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        conn.close();
        Log.i(TAG, "=== MODE SWITCH DONE ===");
    }
}
