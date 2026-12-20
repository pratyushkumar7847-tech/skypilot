package com.freefall.mobile;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Reverse-engineered in-app GitHub Releases updater (from saadkamal/opensky
 * and AlexanderDetkov/droid). Uses plain HttpURLConnection with zero third-party
 * dependencies so the user can check and grab the latest Stardive APK in 1 tap.
 */
public final class GitHubAutoUpdater {

    public static final String REPO_SLUG = "pratyushkumar7847-tech/skypilot";
    public static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/" + REPO_SLUG + "/releases/latest";
    public static final String RELEASES_WEB_URL =
            "https://github.com/" + REPO_SLUG + "/releases";

    public static final class UpdateInfo {
        public final boolean available;
        public final String latestTag;
        public final String apkUrl;
        public final String pageUrl;
        public final String message;

        public UpdateInfo(boolean available, String latestTag, String apkUrl,
                          String pageUrl, String message) {
            this.available = available;
            this.latestTag = latestTag;
            this.apkUrl = apkUrl;
            this.pageUrl = pageUrl;
            this.message = message;
        }
    }

    public interface Callback {
        void onResult(UpdateInfo info);
    }

    private GitHubAutoUpdater() {
    }

    public static void checkLatestReleaseAsync(Context context, String currentVersion, Callback cb) {
        if (cb == null) {
            return;
        }
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            UpdateInfo info = checkBlocking(currentVersion);
            main.post(() -> cb.onResult(info));
        }, "stardive-updater").start();
    }

    private static UpdateInfo checkBlocking(String currentVersion) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(LATEST_RELEASE_API);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "Stardive-Android-Updater");
            int code = conn.getResponseCode();
            if (code != 200) {
                return new UpdateInfo(false, "", "", RELEASES_WEB_URL,
                        "Open GitHub Releases (HTTP " + code + ")");
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
            JSONObject json = new JSONObject(sb.toString());
            String tag = json.optString("tag_name", "").trim();
            String htmlUrl = json.optString("html_url", RELEASES_WEB_URL).trim();
            String apkUrl = "";
            JSONArray assets = json.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    String name = asset.optString("name", "");
                    if (name.endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url", "");
                        break;
                    }
                }
            }
            String normCur = normalizeVersion(currentVersion);
            String normLatest = normalizeVersion(tag);
            boolean newer = !normLatest.isEmpty() && !normLatest.equals(normCur);
            String msg = newer
                    ? "New update " + tag + " ready — tap to download APK"
                    : "You're on the latest build (" + (tag.isEmpty() ? currentVersion : tag) + ")";
            return new UpdateInfo(newer, tag, apkUrl, htmlUrl, msg);
        } catch (Exception e) {
            return new UpdateInfo(false, "", "", RELEASES_WEB_URL,
                    "Could not check updates: " + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public static void openUpdateDownload(Context context, UpdateInfo info) {
        if (context == null) {
            return;
        }
        String target = (info != null && info.apkUrl != null && !info.apkUrl.isEmpty())
                ? info.apkUrl
                : (info != null && info.pageUrl != null && !info.pageUrl.isEmpty()
                        ? info.pageUrl
                        : RELEASES_WEB_URL);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    private static String normalizeVersion(String v) {
        if (v == null) {
            return "";
        }
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        return s;
    }
}
