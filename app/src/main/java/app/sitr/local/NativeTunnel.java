package app.sitr.local;

/** In-process Go netstack. Each outbound socket is protected before it connects. */
final class NativeTunnel {
    private static volatile DnsVpnService service;
    private static volatile boolean loaded;
    private NativeTunnel() {}
    static void load(DnsVpnService instance) {
        if (!loaded) {
            System.loadLibrary("sitr");
            loaded = true;
        }
        service = instance;
    }
    static void release(DnsVpnService instance) {
        if (service == instance) {
            service = null;
            if (loaded) stop();
        }
    }
    static boolean active() { return loaded && service != null && alive(); }
    static void networkChanged() { if (active()) changed(); }
    static native boolean start(int fd);
    private static native boolean alive();
    private static native void stop();
    private static native void changed();

    private static boolean excludeSocket(int fd) {
        DnsVpnService current = service;
        return current != null && current.bindFlow(fd);
    }
    private static byte[] resolve(byte[] question) {
        DnsVpnService current = service;
        return current == null ? null : current.forwardDns(question);
    }
}
