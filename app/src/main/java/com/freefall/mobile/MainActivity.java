package com.freefall.mobile;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * SkyPilot-Mobile v0.4.0 setup screen.
 *
 * No Wi-Fi, no ADB, no root and no Wireless Debugging: the app itself hosts
 * the screen agent on 127.0.0.1:8765 and the floating jelly orb mascot.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 42;
    private TextView statusView;
    private TextView agentView;
    private TextView bubbleView;
    private JellyOrbView previewOrb;
    private TextView previewLabel;
    private EditText key1Input;
    private EditText key2Input;
    private EditText pinInput;
    private CheckBox pinLockToggle;
    private TextView vaultStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        checkAgent();
        refreshVaultStatus();
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFFF8FAFC);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("SkyPilot");
        title.setTextSize(26);
        title.setTextColor(0xFF0F172A);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("v0.4.0 \u2022 on-device screen agent + morphing jelly orb\nNo Wi-Fi, ADB, root or Wireless Debugging needed.");
        subtitle.setTextSize(14);
        subtitle.setTextColor(0xFF475569);
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setTextColor(0xFF0F172A);
        statusView.setBackgroundColor(0xFFE2E8F0);
        statusView.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.addView(statusView, matchWrap(0, 0, 0, dp(14)));

        addSectionLabel(root, "1. Permissions");
        addButton(root, "Grant overlay permission (draw over apps)", v -> {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            try {
                startActivity(i);
            } catch (Exception e) {
                toast("Open Settings > Apps > Special access > Display over other apps");
            }
        });
        addButton(root, "Grant microphone + notification permissions", v -> requestRuntimePermissions());
        addButton(root, "Open Accessibility settings", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                toast("Open Settings > Accessibility manually");
            }
        });
        TextView accHint = new TextView(this);
        accHint.setText("In Accessibility, choose Installed apps \u2192 SkyPilot Screen Agent and turn it on. "
                + "This enables the local agent on 127.0.0.1:8765.");
        accHint.setTextSize(13);
        accHint.setTextColor(0xFF64748B);
        accHint.setPadding(dp(2), dp(2), dp(2), dp(12));
        root.addView(accHint);

        addSectionLabel(root, "2. Floating jelly orb");
        bubbleView = new TextView(this);
        bubbleView.setTextSize(13);
        bubbleView.setTextColor(0xFF334155);
        bubbleView.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(bubbleView);

        LinearLayout previewRow = new LinearLayout(this);
        previewRow.setOrientation(LinearLayout.HORIZONTAL);
        previewRow.setGravity(Gravity.CENTER_VERTICAL);
        previewOrb = new JellyOrbView(this);
        LinearLayout.LayoutParams orbLp = new LinearLayout.LayoutParams(dp(84), dp(84));
        orbLp.rightMargin = dp(12);
        previewRow.addView(previewOrb, orbLp);
        previewLabel = new TextView(this);
        previewLabel.setText("Live orb preview: IDLE\nCycle all 7 states instantly -\nno API key or Termux needed.");
        previewLabel.setTextSize(13);
        previewLabel.setTextColor(0xFF475569);
        previewLabel.setLineSpacing(dp(2), 1f);
        previewRow.addView(previewLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(previewRow, matchWrap(0, 0, 0, dp(10)));

        addButton(root, "Preview Orb States (cycle all 7)", v -> previewNextOrbState());
        addButton(root, "Start floating bubble", v -> startBubble());
        addButton(root, "Stop floating bubble", v -> {
            stopService(new Intent(this, OverlayService.class));
            toast("Bubble stopped");
            refreshStatus();
        });
        TextView bubbleHint = new TextView(this);
        bubbleHint.setText("Tap the docked jelly orb, say \u201cscroll down\u201d, \u201ctap Settings\u201d, "
                + "\u201ctap 540 1200\u201d, \u201cback\u201d, \u201chome\u201d, \u201cread screen\u201d or \u201ctype hello\u201d. "
                + "Anything else is queued for the Termux brain. Risky actions ask for confirmation on screen. "
                + "Long-press the floating orb to cycle its 7 live states.");
        bubbleHint.setTextSize(13);
        bubbleHint.setTextColor(0xFF64748B);
        bubbleHint.setPadding(dp(2), dp(2), dp(2), dp(12));
        root.addView(bubbleHint);

        addSectionLabel(root, "3. Safety");
        CheckBox dryRun = new CheckBox(this);
        dryRun.setText("Dry run (report actions without touching the screen)");
        dryRun.setTextSize(14);
        dryRun.setChecked(Prefs.isDryRun(this));
        dryRun.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Prefs.setDryRun(MainActivity.this, isChecked);
            refreshStatus();
        });
        root.addView(dryRun);
        TextView safetyHint = new TextView(this);
        safetyHint.setText("Risky targets (pay, send, delete, uninstall, password, OTP, transfer, purchase, \u2026) "
                + "always require an explicit confirmation, and dry-run never injects input.");
        safetyHint.setTextSize(13);
        safetyHint.setTextColor(0xFF64748B);
        safetyHint.setPadding(dp(2), 0, dp(2), dp(12));
        root.addView(safetyHint);

        addSectionLabel(root, "4. Local agent endpoint");
        agentView = new TextView(this);
        agentView.setTextSize(13);
        agentView.setTextColor(0xFF334155);
        agentView.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(agentView);
        addButton(root, "Check local agent (GET /health)", v -> checkAgent());

        TextView foot = new TextView(this);
        foot.setText("Endpoint (loopback only): http://127.0.0.1:8765\n"
                + "GET /health \u2022 GET /screen \u2022 POST /command \u2022 POST /voice\n\n"
                + "In Termux: python3 ~/freefall-mobile/brain_bridge.py\n"
                + "It reads GEMINI_API_KEY_1 / GEMINI_API_KEY_2 only from ~/freefall-mobile/.env.");
        foot.setTextSize(12);
        foot.setTextColor(0xFF64748B);
        foot.setPadding(0, dp(14), 0, 0);
        root.addView(foot);

        // ---- Appended v0.4.0 block (existing sections above are untouched) ----
        addSectionLabel(root, "5. API Keys & Continuous Mic");

        CheckBox continuousMic = new CheckBox(this);
        continuousMic.setText("Keep mic listening until tapped again");
        continuousMic.setTextSize(14);
        continuousMic.setChecked(Prefs.isContinuousMic(this));
        continuousMic.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setContinuousMic(MainActivity.this, isChecked));
        root.addView(continuousMic);

        TextView vaultHint = new TextView(this);
        vaultHint.setText("Tap the floating orb once for hands-free continuous listening; tap again to stop. "
                + "Saved Gemini keys are encrypted on-device with Android Keystore AES/GCM. "
                + "Optional PIN lock uses PBKDF2-HMAC-SHA256 + salt. Keys are never shown or logged.");
        vaultHint.setTextSize(13);
        vaultHint.setTextColor(0xFF64748B);
        vaultHint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(vaultHint);

        key1Input = makeSecretField("GEMINI_API_KEY_1 (masked)");
        root.addView(key1Input, matchWrap(0, 0, 0, dp(8)));
        key2Input = makeSecretField("GEMINI_API_KEY_2 (masked)");
        root.addView(key2Input, matchWrap(0, 0, 0, dp(8)));
        pinInput = makeSecretField("Optional PIN for vault lock");
        root.addView(pinInput, matchWrap(0, 0, 0, dp(6)));

        pinLockToggle = new CheckBox(this);
        pinLockToggle.setText("PIN lock (PBKDF2WithHmacSHA256 + salt)");
        pinLockToggle.setTextSize(14);
        pinLockToggle.setChecked(SecureVault.isPinEnabled(this));
        root.addView(pinLockToggle);

        vaultStatus = new TextView(this);
        vaultStatus.setTextSize(13);
        vaultStatus.setTextColor(0xFF334155);
        vaultStatus.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(vaultStatus);
        refreshVaultStatus();

        addButton(root, "Save encrypted API keys", v -> saveVault());
        addButton(root, "Clear Keys", v -> clearVault());

        return scroll;
    }

    private EditText makeSecretField(String hint) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setHintTextColor(0xFF64748B);
        field.setTextColor(0xFF0F172A);
        field.setTextSize(14);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setPadding(dp(6), dp(8), dp(6), dp(8));
        return field;
    }

    private void saveVault() {
        if (key1Input == null || key2Input == null || pinInput == null || pinLockToggle == null) {
            return;
        }
        String key1 = key1Input.getText().toString().trim();
        String key2 = key2Input.getText().toString().trim();
        String pin = pinInput.getText().toString();
        boolean wantPin = pinLockToggle.isChecked();
        try {
            if (wantPin) {
                if (SecureVault.isPinEnabled(this)) {
                    if (!pin.isEmpty() && !SecureVault.unlock(this, pin)) {
                        toast("Wrong PIN");
                        return;
                    }
                    if (!SecureVault.isUnlocked(this)) {
                        toast("Enter PIN to unlock the vault");
                        return;
                    }
                } else {
                    if (pin.isEmpty()) {
                        toast("Enter a PIN to enable PIN lock");
                        return;
                    }
                    SecureVault.enablePin(this, pin);
                }
            } else if (SecureVault.isPinEnabled(this)) {
                if (!pin.isEmpty() && !SecureVault.unlock(this, pin)) {
                    toast("Wrong PIN");
                    return;
                }
                if (!SecureVault.isUnlocked(this)) {
                    toast("Enter current PIN to remove PIN lock");
                    return;
                }
                SecureVault.disablePin(this);
            }
            boolean saved = false;
            if (!key1.isEmpty()) {
                SecureVault.saveKey(this, SecureVault.KEY_1, key1);
                saved = true;
            }
            if (!key2.isEmpty()) {
                SecureVault.saveKey(this, SecureVault.KEY_2, key2);
                saved = true;
            }
            key1Input.setText("");
            key2Input.setText("");
            pinInput.setText("");
            pinLockToggle.setChecked(SecureVault.isPinEnabled(this));
            refreshVaultStatus();
            toast(saved ? "API keys encrypted and saved" : "Vault settings updated");
        } catch (Exception e) {
            refreshVaultStatus();
            toast("Vault error: " + e.getClass().getSimpleName());
        }
    }

    private void clearVault() {
        SecureVault.clearAll(this);
        if (key1Input != null) {
            key1Input.setText("");
        }
        if (key2Input != null) {
            key2Input.setText("");
        }
        if (pinInput != null) {
            pinInput.setText("");
        }
        if (pinLockToggle != null) {
            pinLockToggle.setChecked(false);
        }
        refreshVaultStatus();
        toast("API keys cleared");
    }

    private void refreshVaultStatus() {
        if (vaultStatus == null) {
            return;
        }
        boolean key1 = SecureVault.hasKey(this, SecureVault.KEY_1);
        boolean key2 = SecureVault.hasKey(this, SecureVault.KEY_2);
        String pinStatus;
        if (!SecureVault.isPinEnabled(this)) {
            pinStatus = "off";
        } else {
            pinStatus = SecureVault.isUnlocked(this) ? "on (unlocked)" : "on (locked)";
        }
        vaultStatus.setText("Key 1: " + (key1 ? "saved" : "not saved")
                + " \u2022 Key 2: " + (key2 ? "saved" : "not saved")
                + " \u2022 PIN lock: " + pinStatus);
    }

    private void addSectionLabel(LinearLayout root, String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(16);
        label.setTextColor(0xFF0F766E);
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        label.setPadding(0, dp(8), 0, dp(6));
        root.addView(label);
    }

    private void addButton(LinearLayout root, String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setBackgroundColor(0xFF0F766E);
        b.setTextColor(Color.WHITE);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        root.addView(b, lp);
    }

    private LinearLayout.LayoutParams matchWrap(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private void refreshStatus() {
        boolean overlay = Settings.canDrawOverlays(this);
        boolean mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean acc = isAccessibilityEnabled();
        boolean running = isBubbleRunning();
        StringBuilder sb = new StringBuilder();
        sb.append(overlay ? "\u2713" : "\u2717").append(" Overlay permission\n");
        sb.append(acc ? "\u2713" : "\u2717").append(" Accessibility service (Screen Agent)\n");
        sb.append(mic ? "\u2713" : "\u2717").append(" Microphone permission\n");
        sb.append("\u2022 Dry-run: ").append(Prefs.isDryRun(this) ? "ON" : "OFF").append("\n");
        sb.append("\u2022 Floating bubble: ").append(running ? "running" : "stopped");
        statusView.setText(sb.toString());
        bubbleView.setText(running
                ? "Orb is active. Drag it to an edge; tap to talk, long-press to preview states."
                : "Orb is not running. Start it below or use the live preview above.");
    }

    private void previewNextOrbState() {
        if (previewOrb == null) {
            return;
        }
        JellyOrbView.State state = previewOrb.cycleState();
        if (previewLabel != null) {
            previewLabel.setText("Live orb preview: " + state.name()
                    + "\nCycle all 7 states instantly -\nno API key or Termux needed.");
        }
        if (isBubbleRunning()) {
            try {
                Intent update = new Intent(this, OverlayService.class);
                update.setAction(OverlayService.ACTION_PREVIEW_STATE);
                update.putExtra(OverlayService.EXTRA_ORB_STATE, state.name());
                startService(update);
            } catch (Exception ignored) {
            }
        }
    }

    private boolean isAccessibilityEnabled() {
        if (ScreenAgentService.getInstance() != null) {
            return true;
        }
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) {
                return false;
            }
            ComponentName expected = new ComponentName(this, ScreenAgentService.class);
            String flat = expected.flattenToString();
            String shortFlat = expected.flattenToShortString();
            for (String part : enabled.split(":")) {
                if (part.equalsIgnoreCase(flat) || part.equalsIgnoreCase(shortFlat)) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private boolean isBubbleRunning() {
        android.app.ActivityManager am =
                (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            return false;
        }
        @SuppressWarnings("unchecked")
        java.util.List<android.app.ActivityManager.RunningServiceInfo> services =
                am.getRunningServices(Integer.MAX_VALUE);
        for (android.app.ActivityManager.RunningServiceInfo info : services) {
            if (OverlayService.class.getName().equals(info.service.getClassName())) {
                return true;
            }
        }
        return false;
    }

    private void requestRuntimePermissions() {
        java.util.ArrayList<String> perms = new java.util.ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            perms.add(android.Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            perms.add("android.permission.POST_NOTIFICATIONS");
        }
        if (perms.isEmpty()) {
            toast("Permissions already granted");
            return;
        }
        requestPermissions(perms.toArray(new String[0]), REQ_PERMISSIONS);
    }

    private void startBubble() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Grant overlay permission first");
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            try {
                startActivity(i);
            } catch (Exception ignored) {
            }
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestRuntimePermissions();
            toast("Grant microphone permission, then start the bubble again");
            return;
        }
        try {
            startForegroundService(new Intent(this, OverlayService.class));
            toast("Floating bubble started");
        } catch (Exception e) {
            toast("Could not start bubble: " + e.getMessage());
        }
    }

    private void checkAgent() {
        if (agentView == null) {
            return;
        }
        agentView.setText("Checking http://" + AgentClient.HOST + ":" + AgentClient.PORT + "/health ...");
        new Thread(() -> {
            String text;
            try {
                JSONObject health = AgentClient.get("/health");
                boolean ok = health.optBoolean("ok", false);
                text = ok
                        ? "\u2713 Agent online on " + AgentClient.HOST + ":" + AgentClient.PORT
                        + "\n  version " + health.optString("version", "?")
                        + " \u2022 accessibility " + health.optBoolean("accessibility", false)
                        + " \u2022 dry-run " + health.optBoolean("dry_run", false)
                        : "\u2717 Agent responded with an error: " + health.optString("error", "unknown");
            } catch (Exception e) {
                text = "\u2717 Agent offline. Enable the Accessibility service "
                        + "\u201cSkyPilot Screen Agent\u201d, then check again.";
            }
            final String finalText = text;
            runOnUiThread(() -> agentView.setText(finalText));
        }, "freefall-health").start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshStatus();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
