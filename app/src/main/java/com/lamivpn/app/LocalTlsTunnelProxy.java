package com.lamivpn.app;

import android.annotation.SuppressLint;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Local HTTP/HTTPS proxy forwarding traffic through a real TLS/SSL socket configured
 * from a BdnetConfig (SNI, TLS version, allowInsecure, DNS resolution, optional payload).
 */
public class LocalTlsTunnelProxy {
    public interface SocketProtector {
        boolean protectSocket(Socket socket);
    }

    public static class HandshakeResult {
        public final String protocol;
        public final String cipherSuite;
        public final String resolvedIp;
        public final long latencyMs;

        public HandshakeResult(String protocol, String cipherSuite, String resolvedIp, long latencyMs) {
            this.protocol = protocol;
            this.cipherSuite = cipherSuite;
            this.resolvedIp = resolvedIp;
            this.latencyMs = latencyMs;
        }
    }

    private final BdnetConfig config;
    private final SocketProtector protector;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong bytesUp = new AtomicLong(0);
    private final AtomicLong bytesDown = new AtomicLong(0);

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private int localPort = 0;

    public LocalTlsTunnelProxy(BdnetConfig config, SocketProtector protector) {
        this.config = config;
        this.protector = protector;
    }

    public int getLocalPort() {
        return localPort;
    }

    public long getBytesUp() {
        return bytesUp.get();
    }

