package com.lamivpn.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ProxyInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import androidx.core.app.NotificationCompat;

import java.io.IOException;
import java.util.Locale;

public class LamiVpnService extends VpnService {
    public static final String ACTION_CONNECT = "com.lamivpn.app.ACTION_CONNECT";
    public static final String ACTION_DISCONNECT = "com.lamivpn.app.ACTION_DISCONNECT";
    public static final String EXTRA_CONFIG_JSON = "extra_config_json";

    public static final String BROADCAST_STATE = "com.lamivpn.app.BROADCAST_STATE";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_MESSAGE = "message";
    public static final String EXTRA_BYTES_UP = "bytes_up";
    public static final String EXTRA_BYTES_DOWN = "bytes_down";
    public static final String EXTRA_LATENCY_MS = "latency_ms";
    public static final String EXTRA_ELAPSED_SEC = "elapsed_sec";

    public static final String STATE_DISCONNECTED = "DISCONNECTED";
    public static final String STATE_CONNECTING = "CONNECTING";
    public static final String STATE_CONNECTED = "CONNECTED";
    public static final String STATE_ERROR = "ERROR";

    private static final String CHANNEL_ID = "lami_vpn_channel";
    private static final int NOTIFICATION_ID = 701;

    private static volatile String currentState = STATE_DISCONNECTED;
    private static volatile String currentMessage = "غير متصل";

