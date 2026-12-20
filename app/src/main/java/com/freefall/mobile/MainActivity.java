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
 * Stardive v1.3.0 setup screen.
 *
 * No Wi-Fi, no ADB, no root and no Wireless Debugging: the app itself hosts
 * the screen agent on 127.0.0.1:8765 and the status-bar pill overlay.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 42;
    private TextView statusView;
    private TextView agentView;
    private TextView pillView;
    private StatusBarIslandOverlay previewPill;
    private TextView previewLabel;
    private EditText key1Input;
    private EditText key2Input;
    private EditText pinInput;
    private CheckBox pinLockToggle;
    private TextView vaultStatus;
    private TextView testStatus;
    private EditText baseUrlInput;
    private EditText modelInput;
    private EditText providerKeyInput;
    private TextView providerStatus;
    private String currentProviderId = ProviderEngine.PRESET_GEMINI;
    private int classicStartIndex = -1;
    private boolean classicOpen = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            getWindow().setStatusBarColor(0xFF000000);
            getWindow().setNavigationBarColor(0xFF000000);
        } catch (Exception ignored) {
        }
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
        refreshProviderStatus();
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF000000);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("Stardive");
        title.setTextSize(28);
        title.setTextColor(0xFFF2F2F2);
        title.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        title.setPadding(dp(4), dp(8), 0, dp(14));
        root.addView(title);

        // Sleek pill search/quick-command bar (#1F1F1F, 24dp radius)
        TextView searchPill = new TextView(this);
        searchPill.setText("\uD83D\uDD0D   Tap to start voice or search settings");
        searchPill.setTextSize(14);
        searchPill.setTextColor(0xFF8E8E93);
        searchPill.setBackground(pillBox(0xFF1F1F1F, 24));
        searchPill.setPadding(dp(18), dp(12), dp(18), dp(12));
        searchPill.setOnClickListener(v -> triggerStartListening());
        root.addView(searchPill, matchWrap(0, 0, 0, dp(18)));

        // Card 1: Profile-style Hero Card (#161616, 20dp radius)
        LinearLayout heroCard = settingsCard();
        LinearLayout heroRow = new LinearLayout(this);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);
        heroRow.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView avatar = new TextView(this);
        avatar.setText("\u2726");
        avatar.setTextSize(22);
        avatar.setTextColor(0xFF000000);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(pillBox(0xFFD8B4FE, 26));
        heroRow.addView(avatar, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout heroText = new LinearLayout(this);
        heroText.setOrientation(LinearLayout.VERTICAL);
        heroText.setPadding(dp(14), 0, dp(8), 0);
        TextView heroTitle = new TextView(this);
        heroTitle.setText("Stardive Voice Agent");
        heroTitle.setTextSize(17);
        heroTitle.setTextColor(0xFFF2F2F2);
        heroText.addView(heroTitle);
        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(0xFF8E8E93);
        statusView.setPadding(0, dp(3), 0, 0);
        heroText.addView(statusView);
        heroRow.addView(heroText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView heroChev = new TextView(this);
        heroChev.setText("\u203A");
        heroChev.setTextSize(22);
        heroChev.setTextColor(0xFF666666);
        heroRow.addView(heroChev);
        heroCard.addView(heroRow);
        heroCard.setOnClickListener(v -> triggerStartListening());
        root.addView(heroCard, matchWrap(0, 0, 0, dp(14)));

        // Auto-configure all Skydive-class engines silently in the background (zero switches!)
        Prefs.setCoachMode(this, false);
        Prefs.setStreamingTtsEnabled(this, true);
        Prefs.setLiveVoiceMode(this, true);
        Prefs.setLiveVisionCacheEnabled(this, true);

        // Ultra-minimal 5-item home UI: Start hero card + 4 clean rows (Chat, Permissions, API key, Update)
        LinearLayout cardCore = settingsCard();
        addSettingsRow(cardCore, "\uD83D\uDCAC", "Chat", "Open",
                false, v -> showQuickChatDialog());
        addSettingsRow(cardCore, "\u2714", "Permissions",
                Settings.canDrawOverlays(this) && isAccessibilityEnabled() ? "Ready" : "Setup",
                true, v -> showQuickPermissionsDialog());
        addSettingsRow(cardCore, "\u2728", "Gemini API key",
                SecureVault.hasKey(this, SecureVault.KEY_1) ? "Saved" : "Add key",
                true, v -> showQuickApiKeyDialog());
        addSettingsRow(cardCore, "\u2B07", "App update", "Check",
                true, v -> {
                    toast("Checking GitHub releases...");
                    GitHubAutoUpdater.checkLatestReleaseAsync(this, getInstalledVersionName(), info -> {
                        toast(info.message);
                        if (info.available || !info.apkUrl.isEmpty()) {
                            GitHubAutoUpdater.openUpdateDownload(this, info);
                        }
                    });
                });
        root.addView(cardCore, matchWrap(0, 0, 0, dp(16)));

        // Classic Sections 1-5 start cleanly collapsed underneath (all tests & power controls preserved!)
        classicStartIndex = root.getChildCount();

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
        accHint.setText("In Accessibility, choose Installed apps \u2192 Stardive Screen Agent and turn it on. "
                + "This enables the local agent on 127.0.0.1:8765.");
        accHint.setTextSize(13);
        accHint.setTextColor(0xFF737373);
        accHint.setPadding(dp(2), dp(2), dp(2), dp(12));
        root.addView(accHint);

        addSectionLabel(root, "2. Floating status pill");
        pillView = new TextView(this);
        pillView.setTextSize(13);
        pillView.setTextColor(0xFF262626);
        pillView.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(pillView);

        LinearLayout previewRow = new LinearLayout(this);
        previewRow.setOrientation(LinearLayout.HORIZONTAL);
        previewRow.setGravity(Gravity.CENTER_VERTICAL);
        previewPill = new StatusBarIslandOverlay(this);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.rightMargin = dp(12);
        previewRow.addView(previewPill, pillLp);
        previewLabel = new TextView(this);
        previewLabel.setText("Live pill preview: IDLE\nCycle all 7 states instantly -\nno API key or Termux needed.");
        previewLabel.setTextSize(13);
        previewLabel.setTextColor(0xFF737373);
        previewLabel.setLineSpacing(dp(2), 1f);
        previewRow.addView(previewLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(previewRow, matchWrap(0, 0, 0, dp(10)));

        addButton(root, "Preview Pill States (cycle all 7)", v -> previewNextPillState());
        addButton(root, "Start floating status pill", v -> startPill());
        addButton(root, "Stop floating status pill", v -> {
            stopService(new Intent(this, OverlayService.class));
            toast("Status pill stopped");
            refreshStatus();
        });
        TextView pillHint = new TextView(this);
        pillHint.setText("Tap the Stardive status-bar pill, say \u201cscroll down\u201d, \u201ctap Settings\u201d, "
                + "\u201ctap 540 1200\u201d, \u201cback\u201d, \u201chome\u201d, \u201cread screen\u201d or \u201ctype hello\u201d. "
                + "Tap again to expand with Mute and Stop controls. Anything else is queued for the Termux brain. "
                + "Risky actions ask for confirmation on screen.");
        pillHint.setTextSize(13);
        pillHint.setTextColor(0xFF737373);
        pillHint.setPadding(dp(2), dp(2), dp(2), dp(12));
        root.addView(pillHint);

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
        safetyHint.setTextColor(0xFF737373);
        safetyHint.setPadding(dp(2), 0, dp(2), dp(12));
        root.addView(safetyHint);

        addSectionLabel(root, "4. Local agent endpoint");
        agentView = new TextView(this);
        agentView.setTextSize(13);
        agentView.setTextColor(0xFF262626);
        agentView.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(agentView);
        addButton(root, "Check local agent (GET /health)", v -> checkAgent());

        TextView foot = new TextView(this);
        foot.setText("Endpoint (loopback only): http://127.0.0.1:8765\n"
                + "GET /health \u2022 GET /screen \u2022 POST /command \u2022 POST /voice\n\n"
                + "In Termux: python3 ~/freefall-mobile/brain_bridge.py\n"
                + "It reads GEMINI_API_KEY_1 / GEMINI_API_KEY_2 only from ~/freefall-mobile/.env.");
        foot.setTextSize(12);
        foot.setTextColor(0xFF737373);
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

        TextView vaultHint = new TextView(this);
        vaultHint.setText("Tap the Stardive status pill for hands-free continuous listening; tap Stop to collapse and stop. "
                + "Saved Gemini keys are encrypted on-device with Android Keystore AES/GCM. "
                + "Optional PIN lock uses PBKDF2-HMAC-SHA256 + salt. Keys are never shown or logged.");
        vaultHint.setTextSize(13);
        vaultHint.setTextColor(0xFF737373);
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
        vaultStatus.setTextColor(0xFF262626);
        vaultStatus.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(vaultStatus);
        refreshVaultStatus();

        addButton(root, "Save encrypted API keys", v -> saveVault());
        addButton(root, "Clear Keys", v -> clearVault());
        addButton(root, "Test Gemini Key", v -> testGeminiKeys());

        testStatus = new TextView(this);
        testStatus.setTextSize(13);
        testStatus.setTextColor(0xFF262626);
        testStatus.setPadding(dp(2), 0, dp(2), dp(8));
        testStatus.setText("Gemini test: not run");
        root.addView(testStatus);

        addButton(root, "Copy Local Token", v -> copyLocalToken());
        TextView tokenHint = new TextView(this);
        tokenHint.setText("Paste the copied token into ~/freefall-mobile/.env as SKY_PILOT_TOKEN=... "
                + "so brain_bridge.py and android_mcp.py can authenticate to /screen, /command and /voice. "
                + "/health stays open for status.");
        tokenHint.setTextSize(13);
        tokenHint.setTextColor(0xFF737373);
        tokenHint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(tokenHint);

        Button chatHistoryButton = new Button(this);
        chatHistoryButton.setText("Chat History");
        chatHistoryButton.setAllCaps(false);
        chatHistoryButton.setTextSize(13);
        chatHistoryButton.setBackgroundColor(0xFF0D0D0D);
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
        final int advancedStartIndex = root.getChildCount() + 1;
        final boolean[] advancedOpen = {false};
        final Button advancedToggleBtn = new Button(this);
        advancedToggleBtn.setText("Advanced Settings  \u25be");
        advancedToggleBtn.setAllCaps(false);
        advancedToggleBtn.setTextColor(0xFFA3A3A3);
        advancedToggleBtn.setBackground(roundedBox(0xFF0A0A0A, 0xFF242424, 14));
        advancedToggleBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        advancedToggleBtn.setOnClickListener(v -> {
            advancedOpen[0] = !advancedOpen[0];
            advancedToggleBtn.setText(advancedOpen[0] ? "Hide Advanced  \u25b4" : "Advanced Settings  \u25be");
            int vis = advancedOpen[0] ? View.VISIBLE : View.GONE;
            for (int idx = advancedStartIndex; idx < root.getChildCount(); idx++) {
                root.getChildAt(idx).setVisibility(vis);
            }
        });
        root.addView(advancedToggleBtn, matchWrap(0, dp(10), 0, dp(10)));

        TextView v1Label = new TextView(this);
        v1Label.setText("v1.1.0: Pro Voice, Macros, Study Mode & Local MCP");
        v1Label.setTextSize(14);
        v1Label.setTextColor(0xFFFFFFFF);
        v1Label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        v1Label.setPadding(0, dp(8), 0, dp(6));
        root.addView(v1Label);

        CheckBox proVoice = new CheckBox(this);
        proVoice.setText("Pro Voice Typing (spelling polish + clean spacing)");
        proVoice.setTextSize(14);
        proVoice.setChecked(Prefs.isProVoiceTyping(this));
        proVoice.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setProVoiceTyping(MainActivity.this, isChecked));
        root.addView(proVoice);

        CheckBox studyMode = new CheckBox(this);
        studyMode.setText("Study Mode (voice notes -> /sdcard/Download/Stardive_Notes.md)");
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
        addButton(root, "Add Stardive Home Widget (2x1 dark glass)", v -> requestWidgetPin());

        TextView v1Hint = new TextView(this);
        v1Hint.setText("Macros: say \"save macro morning open YouTube search news\" then \"run macro morning\"; "
                + "AI plans automatically if the screen changed. Study notes append to "
                + "/sdcard/Download/Stardive_Notes.md. The loopback /mcp endpoint serves the "
                + "same local agent on http://127.0.0.1:8765/mcp.");
        v1Hint.setTextSize(13);
        v1Hint.setTextColor(0xFF737373);
        v1Hint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(v1Hint);

        // ---- v1.1.0 controls appended cleanly to Section 5 ----
        TextView v11Label = new TextView(this);
        v11Label.setText("v1.1.0: BYOK Provider Engine & Ad-Free AI Browser");
        v11Label.setTextSize(14);
        v11Label.setTextColor(0xFFFFFFFF);
        v11Label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        v11Label.setPadding(0, dp(8), 0, dp(6));
        root.addView(v11Label);

        ProviderEngine.Config initialCfg = ProviderEngine.load(this);
        currentProviderId = initialCfg.providerId;

        for (ProviderEngine.Preset preset : ProviderEngine.presets()) {
            String label = preset.label;
            if (preset.isLocal()) {
                label = "Local Server (" + preset.baseUrl + ")";
            }
            addButton(root, "Preset: " + label, v -> selectProviderPreset(preset.id));
        }

        baseUrlInput = new EditText(this);
        baseUrlInput.setHint("Provider Base URL");
        baseUrlInput.setText(initialCfg.baseUrl);
        baseUrlInput.setTextSize(13);
        baseUrlInput.setSingleLine(true);
        baseUrlInput.setPadding(dp(6), dp(8), dp(6), dp(8));
        root.addView(baseUrlInput, matchWrap(0, 0, 0, dp(6)));

        modelInput = new EditText(this);
        modelInput.setHint("Model ID");
        modelInput.setText(initialCfg.model);
        modelInput.setTextSize(13);
        modelInput.setSingleLine(true);
        modelInput.setPadding(dp(6), dp(8), dp(6), dp(8));
        root.addView(modelInput, matchWrap(0, 0, 0, dp(6)));

        providerKeyInput = makeSecretField("Provider API Key (masked, encrypted)");
        root.addView(providerKeyInput, matchWrap(0, 0, 0, dp(6)));

        providerStatus = new TextView(this);
        providerStatus.setTextSize(13);
        providerStatus.setTextColor(0xFF262626);
        providerStatus.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(providerStatus);
        refreshProviderStatus();

        addButton(root, "Save Provider Config", v -> saveProviderConfig());
        addButton(root, "Test Provider", v -> testProviderConfig());
        addButton(root, "Open Ad-Free Browser", v -> AdFreeAiBrowserActivity.open(this, "https://www.google.com"));

        TextView v11Hint = new TextView(this);
        v11Hint.setText("BYOK Provider Engine: pick a preset or enter any OpenAI-compatible Base URL + Model ID + API Key. "
                + "Keys are encrypted with Android Keystore AES/GCM/NoPadding and never logged. "
                + "Ad-Free Browser blocks ad/tracker/video-ad requests and hides ad containers with CSS + MutationObserver. "
                + "Agent tools: open_adfree_browser, extract_web_elements, click_web_id, type_web_id.");
        v11Hint.setTextSize(13);
        v11Hint.setTextColor(0xFF737373);
        v11Hint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(v11Hint);

        // ---- v1.2.0 controls appended cleanly to Section 5 ----
        TextView v12Label = new TextView(this);
        v12Label.setText("v1.2.0: Instant Voice, 0ms Live Screen Vision & Human Gestures");
        v12Label.setTextSize(14);
        v12Label.setTextColor(0xFFFFFFFF);
        v12Label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        v12Label.setPadding(0, dp(8), 0, dp(6));
        root.addView(v12Label);

        final TextView gestureStatus = new TextView(this);
        gestureStatus.setTextSize(13);
        gestureStatus.setTextColor(0xFF262626);
        gestureStatus.setPadding(dp(2), 0, dp(2), dp(6));
        gestureStatus.setText("Gesture mode: " + Prefs.getGestureMode(this));
        root.addView(gestureStatus);

        addButton(root, "Gesture: Straight (~90ms)", v -> {
            Prefs.setGestureMode(this, HumanGestureEngine.MODE_STRAIGHT);
            gestureStatus.setText("Gesture mode: " + Prefs.getGestureMode(this));
            toast("Gesture mode: straight");
        });
        addButton(root, "Gesture: Human Curve (default)", v -> {
            Prefs.setGestureMode(this, HumanGestureEngine.MODE_HUMAN_CURVE);
            gestureStatus.setText("Gesture mode: " + Prefs.getGestureMode(this));
            toast("Gesture mode: human curve");
        });
        addButton(root, "Gesture: Orbit Arc (circular / joystick)", v -> {
            Prefs.setGestureMode(this, HumanGestureEngine.MODE_ORBIT_ARC);
            gestureStatus.setText("Gesture mode: " + Prefs.getGestureMode(this));
            toast("Gesture mode: orbit arc");
        });

        addButton(root, "GUI Grounding: GUI-Owl-1.5",
                v -> selectProviderPreset(ProviderEngine.PRESET_GUI_OWL));
        addButton(root, "GUI Grounding: UI-TARS-1.5",
                v -> selectProviderPreset(ProviderEngine.PRESET_UI_TARS));
        addButton(root, "GUI Grounding: Open-AutoGLM (autoglm-phone)",
                v -> selectProviderPreset(ProviderEngine.PRESET_AUTOGLM));

        CheckBox liveVoiceMode = new CheckBox(this);
        liveVoiceMode.setText("Mode A: Gemini Live audio-to-audio voice (no popup, WebSocket)");
        liveVoiceMode.setTextSize(14);
        liveVoiceMode.setChecked(Prefs.isLiveVoiceMode(this));
        liveVoiceMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Prefs.setLiveVoiceMode(MainActivity.this, isChecked);
            toast(isChecked ? "Live voice mode ON - tap pill to talk"
                    : "Live voice mode OFF - using fast BYOK voice");
        });
        root.addView(liveVoiceMode);

        CheckBox streamingTts = new CheckBox(this);
        streamingTts.setText("Mode B: First-Clause streaming TTS (fast VAD ~400ms + SSE)");
        streamingTts.setTextSize(14);
        streamingTts.setChecked(Prefs.isStreamingTtsEnabled(this));
        streamingTts.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setStreamingTtsEnabled(MainActivity.this, isChecked));
        root.addView(streamingTts);

        CheckBox liveVisionCache = new CheckBox(this);
        liveVisionCache.setText("0ms pre-cached live screen vision (540p JPEG in RAM)");
        liveVisionCache.setTextSize(14);
        liveVisionCache.setChecked(Prefs.isLiveVisionCacheEnabled(this));
        liveVisionCache.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setLiveVisionCacheEnabled(MainActivity.this, isChecked));
        root.addView(liveVisionCache);

        TextView v12Hint = new TextView(this);
        v12Hint.setText("Voice toggles: \"straight mode\", \"human curve\", \"orbit arc\", "
                + "\"live mode on/off\". Mode A streams raw 16kHz mic audio + silent 540p "
                + "Accessibility frames over Gemini Live BidiGenerateContent with instant barge-in. "
                + "Mode B streams BYOK SSE tokens and starts First-Clause TTS on the first 4-6 words "
                + "or punctuation (. ! ? ,). GUI-grounding presets map 0-1000 coordinates to pixels "
                + "with 400ms Check-Then-Act and 2x zoom_region retry. Quick Settings tile: Stardive.");
        v12Hint.setTextSize(13);
        v12Hint.setTextColor(0xFF737373);
        v12Hint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(v12Hint);

        // ---- v1.3.0 controls appended cleanly to Section 5 ----
        TextView v13Label = new TextView(this);
        v13Label.setText("v1.3.0: Smart App-Aware Quick Write & Zero-Touch Live Voice Coach");
        v13Label.setTextSize(14);
        v13Label.setTextColor(0xFFFFFFFF);
        v13Label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        v13Label.setPadding(0, dp(8), 0, dp(6));
        root.addView(v13Label);

        CheckBox quickWriteToggle = new CheckBox(this);
        quickWriteToggle.setText("Quick Write (double Volume Up in any text field)");
        quickWriteToggle.setTextSize(14);
        quickWriteToggle.setChecked(Prefs.isQuickWriteEnabled(this));
        quickWriteToggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Prefs.setQuickWriteEnabled(MainActivity.this, isChecked);
            toast(isChecked ? "Quick Write ON - double Volume Up in a text field"
                    : "Quick Write OFF");
        });
        root.addView(quickWriteToggle);

        CheckBox coachModeToggle = new CheckBox(this);
        coachModeToggle.setText("Coach Mode (watch-only live voice coach, touch blocked)");
        coachModeToggle.setTextSize(14);
        coachModeToggle.setChecked(Prefs.isCoachMode(this));
        coachModeToggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Prefs.setCoachMode(MainActivity.this, isChecked);
            CoachModeController.syncWithPrefs(MainActivity.this);
            toast(isChecked ? "Coach mode ON - watch-only, touch blocked"
                    : "Coach mode OFF");
        });
        root.addView(coachModeToggle);

        TextView v13Hint = new TextView(this);
        v13Hint.setText("Quick Write: double-press Volume Up within 600ms while a normal EditText is focused. "
                + "WhatsApp, WhatsApp Business, Instagram, Telegram and Snapchat use direct casual dictation; "
                + "Gmail, Email, LinkedIn, Docs, Chrome and other apps read visible screen context and draft "
                + "a polished reply through your BYOK provider. Stardive NEVER presses Send/Enter/click; it only "
                + "inserts text with ACTION_SET_TEXT so you review and tap Send manually. Password, OTP and "
                + "banking/UPI apps/fields are hard-blocked. Coach Mode is strictly watch-only: LiveScreenCache "
                + "frames/UI updates produce ultra-short spoken callouts (minimap/zone/HP/study cues) while ALL "
                + "touch, gesture, click and type actions are hard-blocked. Voice: \"quick write on/off\", "
                + "\"coach mode on/off\". Emergency kill switch: 3x Volume Down.");
        v13Hint.setTextSize(13);
        v13Hint.setTextColor(0xFF737373);
        v13Hint.setPadding(dp(2), 0, dp(2), dp(8));
        root.addView(v13Hint);

        // ---- v1.6.0 live controls appended cleanly to Section 5 ----
        TextView v16Label = new TextView(this);
        v16Label.setText("v1.6.0: Notification Brain, Per-App Rules, Flows & Routines");
        v16Label.setTextSize(13);
        v16Label.setTextColor(0xFFFFFFFF);
        v16Label.setPadding(dp(2), dp(8), dp(2), dp(4));
        root.addView(v16Label);

        Button notifBrainBtn = new Button(this);
        boolean notifOn = StardiveNotificationService.isListenerEnabled(this);
        notifBrainBtn.setText(notifOn
                ? "Notification Brain: ON (Read-Only, OTP/Bank blocked)"
                : "Enable Notification Brain (Read-Only)");
        notifBrainBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception e) {
                toast("Notification listener settings unavailable");
            }
        });
        root.addView(notifBrainBtn);

        Button inspectBrainBtn = new Button(this);
        inspectBrainBtn.setText("View Saved Flows, App Rules & Routines");
        inspectBrainBtn.setOnClickListener(v -> showBrainDashboardDialog());
        root.addView(inspectBrainBtn);

        Button devCheckBtn = new Button(this);
        devCheckBtn.setText("v1.7.0: Run Termux Dev Check (git status)");
        devCheckBtn.setOnClickListener(v -> runTermuxDevCheckDialog());
        root.addView(devCheckBtn);

        for (int idx = classicStartIndex; idx < root.getChildCount(); idx++) {
            root.getChildAt(idx).setVisibility(View.GONE);
        }
        applyDarkTheme(root);
        return scroll;
    }

    private void showBrainDashboardDialog() {
        List<String> slots = VisualMemoryStore.listSlots(this);
        List<String> flows = FlowRecorder.listFlowNames(this);
        List<String> routines = RoutineScheduler.listLabels(this);
        String rulesSummary = AppMemoryStore.summaryAll(this);
        boolean notifOn = StardiveNotificationService.isListenerEnabled(this);
        StringBuilder sb = new StringBuilder();
        sb.append("Notification Brain: ").append(notifOn ? "ON" : "OFF")
                .append(" (buffered: ").append(StardiveNotificationService.getRecentCount()).append(")\n\n");
        sb.append("3-Slot Visual Memory (").append(slots.size()).append("/").append(VisualMemoryStore.MAX_SLOTS).append("):\n")
                .append(slots.isEmpty() ? "  Empty (say: is UI ko slot 1 me yaad rakh lo)" : "  " + String.join("\n  ", slots))
                .append("\n\n");
        sb.append("Saved 0-LLM Flows (").append(flows.size()).append("):\n")
                .append(flows.isEmpty() ? "  None yet (say: save flow <name>)" : "  " + String.join(", ", flows))
                .append("\n\n");
        sb.append("Scheduled Daily Routines (").append(routines.size()).append("):\n")
                .append(routines.isEmpty() ? "  None yet (say: roz 07:00 baje <task>)" : "  " + String.join("\n  ", routines))
                .append("\n\n");
        sb.append("Per-App Learned Rules:\n").append(rulesSummary);
        new AlertDialog.Builder(this)
                .setTitle("Stardive v1.6.0 Brain & Routines")
                .setMessage(sb.toString())
                .setPositiveButton("Close", null)
                .setNeutralButton("Clear Routines", (d, w) -> {
                    RoutineScheduler.clearAll(this);
                    toast("Routines cleared");
                })
                .show();
    }

    private void runTermuxDevCheckDialog() {
        toast("Checking Termux dev bridge (127.0.0.1:8766)...");
        new Thread(() -> {
            final TermuxDevRunner.DevResult res = TermuxDevRunner.runAllowlisted("git_status");
            runOnUiThread(() -> {
                String body = res.ok
                        ? (res.output.isEmpty() ? "Working tree clean (exit 0)." : res.output)
                        : res.error;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(res.ok ? "Termux Dev: git status" : "Termux Dev Bridge")
                        .setMessage(body)
                        .setPositiveButton("OK", null)
                        .show();
            });
        }, "stardive-dev-check").start();
    }

    private void selectProviderPreset(String presetId) {
        ProviderEngine.Preset preset = ProviderEngine.preset(presetId);
        currentProviderId = preset.id;
        if (baseUrlInput != null) {
            baseUrlInput.setText(preset.baseUrl);
        }
        if (modelInput != null) {
            modelInput.setText(preset.model);
        }
        try {
            ProviderEngine.savePreset(this, preset.id);
        } catch (Exception e) {
            toast("Could not save preset: " + sanitizeVaultError(e));
        }
        refreshProviderStatus();
        toast("Provider preset: " + preset.label);
    }

    private void saveProviderConfig() {
        String base = baseUrlInput == null ? "" : baseUrlInput.getText().toString().trim();
        String model = modelInput == null ? "" : modelInput.getText().toString().trim();
        String key = providerKeyInput == null ? "" : providerKeyInput.getText().toString().trim();
        try {
            ProviderEngine.save(this, currentProviderId, base, model, key);
            if (providerKeyInput != null) {
                providerKeyInput.setText("");
            }
            refreshProviderStatus();
            toast("Provider config saved");
        } catch (Exception e) {
            refreshProviderStatus();
            toast("Provider save error: " + sanitizeVaultError(e, key));
        }
    }

    private void testProviderConfig() {
        if (testStatus != null) {
            testStatus.setText("Provider test: testing...");
        }
        final String base = baseUrlInput == null ? "" : baseUrlInput.getText().toString().trim();
        final String model = modelInput == null ? "" : modelInput.getText().toString().trim();
        final String key = providerKeyInput == null ? "" : providerKeyInput.getText().toString().trim();
        new Thread(() -> {
            String result;
            try {
                ProviderEngine.save(MainActivity.this, currentProviderId, base, model, key);
                result = GeminiClient.testKey(MainActivity.this);
            } catch (Exception e) {
                result = "Provider test failed: " + sanitizeVaultError(e, key);
            }
            final String finalResult = result;
            runOnUiThread(() -> {
                if (providerKeyInput != null && !key.isEmpty()) {
                    providerKeyInput.setText("");
                }
                refreshProviderStatus();
                if (testStatus != null) {
                    testStatus.setText("Provider test: " + finalResult);
                }
                toast(finalResult);
            });
        }, "stardive-provider-test").start();
    }

    private void refreshProviderStatus() {
        if (providerStatus == null) {
            return;
        }
        ProviderEngine.Config cfg = ProviderEngine.load(this);
        currentProviderId = cfg.providerId;
        ProviderEngine.Preset preset = ProviderEngine.preset(cfg.providerId);
        String keyState = cfg.isGemini()
                ? (ProviderEngine.isConfigured(this) ? "Gemini key(s) saved" : "no Gemini key saved")
                : (cfg.apiKey.isEmpty() ? (cfg.isLocal() ? "key optional" : "key not saved") : "key saved (encrypted)");
        providerStatus.setText("Provider: " + preset.label
                + " \u2022 Base URL: " + cfg.baseUrl
                + " \u2022 Model: " + cfg.model
                + " \u2022 " + keyState);
    }

    private void copyMcpConfig() {
        String config = "{\n"
                + "  \"mcpServers\": {\n"
                + "    \"stardive\": {\n"
                + "      \"command\": \"python3\",\n"
                + "      \"args\": [\"~/freefall-mobile/android_mcp.py\"],\n"
                + "      \"env\": {\"SKY_PILOT_TOKEN\": \"<copy local token>\"}\n"
                + "    }\n"
                + "  }\n"
                + "}";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Stardive MCP config", config));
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
                toast("Open Settings > Apps > Stardive > Battery > Unrestricted");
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
                        toast("Add Stardive widget to home screen");
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        toast("Long-press home screen > Widgets > Stardive");
    }

    private EditText makeSecretField(String hint) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setHintTextColor(0xFF737373);
        field.setTextColor(0xFFFFFFFF);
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
        label.setTextColor(0xFF8E8E93);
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
            empty.setText("No saved sessions yet. Tap the Stardive status pill and speak to start one.");
            empty.setTextSize(14);
            empty.setTextColor(0xFF737373);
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
                summary.setTextColor(0xFFFFFFFF);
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
                        label = "Stardive";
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
        body.setTextColor(0xFFFFFFFF);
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
        b.setBackground(roundedBox(0xFF0D0D0D, 0xFF262626, 12));
        b.setTextColor(0xFFFFFFFF);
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
        boolean running = isPillRunning();
        StringBuilder sb = new StringBuilder();
        sb.append(overlay ? "\u2713" : "\u2717").append(" Overlay permission\n");
        sb.append(acc ? "\u2713" : "\u2717").append(" Accessibility service (Screen Agent)\n");
        sb.append(mic ? "\u2713" : "\u2717").append(" Microphone permission\n");
        sb.append("\u2022 Dry-run: ").append(Prefs.isDryRun(this) ? "ON" : "OFF").append("\n");
        sb.append("\u2022 Status pill: ").append(running ? "running" : "stopped");
        statusView.setText(sb.toString());
        pillView.setText(running
                ? "Status pill is active. Tap to talk, tap again to expand Mute and Stop."
                : "Status pill is not running. Start it below or use the live preview above.");
    }

    private void previewNextPillState() {
        if (previewPill == null) {
            return;
        }
        StatusBarIslandOverlay.State[] states = StatusBarIslandOverlay.State.values();
        previewStateIndex = (previewStateIndex + 1) % states.length;
        StatusBarIslandOverlay.State state = states[previewStateIndex];
        previewPill.setState(state);
        if (previewLabel != null) {
            previewLabel.setText("Live pill preview: " + state.name()
                    + "\nCycle all 7 states instantly -\nno API key or Termux needed.");
        }
        if (isPillRunning()) {
            try {
                Intent update = new Intent(this, OverlayService.class);
                update.setAction(OverlayService.ACTION_PREVIEW_STATE);
                update.putExtra(OverlayService.EXTRA_PILL_STATE, state.name());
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

    private int previewStateIndex = 0;

    private boolean isPillRunning() {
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

    private void startPill() {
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
            toast("Grant microphone permission, then start the status pill again");
            return;
        }
        try {
            startForegroundService(new Intent(this, OverlayService.class));
            toast("Status pill started");
        } catch (Exception e) {
            toast("Could not start status pill: " + e.getMessage());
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
                        + "\u201cStardive Screen Agent\u201d, then check again.";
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

    private android.graphics.drawable.GradientDrawable pillBox(int fill, int radiusDp) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout settingsCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pillBox(0xFF161616, 20));
        return card;
    }

    private void addSettingsRow(LinearLayout card, String iconGlyph, String label,
                                String rightValue, boolean withDivider,
                                View.OnClickListener listener) {
        if (withDivider) {
            View div = new View(this);
            div.setBackgroundColor(0xFF262626);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1);
            dlp.leftMargin = dp(54);
            dlp.rightMargin = dp(16);
            card.addView(div, dlp);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(15), dp(16), dp(15));
        row.setOnClickListener(listener);

        TextView icon = new TextView(this);
        icon.setText(iconGlyph);
        icon.setTextSize(18);
        icon.setTextColor(0xFFD8B4FE);
        icon.setGravity(Gravity.CENTER);
        row.addView(icon, new LinearLayout.LayoutParams(dp(26), dp(26)));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(15.5f);
        tv.setTextColor(0xFFE5E5E5);
        tv.setPadding(dp(14), 0, dp(8), 0);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rightValue != null && !rightValue.isEmpty()) {
            TextView rv = new TextView(this);
            rv.setText(rightValue);
            rv.setTextSize(13.5f);
            rv.setTextColor(0xFF737373);
            rv.setPadding(0, 0, dp(6), 0);
            row.addView(rv);
        }

        TextView chev = new TextView(this);
        chev.setText("\u203A");
        chev.setTextSize(20);
        chev.setTextColor(0xFF666666);
        row.addView(chev);

        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void triggerStartListening() {
        Prefs.setCoachMode(this, false);
        if (!Settings.canDrawOverlays(this)
                || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            startPill();
            return;
        }
        try {
            Intent li = new Intent(this, OverlayService.class);
            li.setAction(OverlayService.ACTION_START_LISTENING);
            startForegroundService(li);
            toast("Listening... bolo: YouTube kholo / niche / band ho ja");
        } catch (Exception e) {
            toast("Mic start error: " + e.getMessage());
        }
    }

    private void togglePillPositionLive() {
        boolean next = !Prefs.isPillBelowStatusBar(this);
        Prefs.setPillBelowStatusBar(this, next);
        if (isPillRunning()) {
            Intent ri = new Intent(this, OverlayService.class);
            ri.setAction(OverlayService.ACTION_REPOSITION_PILL);
            try {
                startService(ri);
            } catch (Exception ignored) {
            }
        }
        toast(next ? "Pill: Below status bar" : "Pill: Top notch");
    }

    private void showQuickPermissionsDialog() {
        String[] items = {
                "Overlay permission (" + (Settings.canDrawOverlays(this) ? "ON" : "OFF") + ")",
                "Accessibility Screen Agent (" + (isAccessibilityEnabled() ? "ON" : "OFF") + ")",
                "Microphone + Notifications"
        };
        new AlertDialog.Builder(this)
                .setTitle("Permissions")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) {
                        }
                    } else if (which == 1) {
                        try {
                            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        } catch (Exception ignored) {
                        }
                    } else {
                        requestRuntimePermissions();
                    }
                })
                .show();
    }

    private void toggleClassicControls(LinearLayout root) {
        classicOpen = !classicOpen;
        int vis = classicOpen ? View.VISIBLE : View.GONE;
        for (int idx = classicStartIndex; idx < root.getChildCount(); idx++) {
            root.getChildAt(idx).setVisibility(vis);
        }
    }

    private void openClassicControls(LinearLayout root) {
        if (!classicOpen) {
            toggleClassicControls(root);
        }
    }

    private android.graphics.drawable.GradientDrawable roundedBox(int fill, int stroke, int radiusDp) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private void applyDarkTheme(View v) {
        if (v instanceof CheckBox) {
            ((CheckBox) v).setTextColor(0xFFE5E5E5);
        } else if (v instanceof EditText) {
            EditText et = (EditText) v;
            et.setTextColor(0xFFFFFFFF);
            et.setHintTextColor(0xFF64748B);
            et.setBackground(roundedBox(0xFF050505, 0xFF262626, 10));
            et.setPadding(dp(12), dp(10), dp(12), dp(10));
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyDarkTheme(vg.getChildAt(i));
            }
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void showQuickApiKeyDialog() {
        final EditText input = new EditText(this);
        input.setHint("Paste Gemini API key (AIza...)");
        input.setSingleLine(true);
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0xFF777777);
        input.setPadding(dp(16), dp(14), dp(16), dp(14));
        new AlertDialog.Builder(this)
                .setTitle("Gemini API key")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String k = input.getText() == null ? "" : input.getText().toString().trim();
                    if (k.isEmpty()) {
                        toast("Key cannot be empty");
                        return;
                    }
                    try {
                        SecureVault.saveKey(this, SecureVault.KEY_1, k);
                        toast("API key saved securely");
                        refreshStatus();
                    } catch (Exception e) {
                        toast("Could not save key: " + e.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showQuickChatDialog() {
        final EditText input = new EditText(this);
        input.setHint("Type a command or ask Stardive...");
        input.setSingleLine(true);
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0xFF777777);
        input.setPadding(dp(16), dp(14), dp(16), dp(14));
        new AlertDialog.Builder(this)
                .setTitle("Stardive Chat")
                .setView(input)
                .setPositiveButton("Send", (d, w) -> {
                    String cmd = input.getText() == null ? "" : input.getText().toString().trim();
                    if (cmd.isEmpty()) {
                        return;
                    }
                    if (!isPillRunning()) {
                        startPill();
                    }
                    Intent send = new Intent(this, OverlayService.class);
                    send.setAction(OverlayService.ACTION_RUN_COMMAND);
                    send.putExtra(OverlayService.EXTRA_COMMAND, cmd);
                    try {
                        startService(send);
                        toast("Running: " + cmd);
                    } catch (Exception e) {
                        toast("Start Stardive pill first");
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private String getInstalledVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.7.0";
        }
    }
}