    public long getBytesDown() {
        return bytesDown.get();
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * Performs a real TLS/SNI handshake against the configured server host:port to verify
     * connectivity before bringing the VPN interface up.
     */
    public HandshakeResult verifyUpstreamHandshake() throws Exception {
        long start = System.currentTimeMillis();
        try (Socket sock = openUpstreamSocket(8000)) {
            long latency = System.currentTimeMillis() - start;
            if (sock instanceof SSLSocket) {
                SSLSession session = ((SSLSocket) sock).getSession();
                String ip = sock.getInetAddress() != null ? sock.getInetAddress().getHostAddress() : config.host;
                return new HandshakeResult(session.getProtocol(), session.getCipherSuite(), ip, latency);
            }
            String ip = sock.getInetAddress() != null ? sock.getInetAddress().getHostAddress() : config.host;
            return new HandshakeResult("TCP", "PLAIN", ip, latency);
        }
    }

    public void start(int preferredPort) throws IOException {
        if (running.getAndSet(true)) {
            return;
        }
        try {
            serverSocket = new ServerSocket(preferredPort, 64, InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            serverSocket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        }
        localPort = serverSocket.getLocalPort();
        executor = Executors.newCachedThreadPool();
        executor.execute(this::acceptLoop);
    }

    public void stop() {
        running.set(false);
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private void acceptLoop() {
        while (running.get() && serverSocket != null && !serverSocket.isClosed()) {
            try {
                Socket client = serverSocket.accept();
                if (executor != null && !executor.isShutdown()) {
                    executor.execute(() -> handleClient(client));
                } else {
                    client.close();
                }
            } catch (IOException e) {
                if (running.get()) {
                    VpnLogStore.add("Proxy accept error: " + e.getMessage());
                }
            }
        }
    }

    private void handleClient(Socket client) {
        Socket upstream = null;
        try {
            client.setSoTimeout(30000);
            BufferedInputStream clientIn = new BufferedInputStream(client.getInputStream());
            BufferedOutputStream clientOut = new BufferedOutputStream(client.getOutputStream());

            String firstLine = readAsciiLine(clientIn);
            if (firstLine == null || firstLine.isEmpty()) {
                return;
            }
            String[] parts = firstLine.split(" ");
            if (parts.length < 2) {
                return;
            }
            String method = parts[0];
            String target = parts[1];

            // Read remaining client HTTP headers
            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
            headerBuf.write((firstLine + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            String line;
            while ((line = readAsciiLine(clientIn)) != null && !line.isEmpty()) {
                headerBuf.write((line + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            }
            headerBuf.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));

            upstream = openUpstreamSocket(12000);
            OutputStream upOut = upstream.getOutputStream();
            InputStream upIn = upstream.getInputStream();

            if ("CONNECT".equalsIgnoreCase(method)) {
                // Inject custom payload if configured; otherwise forward standard CONNECT
                if (config.payload != null && !config.payload.trim().isEmpty()) {
                    String expanded = expandPayload(config.payload, target);
                    byte[] payloadBytes = expanded.getBytes(StandardCharsets.ISO_8859_1);
                    upOut.write(payloadBytes);
                    upOut.flush();
                    bytesUp.addAndGet(payloadBytes.length);
                } else {
                    byte[] req = headerBuf.toByteArray();
                    upOut.write(req);
                    upOut.flush();
                    bytesUp.addAndGet(req.length);
                }
            } else {
                byte[] req = headerBuf.toByteArray();
                upOut.write(req);
                upOut.flush();
                bytesUp.addAndGet(req.length);
            }

            Socket finalClient = client;
            Socket finalUpstream = upstream;
            Thread t1 = new Thread(() -> relay(clientIn, upOut, bytesUp, finalClient, finalUpstream));
            Thread t2 = new Thread(() -> relay(upIn, clientOut, bytesDown, finalUpstream, finalClient));
            t1.start();
            t2.start();
            t1.join();
            t2.join();
        } catch (Exception e) {
            // Keep per-socket transient disconnects quiet unless severe
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
        }
    }

    private void relay(InputStream in, OutputStream out, AtomicLong counter, Socket src, Socket dst) {
        byte[] buf = new byte[16384];
        try {
            int n;
            while (running.get() && (n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
                counter.addAndGet(n);
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(src);
            closeQuietly(dst);
        }
    }

    private Socket openUpstreamSocket(int timeoutMs) throws Exception {
        String host = config.host.trim();
        int port = config.getPortInt();
        String targetIp = host;
        if (config.isHostResolve) {
            targetIp = InetAddress.getByName(host).getHostAddress();
        }

        Socket raw = new Socket();
        if (protector != null) {
            protector.protectSocket(raw);
        }
        raw.connect(new InetSocketAddress(targetIp, port), timeoutMs);
        raw.setSoTimeout(timeoutMs);

        boolean useTls = config.method == null
                || config.method.toLowerCase().contains("ssl")
                || config.method.toLowerCase().contains("tls");
        if (!useTls) {
            return raw;
        }

        SSLSocketFactory factory = createSslSocketFactory(config.allowInsecure);
        String sniHost = (config.sni != null && !config.sni.trim().isEmpty())
                ? config.sni.trim()
                : (config.isHostSni ? host : host);

        SSLSocket ssl = (SSLSocket) factory.createSocket(raw, sniHost, port, true);
        SSLParameters params = ssl.getSSLParameters();
        if (!sniHost.isEmpty()) {
            try {
                params.setServerNames(Collections.singletonList(new SNIHostName(sniHost)));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if ("3".equals(config.tlsVersion) || "1.3".equals(config.tlsVersion)) {
            ssl.setEnabledProtocols(filterProtocols(ssl.getSupportedProtocols(), new String[]{"TLSv1.3", "TLSv1.2"}));
        } else if ("2".equals(config.tlsVersion) || "1.2".equals(config.tlsVersion)) {
            ssl.setEnabledProtocols(filterProtocols(ssl.getSupportedProtocols(), new String[]{"TLSv1.2"}));
        }
        ssl.setSSLParameters(params);
        ssl.startHandshake();
        return ssl;
    }

    private String[] filterProtocols(String[] supported, String[] desired) {
        java.util.List<String> ok = new java.util.ArrayList<>();
        for (String d : desired) {
            for (String s : supported) {
                if (s.equals(d)) {
                    ok.add(d);
                    break;
                }
            }
        }
        return ok.isEmpty() ? supported : ok.toArray(new String[0]);
    }

    private SSLSocketFactory createSslSocketFactory(boolean allowInsecure) throws Exception {
        if (!allowInsecure) {
            return (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
        @SuppressLint("CustomX509TrustManager")
        TrustManager[] trustAll = new TrustManager[]{
                new X509TrustManager() {
                    @SuppressLint("TrustAllX509TrustManager")
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                    }

                    @SuppressLint("TrustAllX509TrustManager")
                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, trustAll, new SecureRandom());
        return ctx.getSocketFactory();
    }

    private String expandPayload(String template, String target) {
        String host = target;
        String port = "443";
        int colon = target.lastIndexOf(':');
        if (colon > 0) {
            host = target.substring(0, colon);
            port = target.substring(colon + 1);
        }
        return template
                .replace("[crlf]", "\r\n")
                .replace("[lf]", "\n")
                .replace("[cr]", "\r")
                .replace("[host_port]", target)
                .replace("[host]", host)
                .replace("[port]", port)
                .replace("[sni]", config.sni == null ? "" : config.sni.trim())
                .replace("[protocol]", "HTTP/1.1");
    }

    private String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        boolean gotAny = false;
        while ((b = in.read()) != -1) {
            gotAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
            }
        }
        if (!gotAny && baos.size() == 0) {
            return null;
        }
        return baos.toString("ISO-8859-1");
    }

    private void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
