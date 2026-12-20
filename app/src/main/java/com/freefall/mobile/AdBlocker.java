package com.freefall.mobile;

import java.util.Locale;

/**
 * Stardive two-layer ad/tracker URL matcher (Layer 1 network interception).
 * Pure Java with zero Android dependencies so it can be unit-tested.
 */
public final class AdBlocker {
    public static final String[] BLOCKED_DOMAINS = new String[]{
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "taboola.com", "outbrain.com", "pubmatic.com",
            "rubiconproject.com", "openx.net", "criteo.com", "appnexus.com",
            "adsrvr.org", "adnxs.com", "unityads.unity3d.com", "applovin.com",
            "vungle.com", "inmobi.com", "ironsrc.com", "chartboost.com",
            "moatads.com", "scorecardresearch.com", "amazon-adsystem.com",
            "googletagservices.com", "adcolony.com", "tapjoy.com", "supersonicads.com",
            "mopub.com", "flurry.com", "yieldmo.com", "teads.tv", "spotxchange.com",
            "springserve.com", "tremorhub.com", "teads.com", "connatix.com",
            "aniview.com", "primis.tech", "media.net", "revcontent.com"
    };

    public static final String[] BLOCKED_PATTERNS = new String[]{
            "doubleclick", "googlesyndication", "googleadservices", "adservice",
            "taboola", "outbrain", "pubmatic", "rubiconproject", "openx", "criteo",
            "appnexus", "adsrvr", "adnxs", "unityads", "applovin", "vungle",
            "inmobi", "ironsrc", "chartboost", "moatads", "scorecardresearch",
            "amazon-adsystem", "facebook.net/tr", "/pagead/", "/pageads/", "/ads/",
            "/adserver", "/adframe", "/adservice", "/advertisement", "vast", "vmap",
            "ima3.js", "/prebid", "/adsystem", "adsbygoogle", "pre-roll", "preroll",
            "video-ad", "videoad", "popup-backdrop", "sponsored-content",
            "google-analytics.com", "googletagmanager.com", "scorecardresearch"
    };

    private AdBlocker() {
    }

    public static boolean isBlockedUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || lower.startsWith("data:") || lower.startsWith("blob:")
                || lower.startsWith("about:")) {
            return false;
        }
        for (String domain : BLOCKED_DOMAINS) {
            if (lower.contains("://" + domain) || lower.contains("." + domain)
                    || lower.startsWith(domain) || lower.contains("/" + domain)) {
                return true;
            }
        }
        for (String pattern : BLOCKED_PATTERNS) {
            if (lower.contains(pattern)) {
                return true;
            }
        }
        return false;
    }
}