    private ParcelFileDescriptor vpnInterface;
    private LocalTlsTunnelProxy tunnelProxy;
    private Thread workerThread;
    private volatile boolean stopping = false;
    private long connectedAtMs = 0;
    private long lastLatencyMs = -1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            if (STATE_CONNECTED.equals(currentState)) {
                long elapsedSec = Math.max(0, (System.currentTimeMillis() - connectedAtMs) / 1000L);
                long up = tunnelProxy != null ? tunnelProxy.getBytesUp() : 0;
                long down = tunnelProxy != null ? tunnelProxy.getBytesDown() : 0;
                broadcastState(STATE_CONNECTED, currentMessage, up, down, lastLatencyMs, elapsedSec);
                updateNotification("متصل • " + formatDuration(elapsedSec));
                handler.postDelayed(this, 1000);
            }
        }
    };

    public static String getCurrentState() {
        return currentState;
    }

    public static String getCurrentMessage() {
        return currentMessage;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_DISCONNECT.equals(action)) {
            disconnect("تم قطع الاتصال");
            return START_NOT_STICKY;
        }
        if (ACTION_CONNECT.equals(action)) {
            String configJson = intent.getStringExtra(EXTRA_CONFIG_JSON);
            if (configJson == null || configJson.isEmpty()) {
                broadcastState(STATE_ERROR, "ما كاين تا كونفيج محمل", 0, 0, -1, 0);
                stopSelf();
                return START_NOT_STICKY;
            }
            try {
                BdnetConfig cfg = BdnetConfig.fromStorageJson(configJson);
                startConnection(cfg);
            } catch (Exception e) {
                VpnLogStore.add("Config error: " + e.getMessage());
                broadcastState(STATE_ERROR, "خطأ في قراءة الكونفيج", 0, 0, -1, 0);
                stopSelf();
            }
        }
        return START_STICKY;
    }

    private void startConnection(BdnetConfig cfg) {
        if (!cfg.hasServer()) {
            String msg = "هاد الكونفيج (" + cfg.friendlyName + ") ما فيهش Host/Port ديال السيرفر (isAutoSelect=true). دخل السيرفر ديالك في الإعدادات الأول.";
            VpnLogStore.add("⚠ " + msg);
            broadcastState(STATE_ERROR, msg, 0, 0, -1, 0);
            stopSelf();
            return;
        }

        stopping = false;
        startForegroundCompat("جاري الاتصال بـ " + cfg.host + "...");
        broadcastState(STATE_CONNECTING, "جاري إنشاء نفق TLS/SNI...", 0, 0, -1, 0);

        if (workerThread != null && workerThread.isAlive()) {
            workerThread.interrupt();
        }
        workerThread = new Thread(() -> connectWithConfig(cfg), "LamiVpnWorker");
        workerThread.start();
    }

    private void connectWithConfig(BdnetConfig cfg) {
        VpnLogStore.add("────────────────────────");
        VpnLogStore.add("بدء الاتصال باستعمال: " + cfg.friendlyName);
        VpnLogStore.add("الطريقة: " + cfg.getEffectiveMethodLabel() + " | " + cfg.getTlsLabel());
        VpnLogStore.add("السيرفر: " + cfg.host + ":" + cfg.getPortInt());
        if (cfg.sni != null && !cfg.sni.isEmpty()) {
            VpnLogStore.add("SNI / Bug Host: " + cfg.sni);
        }
        VpnLogStore.add("Allow Insecure: " + cfg.allowInsecure + " | Host Resolve: " + cfg.isHostResolve);

        try {
            if (tunnelProxy != null) {
                tunnelProxy.stop();
            }
            tunnelProxy = new LocalTlsTunnelProxy(cfg, this::protect);

            VpnLogStore.add("جاري اختبار TLS handshake مع السيرفر...");
            LocalTlsTunnelProxy.HandshakeResult hs = tunnelProxy.verifyUpstreamHandshake();
            lastLatencyMs = hs.latencyMs;
            VpnLogStore.add("✓ نجح الاتصال: " + hs.protocol + " / " + hs.cipherSuite);
            VpnLogStore.add("IP: " + hs.resolvedIp + " | Latency: " + hs.latencyMs + " ms");

            if (stopping) {
                return;
            }

            tunnelProxy.start(10808);
            int localPort = tunnelProxy.getLocalPort();
            VpnLogStore.add("Local Tunnel Proxy شغال على 127.0.0.1:" + localPort);

            Builder builder = new Builder()
                    .setSession("lami vpn")
                    .setMtu(1500)
                    .addAddress("10.10.10.2", 32)
                    .addRoute("0.0.0.0", 0);

            String dns = (cfg.customDns == null || cfg.customDns.trim().isEmpty()) ? "1.1.1.1" : cfg.customDns.trim();
            try {
                builder.addDnsServer(dns);
                builder.addDnsServer("8.8.8.8");
            } catch (Exception ignored) {
                builder.addDnsServer("1.1.1.1");
            }

            try {
                builder.addDisallowedApplication(getPackageName());
            } catch (Exception ignored) {
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", localPort));
                VpnLogStore.add("تم ربط HTTP Proxy مع Android VpnService (API 29+)");
            } else {
                VpnLogStore.add("تنبيه: جهازك أقدم من Android 10، Proxy متاح على 127.0.0.1:" + localPort);
            }

            vpnInterface = builder.establish();
            if (vpnInterface == null) {
                throw new IOException("تم رفض إذن VPN من النظام");
            }

            connectedAtMs = System.currentTimeMillis();
            String msg = "متصل • " + hs.protocol + " (" + hs.latencyMs + "ms)";
            broadcastState(STATE_CONNECTED, msg, 0, 0, hs.latencyMs, 0);
            updateNotification(msg);
            handler.postDelayed(statsTicker, 1000);
            VpnLogStore.add("✓ تم فتح القفل — lami vpn متصل بنجاح!");

            // Keep service alive until disconnected
            while (!stopping && !Thread.currentThread().isInterrupted()) {
                Thread.sleep(500);
            }
        } catch (InterruptedException ignored) {
            // Normal disconnect
        } catch (Exception e) {
            if (!stopping) {
                String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                VpnLogStore.add("✗ فشل الاتصال: " + err);
                cleanupTunnel();
                broadcastState(STATE_ERROR, "فشل الاتصال: " + err, 0, 0, -1, 0);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }
    }

    private void disconnect(String reason) {
        stopping = true;
        handler.removeCallbacks(statsTicker);
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        cleanupTunnel();
        VpnLogStore.add(reason);
        broadcastState(STATE_DISCONNECTED, reason, 0, 0, -1, 0);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void cleanupTunnel() {
        if (tunnelProxy != null) {
            tunnelProxy.stop();
            tunnelProxy = null;
        }
        if (vpnInterface != null) {
            try {
                vpnInterface.close();
            } catch (IOException ignored) {
            }
            vpnInterface = null;
        }
    }

    @Override
    public void onRevoke() {
        disconnect("تم إلغاء إذن VPN من طرف النظام");
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopping = true;
        handler.removeCallbacks(statsTicker);
        cleanupTunnel();
        super.onDestroy();
    }

    private void broadcastState(String state, String message, long up, long down, long latencyMs, long elapsedSec) {
        currentState = state;
        currentMessage = message;
        Intent intent = new Intent(BROADCAST_STATE);
        intent.setPackage(getPackageName());
        intent.putExtra(EXTRA_STATE, state);
        intent.putExtra(EXTRA_MESSAGE, message);
        intent.putExtra(EXTRA_BYTES_UP, up);
        intent.putExtra(EXTRA_BYTES_DOWN, down);
        intent.putExtra(EXTRA_LATENCY_MS, latencyMs);
        intent.putExtra(EXTRA_ELAPSED_SEC, elapsedSec);
        sendBroadcast(intent);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Lami VPN Tunnel",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("حالة اتصال lami vpn");
            NotificationManager mgr = getSystemService(NotificationManager.class);
            if (mgr != null) {
                mgr.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(
                this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, LamiVpnService.class);
        stopIntent.setAction(ACTION_DISCONNECT);
        PendingIntent stopPi = PendingIntent.getService(
                this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_key)
                .setContentTitle("lami vpn")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(contentPi)
                .addAction(0, "قطع الاتصال", stopPi)
                .build();
    }

    private void startForegroundCompat(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void updateNotification(String text) {
        NotificationManager mgr = getSystemService(NotificationManager.class);
        if (mgr != null) {
            mgr.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    public static String formatDuration(long totalSeconds) {
        long h = totalSeconds / 3600;
        long m = (totalSeconds % 3600) / 60;
        long s = totalSeconds % 60;
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
    }
}
