package app.sitr.local.test;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;

import java.io.FileDescriptor;
import java.io.IOException;

/** Only 198.51.100.53/32 enters the tunnel. No sockets, upstream resolvers or forwarding. */
public final class MarkerVpnService extends VpnService {
    static final String START = "app.sitr.local.test.START_LAB";
    static final String STOP = "app.sitr.local.test.STOP_LAB";
    private static final String CHANNEL = "dns-lab";
    private static final byte[] MARKER = {7,'e','x','a','m','p','l','e',3,'o','r','g',0};
    private static final byte[] CANARY = {10,'b','a','d','e','x','a','m','p','l','e',3,'c','o','m',0};
    private static final byte[] PROVIDER = "\021family-filter-dns\015cleanbrowsing\003org\000".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] PROVIDER_IP = {(byte)185,(byte)228,(byte)168,(byte)168};
    static volatile int bootstraps;
    private static final byte[] A = {(byte)192, 0, 2, 42};
    private static final byte[] AAAA = {32, 1, 13, (byte)184, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 66};
    static volatile long until;
    static volatile int v4, v6;
    static volatile int packets, replies;
    private volatile boolean closed;
    private ParcelFileDescriptor tunnel;

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && STOP.equals(intent.getAction())) {
            releaseTunnel();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (tunnel != null) return START_NOT_STICKY;
        if (intent == null || !START.equals(intent.getAction()) || !MarkerVpnActivity.labDevice()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager notices = getSystemService(NotificationManager.class);
        notices.createNotificationChannel(new NotificationChannel(CHANNEL,
                "مختبر الشبكة", NotificationManager.IMPORTANCE_LOW));
        PendingIntent screen = PendingIntent.getActivity(this, 0,
                new Intent(this, MarkerVpnActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(707, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("سِتر · مختبر الشبكة")
                .setContentText("اتصال \u2066VPN\u2069 مؤقت على المحاكي. افتح المختبر لإيقافه.").setContentIntent(screen)
                .setOngoing(true).build());
        try {
            if (prepare(this) == null) {
                tunnel = new Builder().setSession("سِتر · مختبر الشبكة").setConfigureIntent(screen)
                        .setMtu(1500).setBlocking(false).setMetered(false)
                        .addAddress("198.51.100.1", 32)
                        .addDnsServer("198.51.100.53").addRoute("198.51.100.53", 32)
                        .allowFamily(OsConstants.AF_INET6).establish();
            }
        } catch (RuntimeException unavailable) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (tunnel == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        until = SystemClock.elapsedRealtime() + 180_000;
        packets = replies = v4 = v6 = bootstraps = 0;
        logCounts();
        FileDescriptor fd = tunnel.getFileDescriptor();
        new Thread(() -> serve(fd), "SitrDnsLab").start();
        return START_NOT_STICKY;
    }

    private void serve(FileDescriptor fd) {
        StructPollfd p = new StructPollfd();
        p.fd = fd;
        p.events = (short) OsConstants.POLLIN;
        StructPollfd[] fds = {p};
        byte[] packet = new byte[1500];
        try {
            while (!closed && SystemClock.elapsedRealtime() < until) {
                if (Os.poll(fds, 500) == 0) continue;
                if (closed || (p.revents & OsConstants.POLLIN) == 0) break;
                int size = Os.read(fd, packet, 0, packet.length);
                if (size <= 0) break;
                packets++;
                int length = reply(packet, size);
                if (length == 0 || closed || Os.write(fd, packet, 0, length) != length) continue;
                replies++;
                if (word(packet, 34) == 1 && packet[40] == 16) {
                    bootstraps++;
                    Log.i("SitrDnsLab","Private DNS bootstrap answers " + bootstraps);
                } else if (word(packet, 34) == 1) {
                    if (word(packet, 41 + (packet[40] & 255) + 5) == 1) v4++; else v6++;
                    logCounts();
                }
            }
        } catch (IOException | ErrnoException ignored) {
            // Any tunnel failure ends the test. Do not log packets or queries.
        } finally {
            if (!closed) getMainExecutor().execute(() -> { releaseTunnel(); stopSelf(); });
        }
    }

    private static void logCounts() {
        Log.i("SitrDnsLab", "marker A=" + v4 + " AAAA=" + v6);
    }

    /** IPv4 UDP carries both A and AAAA lookups. All answers have zero TTL. */
    static int reply(byte[] b, int n) {
        if (n < 45 || n > b.length || b[0] != 0x45 || b[9] != 17 || word(b, 2) != n
                || (word(b, 6) & 0x3fff) != 0 || word(b, 16) != 0xc633 || word(b, 18) != 0x6435
                || word(b, 22) != 53 || word(b, 24) != n - 20 || (b[30] & 0xf8) != 0
                || word(b, 32) != 1) return 0;
        int end = 40;
        while (end < n && b[end] != 0) {
            int length = b[end++] & 255;
            if (length > 63) return 0;
            end += length;
        }
        if (end + 5 > n || end - 40 > 254 || word(b, end + 3) != 1) return 0;
        boolean marker = matches(b,end,MARKER) || matches(b,end,CANARY);
        boolean provider = matches(b,end,PROVIDER);
        int type = word(b, end + 1);
        byte[] value = marker && type == 1 ? A : marker && type == 28 ? AAAA :
                provider && type == 1 ? PROVIDER_IP : null;
        int out = end + 5;
        put(b, 30, 0x8080 | (word(b, 30) & 0x100) | (marker || provider ? 0 : 2));
        put(b, 34, value == null ? 0 : 1);
        put(b, 36, 0);
        put(b, 38, 0);
        if (value != null) {
            if (out + 12 + value.length > b.length) return 0;
            put(b, out, 0xc00c);
            put(b, out + 2, type);
            put(b, out + 4, 1);
            put(b, out + 6, 0);
            put(b, out + 8, 0);
            put(b, out + 10, value.length);
            System.arraycopy(value, 0, b, out + 12, value.length);
            out += 12 + value.length;
        }
        for (int i = 12; i < 16; i++) {
            byte tmp = b[i];
            b[i] = b[i + 4];
            b[i + 4] = tmp;
        }
        put(b, 22, word(b, 20));
        put(b, 20, 53);
        put(b, 24, out - 20);
        put(b, 26, 0); // UDP checksum optional for IPv4
        put(b, 2, out);
        b[8] = 64;
        put(b, 10, 0);
        int sum = 0;
        for (int i = 0; i < 20; i += 2) sum += word(b, i);
        while (sum > 65535) sum = (sum & 65535) + (sum >>> 16);
        put(b, 10, ~sum);
        return out;
    }

    private static boolean matches(byte[] b, int end, byte[] expected) {
        if (end - 40 + 1 != expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            int c = b[40 + i] & 255;
            if ((c >= 'A' && c <= 'Z' ? c + 32 : c) != expected[i]) return false;
        }
        return true;
    }
    private static int word(byte[] b, int i) { return ((b[i] & 255) << 8) | (b[i + 1] & 255); }

    private static void put(byte[] b, int i, int n) {
        b[i] = (byte)(n >>> 8);
        b[i + 1] = (byte)n;
    }

    @Override public void onRevoke() { releaseTunnel(); stopSelf(); }

    @Override public void onDestroy() {
        releaseTunnel();
        super.onDestroy();
    }

    private synchronized void releaseTunnel() {
        if (closed) return;
        closed = true;
        until = 0;
        if (tunnel != null) try { tunnel.close(); } catch (IOException ignored) {}
        stopForeground(STOP_FOREGROUND_REMOVE);
    }
}
