package app.sitr.local.test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Emulator-only probes on the ordinary app route. No VPN exclusions, logs or configurable targets. */
final class RouteLabChecks {
    private static final String IP = "8.8.8.8", HOST = "dns.google";
    private static final int TIMEOUT = 2400;
    private static final byte[] QUESTION = {
            0,0, 1,0, 0,1, 0,0, 0,0, 0,0,
            10,'b','a','d','e','x','a','m','p','l','e',3,'c','o','m',0,0,1,0,1
    };

    private RouteLabChecks() {}

    static String ltr(String value) {
        return "\u2066" + value + "\u2069";
    }

    static String run() {
        if (!MarkerVpnActivity.labDevice()) return "هذا الاختبار متاح على المحاكي فقط.";
        String[] labels = {"HTTPS 204", "UDP 53", "TCP 53", "DoT 853", "DoH 443"};
        List<Callable<String>> checks = Arrays.asList(RouteLabChecks::control, RouteLabChecks::udp,
                RouteLabChecks::tcp, () -> encrypted(853), () -> encrypted(443));
        ExecutorService pool = Executors.newFixedThreadPool(checks.size());
        try {
            List<Future<String>> results = pool.invokeAll(checks, 9, TimeUnit.SECONDS);
            StringBuilder report = new StringBuilder();
            for (int i = 0; i < results.size(); i++) {
                if (i > 0) report.append("\n\n");
                report.append(ltr(labels[i])).append("  ·  ");
                try {
                    report.append(results.get(i).get());
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException e) {
                    report.append("النتيجة غير حاسمة");
                }
            }
            return report.append("\n\nغياب الرد وحده لا يثبت الحجب. يعرض فحص ")
                    .append(ltr("DoH")).append(" حالة الاتصال فقط، دون قراءة جواب النطاق.").toString();
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return "أُلغي اختبار المسارات.";
        } finally {
            pool.shutdownNow();
        }
    }

    private static String control() throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection)
                new URL("https://www.google.com/generate_204").openConnection();
        try {
            connection.setConnectTimeout(3500);
            connection.setReadTimeout(3500);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            int status = connection.getResponseCode();
            return status == 204 ? "نجح فحص الاتصال" :
                    status < 0 ? "رد غير صالح" : "استجابة " + ltr("HTTP " + status);
        } catch (IOException failed) {
            return "تعذّر فحص الاتصال";
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] query() {
        byte[] data = QUESTION.clone();
        int id = ThreadLocalRandom.current().nextInt(1, 65536);
        data[0] = (byte)(id >>> 8);
        data[1] = (byte)id;
        return data;
    }

    private static String classify(byte[] q, byte[] reply, int length) {
        if (length < q.length || q[0] != reply[0] || q[1] != reply[1]
                || (reply[2] & 0xfa) != 0x80 || reply[4] != 0 || reply[5] != 1) return "رد " + ltr("DNS") + " غير صالح";
        for (int i = 12; i < q.length; i++) if (reply[i] != q[i]) return "الرد لسؤال آخر";
        int code = reply[3] & 15;
        boolean records = reply[6] != 0 || reply[7] != 0;
        if (code == 3 && !records) return "النطاق غير موجود " + ltr("(NXDOMAIN)");
        if (code == 0) return records ? "وردت سجلات " + ltr("(ANSWER)") : "رد فارغ";
        return "رمز الرد " + ltr("rcode " + code);
    }

    private static String udp() {
        byte[] q = query();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(new InetSocketAddress(IP, 53));
            socket.setSoTimeout(TIMEOUT);
            socket.send(new DatagramPacket(q, q.length));
            DatagramPacket incoming = new DatagramPacket(new byte[4096], 4096);
            socket.receive(incoming);
            return classify(q, incoming.getData(), incoming.getLength());
        } catch (SocketTimeoutException timeout) {
            return "انتهت المهلة";
        } catch (IOException failed) {
            return "لم يصل رد";
        }
    }

    private static String tcp() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(IP, 53), TIMEOUT);
            socket.setSoTimeout(TIMEOUT);
            return framed(socket);
        } catch (SocketTimeoutException timeout) {
            return "انتهت المهلة";
        } catch (IOException failed) {
            return "لم يصل رد";
        }
    }

    private static String framed(Socket socket) throws IOException {
        byte[] q = query();
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        out.writeShort(q.length);
        out.write(q);
        out.flush();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        int n = in.readUnsignedShort();
        if (n < q.length || n > 4096) return "حجم الرد غير صالح";
        byte[] reply = new byte[n];
        in.readFully(reply);
        return classify(q, reply, n);
    }

    private static String encrypted(int port) {
        boolean connected = false;
        boolean verified = false;
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(IP, port), TIMEOUT);
            connected = true;
            plain.setSoTimeout(TIMEOUT);
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket tls = (SSLSocket) factory.createSocket(plain, HOST, port, true)) {
                tls.setSoTimeout(TIMEOUT);
                SSLParameters p = tls.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");
                p.setServerNames(java.util.Collections.singletonList(new SNIHostName(HOST)));
                tls.setSSLParameters(p);
                tls.startHandshake();
                verified = true;
                if (port == 853) return "اتصال مشفّر، " + framed(tls);
                String header = "POST /dns-query HTTP/1.1\r\nHost: dns.google\r\n"
                        + "Accept: application/dns-message\r\nContent-Type: application/dns-message\r\n"
                        + "Connection: close\r\nContent-Length: " + QUESTION.length + "\r\n\r\n";
                DataOutputStream out = new DataOutputStream(tls.getOutputStream());
                out.write(header.getBytes(StandardCharsets.US_ASCII));
                out.write(QUESTION);
                out.flush();
                byte[] status = new byte[12];
                new DataInputStream(tls.getInputStream()).readFully(status);
                String line = new String(status, StandardCharsets.US_ASCII);
                return line.matches("HTTP/1\\.[01] [0-9]{3}") ? "استجابة " + ltr("HTTP " + line.substring(9))
                        : "اتصال مشفّر، رد " + ltr("HTTP") + " غير صالح";
            }
        } catch (IOException failed) {
            if (verified) return "اتصال " + ltr("TLS") + " بلا رد";
            return connected ? "تعذّر تأمين الاتصال عبر " + ltr("TLS") : "تعذّر الاتصال";
        }
    }
}
