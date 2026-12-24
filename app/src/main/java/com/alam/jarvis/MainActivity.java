package com.alam.jarvis;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REQUEST_VOICE_PERMISSIONS = 44;
    private static final int MAX_CHAT_BUBBLES = 100;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private HudCoreView hud;
    private TextView hudStatus;
    private TextView batteryStatus;
    private TextView ramStatus;
    private TextView accessibilityStatus;
    private TextView shizukuStatus;
    private ScrollView transcriptScroll;
    private LinearLayout chatMessages;
    private Button wakeButton;
    private Button overdriveButton;
    private boolean continuousListening;
    private boolean wakeWordEnabled;
    private boolean overdrive;
    private boolean receiverRegistered;
    private boolean destroyed;
    private String pendingServiceAction;
    private BroadcastReceiver batteryReceiver;
    private final BroadcastReceiver voiceReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.hasExtra(VoiceForegroundService.EXTRA_STATE)) {
                try {
                    HudCoreView.State state = HudCoreView.State.valueOf(
                            intent.getStringExtra(VoiceForegroundService.EXTRA_STATE));
                    showVoiceState(state);
                } catch (Exception ignored) { }
            }
            String speaker = intent.getStringExtra(VoiceForegroundService.EXTRA_SPEAKER);
            String text = intent.getStringExtra(VoiceForegroundService.EXTRA_TEXT);
            if (speaker != null && text != null) appendBubble(speaker, text);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        hud = findViewById(R.id.hudCore);
        hudStatus = findViewById(R.id.hudStatus);
        batteryStatus = findViewById(R.id.batStatus);
        ramStatus = findViewById(R.id.ramStatus);
        accessibilityStatus = findViewById(R.id.accStatus);
        shizukuStatus = findViewById(R.id.shzStatus);
        transcriptScroll = findViewById(R.id.transcriptScroll);
        chatMessages = findViewById(R.id.chatMessages);
        wakeButton = findViewById(R.id.wakeButton);
        overdriveButton = findViewById(R.id.overdriveButton);

        transcriptScroll.setOnScrollChangeListener((View view, int x, int y, int oldX, int oldY) -> {
            hud.setPaused(true);
            hud.removeCallbacks(resumeHudRunnable);
            hud.postDelayed(resumeHudRunnable, 180);
        });
        findViewById(R.id.settingsButton).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.talkButton).setOnClickListener(v ->
                requestVoiceService(VoiceForegroundService.ACTION_PUSH_TO_TALK));
        wakeButton.setOnClickListener(v -> toggleWakeMode());
        overdriveButton.setOnClickListener(v -> {
            overdrive = !overdrive;
            hud.setOverdrive(overdrive);
            overdriveButton.setText(overdrive ? "OVERDRIVE ON" : "OVERDRIVE");
            overdriveButton.setTextColor(overdrive ? 0xFFFF8197 : 0xFF9AB9C8);
        });
        setupBattery();
        appendBubble("JARVIS", "Ready when you are.");
    }

    private final Runnable resumeHudRunnable = () -> {
        if (!destroyed && hud != null) hud.setPaused(false);
    };

    private void toggleWakeMode() {
        wakeWordEnabled = !wakeWordEnabled;
        updateWakeButton();
        try {
            ioExecutor.execute(() -> {
                boolean saved = AssistantConfig.preferences(getApplicationContext()).edit()
                        .putBoolean(AssistantConfig.WAKE_WORD, wakeWordEnabled).commit();
                runOnUiThread(() -> {
                    if (destroyed) return;
                    if (!saved) {
                        wakeWordEnabled = !wakeWordEnabled;
                        updateWakeButton();
                        Toast.makeText(this, "Could not save wake mode.", Toast.LENGTH_SHORT).show();
                    } else {
                        synchronizeVoiceService(true);
                    }
                });
            });
        } catch (RuntimeException e) {
            wakeWordEnabled = !wakeWordEnabled;
            updateWakeButton();
            Toast.makeText(this, "Could not save wake mode.", Toast.LENGTH_SHORT).show();
        }
    }

    private void loadPreferences() {
        try {
            ioExecutor.execute(() -> {
                android.content.SharedPreferences prefs = AssistantConfig.preferences(getApplicationContext());
                boolean loadedContinuous = prefs.getBoolean(AssistantConfig.CONTINUOUS, false);
                boolean loadedWake = prefs.getBoolean(AssistantConfig.WAKE_WORD, false);
                runOnUiThread(() -> {
                    if (destroyed) return;
                    boolean wasListeningEnabled = continuousListening || wakeWordEnabled;
                    continuousListening = loadedContinuous;
                    wakeWordEnabled = loadedWake;
                    updateWakeButton();
                    synchronizeVoiceService(wasListeningEnabled);
                });
            });
        } catch (RuntimeException ignored) { }
    }

    private void updateWakeButton() {
        wakeButton.setText(wakeWordEnabled ? "WAKE ON" : "WAKE OFF");
        wakeButton.setTextColor(wakeWordEnabled ? 0xFF5BE7D9 : 0xFF9AB9C8);
    }

    private void synchronizeVoiceService(boolean stopIfDisabled) {
        if (continuousListening || wakeWordEnabled) {
            requestVoiceService(VoiceForegroundService.ACTION_START);
        } else if (stopIfDisabled) {
            try {
                pendingServiceAction = null;
                stopService(new Intent(this, VoiceForegroundService.class));
                showVoiceState(HudCoreView.State.IDLE);
            } catch (Exception e) {
                Toast.makeText(this, "Could not stop background listening.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void requestVoiceService(String action) {
        pendingServiceAction = action;
        ArrayList<String> missing = getMissingVoicePermissions();
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQUEST_VOICE_PERMISSIONS);
            return;
        }
        startVoiceService(action);
    }

    private ArrayList<String> getMissingVoicePermissions() {
        ArrayList<String> missing = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return missing;
    }

    private void startVoiceService(String action) {
        try {
            Intent intent = new Intent(this, VoiceForegroundService.class).setAction(action);
            ContextCompat.startForegroundService(this, intent);
        } catch (Exception | LinkageError e) {
            showVoiceState(HudCoreView.State.IDLE);
            appendBubble("JARVIS", "Could not start background voice service. Check permissions.");
        }
    }

    private void registerVoiceReceiver() {
        if (receiverRegistered) return;
        try {
            IntentFilter filter = new IntentFilter(VoiceForegroundService.ACTION_EVENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(voiceReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(voiceReceiver, filter);
            }
            receiverRegistered = true;
        } catch (Exception ignored) { }
    }

    private void showVoiceState(HudCoreView.State state) {
        if (destroyed || hud == null) return;
        hud.setState(state);
        switch (state) {
            case LISTENING:
                hudStatus.setText("VOICE INTERFACE  /  LISTENING");
                hudStatus.setTextColor(0xFF65E8DC);
                break;
            case THINKING:
                hudStatus.setText("NEURAL LINK  /  PROCESSING");
                hudStatus.setTextColor(0xFF83B9FF);
                break;
            case SPEAKING:
                hudStatus.setText("VOICE INTERFACE  /  SPEAKING");
                hudStatus.setTextColor(0xFF65E8DC);
                break;
            default:
                hudStatus.setText("VOICE INTERFACE  /  STANDBY");
                hudStatus.setTextColor(0xFF668EA5);
                break;
        }
    }

    private void appendBubble(String speaker, String message) {
        runOnUiThread(() -> {
            if (destroyed || chatMessages == null) return;
            boolean user = "YOU".equalsIgnoreCase(speaker);
            TextView bubble = new TextView(this);
            bubble.setText((user ? "YOU" : "JARVIS") + "\n" + message);
            bubble.setTextColor(user ? 0xFFD8FFFF : 0xFFCEE0ED);
            bubble.setTextSize(14);
            bubble.setLineSpacing(2, 1f);
            bubble.setPadding(dp(13), dp(10), dp(13), dp(10));
            bubble.setBackgroundResource(user ? R.drawable.bg_chat_user : R.drawable.bg_chat_assistant);
            bubble.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.82f));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.gravity = user ? Gravity.END : Gravity.START;
            params.setMargins(dp(4), dp(5), dp(4), dp(5));
            chatMessages.addView(bubble, params);
            while (chatMessages.getChildCount() > MAX_CHAT_BUBBLES) chatMessages.removeViewAt(0);
            transcriptScroll.post(() -> transcriptScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void setupBattery() {
        batteryReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { refreshStatus(intent); }
        };
        try {
            Intent sticky = registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            refreshStatus(sticky);
        } catch (Exception e) {
            refreshStatus(null);
        }
    }

    private void refreshStatus(Intent battery) {
        int level = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        String batteryText = level >= 0 && scale > 0 ? (level * 100 / scale) + "%" : "--";
        try {
            ioExecutor.execute(() -> {
                String ramText = "--";
                try {
                    ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                    ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(info);
                    long total = info.totalMem / (1024L * 1024L);
                    long used = (info.totalMem - info.availMem) / (1024L * 1024L);
                    ramText = used + "MB";
                } catch (Exception ignored) { }
                boolean access = accessibilityEnabled();
                boolean shizuku = shizukuAvailable();
                String usedRam = ramText;
                runOnUiThread(() -> {
                    if (destroyed) return;
                    batteryStatus.setText("BAT " + batteryText);
                    ramStatus.setText("RAM " + usedRam);
                    accessibilityStatus.setText("ACC " + (access ? "ON" : "OFF"));
                    accessibilityStatus.setTextColor(access ? 0xFF8FE5C3 : 0xFF9D8F9D);
                    shizukuStatus.setText("SHZ " + (shizuku ? "ON" : "OFF"));
                    shizukuStatus.setTextColor(shizuku ? 0xFFFFAA98 : 0xFF9D8F9D);
                });
            });
        } catch (RuntimeException ignored) { }
    }

    private boolean accessibilityEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String component = getPackageName() + "/" + AutomationService.class.getName();
            return enabled != null && enabled.toLowerCase(Locale.ROOT).contains(component.toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            return false;
        }
    }

    private boolean shizukuAvailable() {
        try {
            return rikka.shizuku.Shizuku.pingBinder();
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        destroyed = false;
        hud.setPaused(false);
        registerVoiceReceiver();
        loadPreferences();
        refreshStatus(registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
    }

    @Override
    protected void onPause() {
        hud.setPaused(true);
        if (receiverRegistered) {
            try {
                unregisterReceiver(voiceReceiver);
            } catch (Exception ignored) { }
            receiverRegistered = false;
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        try {
            if (batteryReceiver != null) unregisterReceiver(batteryReceiver);
        } catch (Exception ignored) { }
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_VOICE_PERMISSIONS) return;
        boolean granted = true;
        for (int result : grantResults) granted &= result == PackageManager.PERMISSION_GRANTED;
        granted &= getMissingVoicePermissions().isEmpty();
        String action = pendingServiceAction;
        pendingServiceAction = null;
        if (granted && action != null) startVoiceService(action);
        else Toast.makeText(this, "Microphone and notification permissions are needed for voice listening.",
                Toast.LENGTH_LONG).show();
    }
}
