package com.freefall.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * SkyPilot-Mobile v1.0.0 setup screen.
 *
 * No Wi-Fi, no ADB, no root and no Wireless Debugging: the app itself hosts
 * the screen agent on 127.0.0.1:8765 and the floating jelly orb mascot.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 42;
    private static final int REQ_MEDIA_PROJECTION = 43;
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
    private TextView testStatus;
    private CheckBox liveVideoCheckbox;
    private boolean suppressLiveVideoToggle = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        new Thread(() -> {
            try {
                SecureVault.getOrCreateLocalToken(getApplicationContext());
            } catch (Exception ignored) {
            }
        }, "skypilot-token-init").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        checkAgent();
        refreshVaultStatus();
        syncLiveVideoCheckbox();
    }

    private void syncLiveVideoCheckbox() {
        if (liveVideoCheckbox == null) {
            return;
        }
        boolean live = Prefs.isLiveVideoMode(this);
        if (liveVideoCheckbox.isChecked() != live) {
            suppressLiveVideoToggle = true;
            liveVideoCheckbox.setChecked(live);
            suppressLiveVideoToggle = false;
        }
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
        subtitle.setText("v1.0.0 \u2022 Set-of-Mark AI agent + liquid-glass 4-star orb\nNo Wi-Fi, ADB, root or Wireless Debugging needed.");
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

        // ---- Appended Section 5 block (existing sections 1-4 above are untouched) ----
        addSectionLabel(root, "5. API Keys & Continuous Mic");

        CheckBox continuousMic = new CheckBox(this);
        continuousMic.setText("Keep mic listening until tapped again");
        continuousMic.setTextSize(14);
        continuousMic.setChecked(Prefs.isContinuousMic(this));
        continuousMic.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setContinuousMic(MainActivity.this, isChecked));
        root.addView(continuousMic);

        CheckBox voiceReplies = new CheckBox(this);
        voiceReplies.setText("Speak replies aloud (Gemini TTS, Hindi/Hinglish)");
        voiceReplies.setTextSize(14);
        voiceReplies.setChecked(Prefs.isVoiceRepliesEnabled(this));
        voiceReplies.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setVoiceRepliesEnabled(MainActivity.this, isChecked));
        root.addView(voiceReplies);

        liveVideoCheckbox = new CheckBox(this);
        liveVideoCheckbox.setText("Live Video Mode (Gemini Live 1 FPS)");
        liveVideoCheckbox.setTextSize(14);
        liveVideoCheckbox.setChecked(Prefs.isLiveVideoMode(this));
        liveVideoCheckbox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressLiveVideoToggle) {
                return;
            }
            if (isChecked) {
                requestLiveVideoMode();
            } else {
                disableLiveVideoMode();
            }
        });
        root.addView(liveVideoCheckbox);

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
        addButton(root, "Test Gemini Key", v -> testGeminiKeys());

        testStatus = new TextView(this);
        testStatus.setTextSize(13);
        testStatus.setTextColor(0xFF334155);
        testStatus.setPadding(dp(2), 0, dp(2), dp(8));
        testStatus.setText("Gemini test: not run");
        root.addView(testStatus);

        addButton(root, "Copy Local Token", v -> copyLocalToken());
        TextView tokenHint = new TextView(this);
        tokenHint.setText("Paste the copied token into ~/freefall-mobile/.env as SKY_PILOT_TOKEN=... "
                + "so brain_bridge.py and android_mcp.py can authenticate to /screen, /command and /voice. "
                + "/health stays open for status.");
        tokenHint.setTextSize(13);
        tokenHint.setTextColor(0xFF64748B);
        tokenHint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(tokenHint);

        Button chatHistoryButton = new Button(this);
        chatHistoryButton.setText("Chat History");
        chatHistoryButton.setAllCaps(false);
        chatHistoryButton.setTextSize(13);
        chatHistoryButton.setBackgroundColor(0xFF0F766E);
        chatHistoryButton.setTextColor(Color.WHITE);
        chatHistoryButton.setPadding(dp(12), dp(6), dp(12), dp(6));
        chatHistoryButton.setMinimumHeight(0);
        chatHistoryButton.setOnClickListener(v -> showChatHistoryDialog());
        LinearLayout.LayoutParams chatLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chatLp.topMargin = dp(2);
        chatLp.bottomMargin = dp(8);
        root.addView(chatHistoryButton, chatLp);

        // ---- v1.0.0 controls appended cleanly to Section 5 ----
        TextView v1Label = new TextView(this);
        v1Label.setText("v1.0.0: Pro Voice, Macros, Study Mode & Local MCP");
        v1Label.setTextSize(14);
        v1Label.setTextColor(0xFF0F172A);
        v1Label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        v1Label.setPadding(0, dp(8), 0, dp(6));
        root.addView(v1Label);

        CheckBox proVoice = new CheckBox(this);
        proVoice.setText("Pro Voice Typing (spelling polish + live orb glow)");
        proVoice.setTextSize(14);
        proVoice.setChecked(Prefs.isProVoiceTyping(this));
        proVoice.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setProVoiceTyping(MainActivity.this, isChecked));
        root.addView(proVoice);

        CheckBox studyMode = new CheckBox(this);
        studyMode.setText("Study Mode (voice notes -> /sdcard/Download/SkyPilot_Notes.md)");
        studyMode.setTextSize(14);
        studyMode.setChecked(Prefs.isStudyMode(this));
        studyMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Prefs.setStudyMode(MainActivity.this, isChecked);
            toast(isChecked ? "Study Mode ON - say \"note ...\"" : "Study Mode OFF");
        });
        root.addView(studyMode);

        CheckBox localMcp = new CheckBox(this);
        localMcp.setText("Local /mcp endpoint ON (loopback only)");
        localMcp.setTextSize(14);
        localMcp.setChecked(Prefs.isLocalMcpEnabled(this));
        localMcp.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setLocalMcpEnabled(MainActivity.this, isChecked));
        root.addView(localMcp);

        addButton(root, "Copy MCP Config", v -> copyMcpConfig());
        addButton(root, "Add Voice Macro", v -> showAddMacroDialog());
        addButton(root, "Manage Voice Macros", v -> showMacrosDialog());
        addButton(root, "Battery -> Unrestricted (disable battery optimization)", v -> openBatteryUnrestricted());
        addButton(root, "Add SkyPilot Home Widget (2x1 dark glass)", v -> requestWidgetPin());

        TextView v1Hint = new TextView(this);
        v1Hint.setText("Macros: say \"save macro morning open YouTube search news\" then \"run macro morning\"; "
                + "AI plans automatically if the screen changed. Study notes append to "
                + "/sdcard/Download/SkyPilot_Notes.md. The loopback /mcp endpoint serves the "
                + "same local agent on http://127.0.0.1:8765/mcp.");
        v1Hint.setTextSize(13);
        v1Hint.setTextColor(0xFF64748B);
        v1Hint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(v1Hint);

        return scroll;
    }

    private void copyMcpConfig() {
        String config = "{\n"
                + "  \"mcpServers\": {\n"
                + "    \"skypilot\": {\n"
                + "      \"command\": \"python3\",\n"
                + "      \"args\": [\"~/freefall-mobile/android_mcp.py\"],\n"
                + "      \"env\": {\"SKY_PILOT_TOKEN\": \"<copy local token>\"}\n"
                + "    }\n"
                + "  }\n"
                + "}";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("SkyPilot MCP config", config));
                toast("MCP config copied");
            }
        } catch (Exception e) {
            toast("Could not copy MCP config");
        }
    }

    private void showAddMacroDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(4));
        EditText nameInput = new EditText(this);
        nameInput.setHint("Macro name (e.g. morning)");
        nameInput.setInputType(InputType.TYPE_CLASS_TEXT);
        box.addView(nameInput);
        EditText goalInput = new EditText(this);
        goalInput.setHint("Goal / phrase (e.g. open YouTube search news)");
        goalInput.setInputType(InputType.TYPE_CLASS_TEXT);
        box.addView(goalInput);
        new AlertDialog.Builder(this)
                .setTitle("Add Voice Macro")
                .setView(box)
                .setPositiveButton("Save", (dialog, which) -> {
                    JSONObject saved = VoiceMacros.save(this,
                            nameInput.getText().toString(), goalInput.getText().toString());
                    toast(saved == null ? "Enter a name and goal"
                            : "Macro saved: " + saved.optString("name", ""));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showMacrosDialog() {
        final JSONObject all = VoiceMacros.loadAll(this);
        final java.util.ArrayList<String> names = new java.util.ArrayList<>();
        java.util.Iterator<String> it = all.keys();
        while (it.hasNext()) {
            names.add(it.next());
        }
        if (names.isEmpty()) {
            toast("No macros saved yet");
            return;
        }
        final String[] items = names.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle("Voice Macros (tap to delete)")
                .setItems(items, (dialog, which) -> {
                    String name = items[which];
                    new AlertDialog.Builder(this)
                            .setTitle("Delete macro?")
                            .setMessage(name)
                            .setPositiveButton("Delete", (d, w) -> {
                                VoiceMacros.delete(this, name);
                                toast("Deleted " + name);
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void openBatteryUnrestricted() {
        try {
            Intent direct = new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(direct);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                toast("Open Settings > Apps > SkyPilot > Battery > Unrestricted");
            }
        }
    }

    private void requestWidgetPin() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                android.appwidget.AppWidgetManager manager =
                        android.appwidget.AppWidgetManager.getInstance(this);
                if (manager != null && manager.isRequestPinAppWidgetSupported()) {
                    ComponentName provider = new ComponentName(this, SkyPilotWidgetProvider.class);
                    if (manager.requestPinAppWidget(provider, null, null)) {
                        toast("Add SkyPilot widget to home screen");
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        toast("Long-press home screen > Widgets > SkyPilot");
    }

    private void requestLiveVideoMode() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Grant overlay permission first");
            setLiveCheckboxSilently(false);
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Grant microphone permission first");
            setLiveCheckboxSilently(false);
            requestRuntimePermissions();
            return;
        }
        try {
            MediaProjectionManager manager = (MediaProjectionManager)
                    getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (manager == null) {
                toast("Screen capture is not available on this device");
                setLiveCheckboxSilently(false);
                return;
            }
            startActivityForResult(manager.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION);
        } catch (Exception e) {
            toast("Could not request screen capture consent: " + e.getMessage());
            setLiveCheckboxSilently(false);
        }
    }

    private void disableLiveVideoMode() {
        Prefs.setLiveVideoMode(this, false);
        if (isBubbleRunning()) {
            try {
                Intent stop = new Intent(this, OverlayService.class);
                stop.setAction(OverlayService.ACTION_STOP_LIVE);
                startService(stop);
            } catch (Exception ignored) {
            }
        }
        toast("Live video mode off");
    }

    private void setLiveCheckboxSilently(boolean checked) {
        if (liveVideoCheckbox == null) {
            return;
        }
        suppressLiveVideoToggle = true;
        liveVideoCheckbox.setChecked(checked);
        suppressLiveVideoToggle = false;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_MEDIA_PROJECTION) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            Prefs.setLiveVideoMode(this, false);
            setLiveCheckboxSilently(false);
            toast("Screen capture consent cancelled");
            return;
        }
        Prefs.setLiveVideoMode(this, true);
        setLiveCheckboxSilently(true);
        try {
            Intent live = new Intent(this, OverlayService.class);
            live.setAction(OverlayService.ACTION_START_LIVE);
            live.putExtra(OverlayService.EXTRA_MEDIA_PROJECTION_RESULT_CODE, resultCode);
            live.putExtra(OverlayService.EXTRA_MEDIA_PROJECTION_DATA, data);
            startForegroundService(live);
            toast("Live video mode enabled");
        } catch (Exception e) {
            Prefs.setLiveVideoMode(this, false);
            setLiveCheckboxSilently(false);
            toast("Could not start Live Video Mode: " + e.getMessage());
        }
        refreshStatus();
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
        } catch (Exception e) {
            refreshVaultStatus();
            toast("Vault error: " + sanitizeVaultError(e, key1, key2, pin));
            return;
        }

        boolean saved1 = false;
        boolean saved2 = false;
        String err1 = null;
        String err2 = null;
        if (!key1.isEmpty()) {
            try {
                SecureVault.saveKey(this, SecureVault.KEY_1, key1);
                saved1 = true;
            } catch (Exception e) {
                err1 = sanitizeVaultError(e, key1, key2, pin);
            }
        }
        if (!key2.isEmpty()) {
            try {
                SecureVault.saveKey(this, SecureVault.KEY_2, key2);
                saved2 = true;
            } catch (Exception e) {
                err2 = sanitizeVaultError(e, key1, key2, pin);
            }
        }
        if (saved1) {
            key1Input.setText("");
        }
        if (saved2) {
            key2Input.setText("");
        }
        if (saved1 || saved2) {
            pinInput.setText("");
        }
        pinLockToggle.setChecked(SecureVault.isPinEnabled(this));
        refreshVaultStatus();
        if (saved1) {
            toast("Key 1 saved");
        }
        if (saved2) {
            toast("Key 2 saved");
        }
        if (err1 != null) {
            toast("Key 1 error: " + err1);
        }
        if (err2 != null) {
            toast("Key 2 error: " + err2);
        }
        if (!saved1 && !saved2 && err1 == null && err2 == null) {
            toast("Vault settings updated");
        }
    }

    private String sanitizeVaultError(Exception e, String... secrets) {
        String message = e == null ? "" : e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = e == null ? "unknown error" : e.getClass().getSimpleName();
        }
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty()) {
                message = message.replace(secret, "***");
            }
        }
        message = message.replaceAll("AIza[0-9A-Za-z_-]{10,}", "***");
        return message;
    }

    private void testGeminiKeys() {
        if (testStatus != null) {
            testStatus.setText("Gemini test: testing key...");
        }
        new Thread(() -> {
            String result;
            try {
                result = GeminiClient.testKey(MainActivity.this);
            } catch (Exception e) {
                result = "Gemini test failed: " + sanitizeVaultError(e);
            }
            final String finalResult = result;
            runOnUiThread(() -> {
                if (testStatus != null) {
                    testStatus.setText("Gemini test: " + finalResult);
                }
                toast(finalResult);
            });
        }, "skypilot-gemini-test").start();
    }

    private void copyLocalToken() {
        try {
            String token = SecureVault.getOrCreateLocalToken(this);
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard == null) {
                toast("Clipboard unavailable");
                return;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText("SKY_PILOT_TOKEN", token));
            toast("Local token copied - paste as SKY_PILOT_TOKEN in .env");
        } catch (Exception e) {
            toast("Could not copy local token: " + e.getClass().getSimpleName());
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

    private void showChatHistoryDialog() {
        final List<JSONObject> sessions = ChatStore.listSessions(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(8), dp(20), dp(4));
        if (sessions.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No saved sessions yet. Tap the floating orb and speak to start one.");
            empty.setTextSize(14);
            empty.setTextColor(0xFF475569);
            empty.setPadding(0, dp(12), 0, dp(12));
            content.addView(empty);
        } else {
            ScrollView listScroll = new ScrollView(this);
            LinearLayout listBox = new LinearLayout(this);
            listBox.setOrientation(LinearLayout.VERTICAL);
            SimpleDateFormat fmt = new SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault());
            for (JSONObject session : sessions) {
                final String id = session.optString("id", "");
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(8), 0, dp(8));
                TextView summary = new TextView(this);
                String title = session.optString("title", "").trim();
                if (title.isEmpty()) {
                    title = "Voice session";
                }
                long ts = session.optLong("updated_at", session.optLong("created_at", 0L));
                String when = ts > 0 ? fmt.format(new Date(ts)) : "";
                int turns = session.optInt("turns_count", 0);
                summary.setText(title + "\n" + when + " \u2022 " + turns
                        + (turns == 1 ? " turn" : " turns"));
                summary.setTextSize(13);
                summary.setTextColor(0xFF0F172A);
                summary.setMaxLines(3);
                row.addView(summary, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                Button viewBtn = new Button(this);
                viewBtn.setText("View");
                viewBtn.setAllCaps(false);
                viewBtn.setTextSize(12);
                viewBtn.setOnClickListener(v -> showSessionDetailDialog(id));
                row.addView(viewBtn);
                listBox.addView(row);
            }
            listScroll.addView(listBox);
            content.addView(listScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(340), dp(52) * Math.max(1, sessions.size()))));
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Chat History")
                .setView(content)
                .setNegativeButton("Close", null)
                .setNeutralButton("New Session", (d, which) -> {
                    ChatStore.startSession(MainActivity.this);
                    toast("New chat session started");
                })
                .setPositiveButton("Clear History", (d, which) -> confirmClearChatHistory())
                .create();
        dialog.show();
    }

    private void showSessionDetailDialog(String sessionId) {
        JSONObject session = ChatStore.loadSession(this, sessionId);
        StringBuilder sb = new StringBuilder();
        if (session == null) {
            sb.append("Session file not found.");
        } else {
            org.json.JSONArray turns = session.optJSONArray("turns");
            if (turns == null || turns.length() == 0) {
                sb.append("No turns saved in this session yet.");
            } else {
                for (int i = 0; i < turns.length(); i++) {
                    JSONObject turn = turns.optJSONObject(i);
                    if (turn == null) {
                        continue;
                    }
                    String role = turn.optString("role", ChatStore.ROLE_USER);
                    String label;
                    if (ChatStore.ROLE_REPLY.equals(role)) {
                        label = "SkyPilot";
                    } else if (ChatStore.ROLE_ACTION.equals(role)) {
                        label = "Action";
                    } else {
                        label = "You";
                    }
                    if (sb.length() > 0) {
                        sb.append("\n\n");
                    }
                    sb.append(label).append(": ").append(turn.optString("text", ""));
                }
            }
        }
        TextView body = new TextView(this);
        body.setText(sb.toString());
        body.setTextSize(14);
        body.setTextColor(0xFF0F172A);
        body.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView detailScroll = new ScrollView(this);
        detailScroll.addView(body);
        new AlertDialog.Builder(this)
                .setTitle("Session")
                .setView(detailScroll)
                .setPositiveButton("Close", null)
                .show();
    }

    private void confirmClearChatHistory() {
        new AlertDialog.Builder(this)
                .setTitle("Clear Chat History")
                .setMessage("Delete all saved voice chat sessions from this device?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (d, which) -> {
                    ChatStore.clearAll(MainActivity.this);
                    toast("Chat history cleared");
                })
                .show();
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
                JSONObject health = AgentClient.get(MainActivity.this, "/health");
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
        }, "skypilot-health").start();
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
