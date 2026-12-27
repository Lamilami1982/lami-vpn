package com.lamivpn.app;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class MainActivity extends AppCompatActivity implements VpnLogStore.Listener {
    private static final String PREFS_NAME = "lami_vpn_prefs";
    private static final String KEY_ACTIVE_CONFIG = "active_config_json";
    private static final String DEFAULT_ASSET = "abdo New.bdnet";

    private BdnetConfig activeConfig = new BdnetConfig();
    private String currentState = LamiVpnService.STATE_DISCONNECTED;
    private ObjectAnimator pulseAnimator;

    // Navigation & tabs
    private BottomNavigationView bottomNav;
    private View tabHome, tabConfig, tabLogs;

    // Home views
    private FrameLayout btnConnectContainer;
    private TextView tvConnectAction, tvStatusText, tvStatusDetail, tvProtocolPill;
    private TextView tvDuration, tvBytesDown, tvBytesUp, tvLatency;
    private TextView tvConfigFileBadge, tvSumName, tvSumMethod, tvSumSni, tvSumServer;
    private LinearLayout cardServerWarning;

    // Config views
    private TextInputEditText etName, etHost, etPort, etSni, etMethod, etDns, etPayload;
    private MaterialSwitch swTls13, swAllowInsecure, swHostResolve;

    // Logs views
    private TextView tvLogs;
    private ScrollView scrollLogs;

    private final ActivityResultLauncher<Intent> vpnPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK) {
                    launchVpnService();
                } else {
                    Toast.makeText(this, "تم رفض إذن VPN", Toast.LENGTH_SHORT).show();
                }
            });

    private final ActivityResultLauncher<Intent> importFileLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        importBdnetFromUri(uri);
                    }
                }
            });

    private final ActivityResultLauncher<Intent> exportFileLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        exportBdnetToUri(uri);
                    }
                }
            });

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String state = intent.getStringExtra(LamiVpnService.EXTRA_STATE);
            String message = intent.getStringExtra(LamiVpnService.EXTRA_MESSAGE);
            long up = intent.getLongExtra(LamiVpnService.EXTRA_BYTES_UP, 0);
            long down = intent.getLongExtra(LamiVpnService.EXTRA_BYTES_DOWN, 0);
            long latency = intent.getLongExtra(LamiVpnService.EXTRA_LATENCY_MS, -1);
            long elapsed = intent.getLongExtra(LamiVpnService.EXTRA_ELAPSED_SEC, 0);
            applyVpnState(state, message, up, down, latency, elapsed);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        bindViews();
        loadInitialConfig();
        handleIncomingIntent(getIntent());
        setupListeners();
        renderConfigToUi();
        requestNotificationPermissionIfNeeded();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(LamiVpnService.BROADCAST_STATE);
        ContextCompat.registerReceiver(this, stateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        VpnLogStore.addListener(this);
        refreshLogs();
        applyVpnState(LamiVpnService.getCurrentState(), LamiVpnService.getCurrentMessage(), 0, 0, -1, 0);
    }

    @Override
    protected void onStop() {
        super.onStop();
        try {
            unregisterReceiver(stateReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        VpnLogStore.removeListener(this);
        stopPulse();
    }

    private void bindViews() {
        bottomNav = findViewById(R.id.bottomNav);
        tabHome = findViewById(R.id.tabHome);
        tabConfig = findViewById(R.id.tabConfig);
        tabLogs = findViewById(R.id.tabLogs);

        btnConnectContainer = findViewById(R.id.btnConnectContainer);
        tvConnectAction = findViewById(R.id.tvConnectAction);
        tvStatusText = findViewById(R.id.tvStatusText);
        tvStatusDetail = findViewById(R.id.tvStatusDetail);
        tvProtocolPill = findViewById(R.id.tvProtocolPill);

        tvDuration = findViewById(R.id.tvDuration);
        tvBytesDown = findViewById(R.id.tvBytesDown);
        tvBytesUp = findViewById(R.id.tvBytesUp);
        tvLatency = findViewById(R.id.tvLatency);

        tvConfigFileBadge = findViewById(R.id.tvConfigFileBadge);
        tvSumName = findViewById(R.id.tvSumName);
        tvSumMethod = findViewById(R.id.tvSumMethod);
        tvSumSni = findViewById(R.id.tvSumSni);
        tvSumServer = findViewById(R.id.tvSumServer);
        cardServerWarning = findViewById(R.id.cardServerWarning);

        etName = findViewById(R.id.etName);
        etHost = findViewById(R.id.etHost);
        etPort = findViewById(R.id.etPort);
        etSni = findViewById(R.id.etSni);
        etMethod = findViewById(R.id.etMethod);
        etDns = findViewById(R.id.etDns);
        etPayload = findViewById(R.id.etPayload);
        swTls13 = findViewById(R.id.swTls13);
        swAllowInsecure = findViewById(R.id.swAllowInsecure);
        swHostResolve = findViewById(R.id.swHostResolve);

        tvLogs = findViewById(R.id.tvLogs);
        scrollLogs = findViewById(R.id.scrollLogs);
    }

    private void setupListeners() {
        bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            tabHome.setVisibility(id == R.id.nav_home ? View.VISIBLE : View.GONE);
            tabConfig.setVisibility(id == R.id.nav_config ? View.VISIBLE : View.GONE);
            tabLogs.setVisibility(id == R.id.nav_logs ? View.VISIBLE : View.GONE);
            return true;
        });

        btnConnectContainer.setOnClickListener(v -> onConnectClicked());
        findViewById(R.id.btnFixServer).setOnClickListener(v -> bottomNav.setSelectedItemId(R.id.nav_config));
        findViewById(R.id.btnOpenConfigTab).setOnClickListener(v -> bottomNav.setSelectedItemId(R.id.nav_config));
        findViewById(R.id.btnImportQuick).setOnClickListener(v -> openImportPicker());
        findViewById(R.id.btnImportBdnet).setOnClickListener(v -> openImportPicker());
        findViewById(R.id.btnRestoreDefault).setOnClickListener(v -> {
            loadDefaultAssetConfig();
            saveActiveConfig();
            renderConfigToUi();
            Toast.makeText(this, "تم استرجاع abdo New.bdnet", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btnSaveConfig).setOnClickListener(v -> {
            readConfigFromInputs();
            saveActiveConfig();
            renderConfigToUi();
            Toast.makeText(this, "تم حفظ الإعدادات", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btnExportBdnet).setOnClickListener(v -> {
            readConfigFromInputs();
            saveActiveConfig();
            openExportPicker();
        });
        findViewById(R.id.btnCopyLogs).setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("lami vpn logs", VpnLogStore.asText()));
                Toast.makeText(this, "تم نسخ السجل", Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.btnClearLogs).setOnClickListener(v -> VpnLogStore.clear());
    }

    private void onConnectClicked() {
        if (LamiVpnService.STATE_CONNECTED.equals(currentState)
                || LamiVpnService.STATE_CONNECTING.equals(currentState)) {
            Intent stop = new Intent(this, LamiVpnService.class);
            stop.setAction(LamiVpnService.ACTION_DISCONNECT);
            startService(stop);
            return;
        }

        readConfigFromInputs();
        saveActiveConfig();
        renderConfigToUi();

        if (!activeConfig.hasServer()) {
            new AlertDialog.Builder(this)
                    .setTitle("خاصك تدخل السيرفر")
                    .setMessage("ملف " + activeConfig.sourceFileName + " فيه إعدادات التشفير (SNI: "
                            + activeConfig.sni + " / " + activeConfig.getTlsLabel()
                            + ") ولكن ما فيهش Host و Port ديال السيرفر (isAutoSelect=true).\n\n"
                            + "دخل عنوان السيرفر (Host/IP) والمنفذ (Port) ديالك فتبويب الكونفيج باش يشتغل lami vpn.")
                    .setPositiveButton("فتح الإعدادات", (d, w) -> bottomNav.setSelectedItemId(R.id.nav_config))
                    .setNegativeButton("إلغاء", null)
                    .show();
            return;
        }

        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            vpnPermissionLauncher.launch(prep);
        } else {
            launchVpnService();
        }
    }

    private void launchVpnService() {
        try {
            Intent intent = new Intent(this, LamiVpnService.class);
            intent.setAction(LamiVpnService.ACTION_CONNECT);
            intent.putExtra(LamiVpnService.EXTRA_CONFIG_JSON, activeConfig.toStorageJson());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Exception e) {
            Toast.makeText(this, "خطأ: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void applyVpnState(String state, String message, long up, long down, long latencyMs, long elapsedSec) {
        if (state == null) {
            state = LamiVpnService.STATE_DISCONNECTED;
        }
        currentState = state;
        tvDuration.setText(LamiVpnService.formatDuration(elapsedSec));
        tvBytesUp.setText(formatBytes(up));
        tvBytesDown.setText(formatBytes(down));
        tvLatency.setText(latencyMs >= 0 ? (latencyMs + " ms") : "-- ms");

        if (LamiVpnService.STATE_CONNECTED.equals(state)) {
            stopPulse();
            btnConnectContainer.setBackgroundResource(R.drawable.bg_connect_connected);
            tvConnectAction.setText("قطع الاتصال");
            tvStatusText.setText("متصل — القفل مفتوح");
            tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_connected));
            tvStatusDetail.setText(message != null ? message : "الاتصال محمي عبر TLS/SNI");
        } else if (LamiVpnService.STATE_CONNECTING.equals(state)) {
            btnConnectContainer.setBackgroundResource(R.drawable.bg_connect_connecting);
            tvConnectAction.setText("إلغاء");
            tvStatusText.setText("جاري الاتصال...");
            tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.accent_gold));
            tvStatusDetail.setText(message != null ? message : "جاري فتح النفق...");
            startPulse();
        } else if (LamiVpnService.STATE_ERROR.equals(state)) {
            stopPulse();
            btnConnectContainer.setBackgroundResource(R.drawable.bg_connect_idle);
            tvConnectAction.setText("اتصال");
            tvStatusText.setText("تعذر الاتصال");
            tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_error));
            tvStatusDetail.setText(message != null ? message : "راجع السجل");
        } else {
            stopPulse();
            btnConnectContainer.setBackgroundResource(R.drawable.bg_connect_idle);
            tvConnectAction.setText("اتصال");
            tvStatusText.setText("غير متصل");
            tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            tvStatusDetail.setText(activeConfig.hasServer()
                    ? ("جاهز للاتصال بـ " + activeConfig.host + ":" + activeConfig.getPortInt())
                    : "دخل السيرفر فإعدادات الكونفيج باش تبدأ");
        }
    }

    private void startPulse() {
        if (pulseAnimator == null) {
            pulseAnimator = ObjectAnimator.ofFloat(btnConnectContainer, View.ALPHA, 1f, 0.72f);
            pulseAnimator.setDuration(700);
            pulseAnimator.setRepeatMode(ValueAnimator.REVERSE);
            pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
        }
        if (!pulseAnimator.isRunning()) {
            pulseAnimator.start();
        }
    }

    private void stopPulse() {
        if (pulseAnimator != null && pulseAnimator.isRunning()) {
            pulseAnimator.cancel();
        }
        btnConnectContainer.setAlpha(1f);
    }

    private void loadInitialConfig() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String saved = prefs.getString(KEY_ACTIVE_CONFIG, null);
        if (saved != null && !saved.isEmpty()) {
            try {
                activeConfig = BdnetConfig.fromStorageJson(saved);
                VpnLogStore.add("تم تحميل الكونفيج المحفوظ: " + activeConfig.friendlyName);
                return;
            } catch (Exception ignored) {
            }
        }
        loadDefaultAssetConfig();
        saveActiveConfig();
    }

    private void loadDefaultAssetConfig() {
        try (InputStream is = getAssets().open(DEFAULT_ASSET)) {
            String raw = readAllText(is);
            activeConfig = BdnetConfig.parse(raw, DEFAULT_ASSET);
            VpnLogStore.add("تم تحميل " + DEFAULT_ASSET + " المدمج بنجاح");
            VpnLogStore.add("Method: " + activeConfig.method + " | " + activeConfig.getTlsLabel() + " | SNI: " + activeConfig.sni);
            if (!activeConfig.hasServer()) {
                VpnLogStore.add("ملاحظة: الكونفيج ما فيهش Host/Port (isAutoSelect=" + activeConfig.isAutoSelect + ")");
            }
        } catch (Exception e) {
            VpnLogStore.add("تعذر تحميل الكونفيج الافتراضي: " + e.getMessage());
            activeConfig = new BdnetConfig();
        }
    }

    private void saveActiveConfig() {
        try {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(KEY_ACTIVE_CONFIG, activeConfig.toStorageJson())
                    .apply();
        } catch (Exception ignored) {
        }
    }

    private void renderConfigToUi() {
        tvProtocolPill.setText(activeConfig.getTlsLabel());
        tvConfigFileBadge.setText(activeConfig.sourceFileName);
        tvSumName.setText(activeConfig.friendlyName);
        tvSumMethod.setText(activeConfig.getEffectiveMethodLabel() + " • " + activeConfig.getTlsLabel());
        tvSumSni.setText(activeConfig.sni == null || activeConfig.sni.isEmpty() ? "غير محدد" : activeConfig.sni);
        if (activeConfig.hasServer()) {
            tvSumServer.setText(activeConfig.host + ":" + activeConfig.getPortInt());
            tvSumServer.setTextColor(ContextCompat.getColor(this, R.color.status_connected));
            cardServerWarning.setVisibility(View.GONE);
        } else {
            tvSumServer.setText("غير محدد (isAutoSelect)");
            tvSumServer.setTextColor(0xFFFCD34D);
            cardServerWarning.setVisibility(View.VISIBLE);
        }

        etName.setText(activeConfig.friendlyName);
        etHost.setText(activeConfig.host);
        etPort.setText(activeConfig.port);
        etSni.setText(activeConfig.sni);
        etMethod.setText(activeConfig.method);
        etDns.setText(activeConfig.customDns);
        etPayload.setText(activeConfig.payload);
        swTls13.setChecked("3".equals(activeConfig.tlsVersion) || "1.3".equals(activeConfig.tlsVersion));
        swAllowInsecure.setChecked(activeConfig.allowInsecure);
        swHostResolve.setChecked(activeConfig.isHostResolve);
    }

    private void readConfigFromInputs() {
        activeConfig.friendlyName = getText(etName, activeConfig.friendlyName);
        activeConfig.host = getText(etHost, "");
        activeConfig.port = getText(etPort, "");
        activeConfig.sni = getText(etSni, "");
        activeConfig.method = getText(etMethod, "ssl");
        activeConfig.customDns = getText(etDns, "1.1.1.1");
        activeConfig.payload = getText(etPayload, "");
        activeConfig.tlsVersion = swTls13.isChecked() ? "3" : "2";
        activeConfig.allowInsecure = swAllowInsecure.isChecked();
        activeConfig.isHostResolve = swHostResolve.isChecked();
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            importBdnetFromUri(intent.getData());
        }
    }

    private void openImportPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        importFileLauncher.launch(intent);
    }

    private void openExportPicker() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/octet-stream");
        String safeName = (activeConfig.friendlyName == null || activeConfig.friendlyName.trim().isEmpty())
                ? "lami-config" : activeConfig.friendlyName.trim();
        intent.putExtra(Intent.EXTRA_TITLE, safeName + ".bdnet");
        exportFileLauncher.launch(intent);
    }

    private void importBdnetFromUri(Uri uri) {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) {
                throw new IllegalStateException("تعذر فتح الملف");
            }
            String content = readAllText(is);
            String name = queryDisplayName(uri);
            activeConfig = BdnetConfig.parse(content, name);
            saveActiveConfig();
            renderConfigToUi();
            VpnLogStore.add("✓ تم استيراد الكونفيج: " + name + " (" + activeConfig.friendlyName + ")");
            Toast.makeText(this, "تم استيراد: " + activeConfig.friendlyName, Toast.LENGTH_SHORT).show();
            bottomNav.setSelectedItemId(R.id.nav_home);
        } catch (Exception e) {
            VpnLogStore.add("✗ خطأ استيراد .bdnet: " + e.getMessage());
            Toast.makeText(this, "ملف .bdnet غير صالح: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void exportBdnetToUri(Uri uri) {
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            if (os == null) {
                throw new IllegalStateException("تعذر الكتابة للملف");
            }
            os.write(activeConfig.toBdnetHex().getBytes(StandardCharsets.US_ASCII));
            os.flush();
            VpnLogStore.add("✓ تم تصدير ملف .bdnet بنجاح");
            Toast.makeText(this, "تم تصدير الكونفيج بنجاح", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "فشل التصدير: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return (last == null || last.isEmpty()) ? "imported.bdnet" : last;
    }

    private String readAllText(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return baos.toString("UTF-8");
    }

    private String getText(TextInputEditText et, String fallback) {
        if (et.getText() == null) {
            return fallback;
        }
        return et.getText().toString().trim();
    }

    private String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        } else if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        } else if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }
    }

    private void refreshLogs() {
        tvLogs.setText(VpnLogStore.asText());
        scrollLogs.post(() -> scrollLogs.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void onLogAdded(String line) {
        runOnUiThread(() -> {
            tvLogs.append(line + "\n");
            scrollLogs.post(() -> scrollLogs.fullScroll(View.FOCUS_DOWN));
        });
    }

    @Override
    public void onLogsCleared() {
        runOnUiThread(() -> tvLogs.setText(""));
    }
}
