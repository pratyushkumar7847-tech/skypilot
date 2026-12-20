package com.freefall.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stardive Ad-Free AI Browser.
 *
 * Plain Android WebView with Brave-style two-layer blocking:
 *   Layer 1: shouldInterceptRequest() blocks ad/tracker/video-ad domains and
 *            patterns via AdBlocker and returns an empty 200 text/plain body.
 *   Layer 2: onPageFinished() injects CSS + a MutationObserver that hides ad
 *            containers, sticky banners, video pre-roll overlays and popup
 *            backdrops, including dynamically added nodes.
 *
 * AI Web Control JS bridge exposes open_adfree_browser(url),
 * extract_web_elements(), click_web_id(id), type_web_id(id, text) to the
 * local agent and to page scripts via window.__stardive / StardiveBridge.
 */
public class AdFreeAiBrowserActivity extends Activity {
    public static final String EXTRA_URL = "url";
    private static final String HOME_URL = "https://www.google.com";

    private static final String AD_BLOCK_CSS =
            "[id*=\"ad-\"], [id*=\"ads\"], [id^=\"ad_\"], [class*=\"ad-banner\"],"
            + " [class*=\"ad-container\"], [class*=\"ad-slot\"], [class*=\"ad-unit\"],"
            + " [class*=\"advertisement\"], [class*=\"adsbygoogle\"], .adsbygoogle,"
            + " .ad, .ads, .advert, .ad-wrapper, .ad-banner, .ad-container, .ad-slot,"
            + " .video-ads, .ytp-ad-module, .ytp-ad-overlay-container,"
            + " .ytp-ad-overlay-slot, .ytp-ad-image-overlay, .preroll, .pre-roll,"
            + " .pre-roll-ad, .video-ad, .video-ad-overlay, .ad-overlay,"
            + " [class*=\"sticky-ad\"], [class*=\"sticky-banner\"],"
            + " [id*=\"sticky-ad\"], [id*=\"sticky-banner\"],"
            + " [class*=\"sponsored\"], [id*=\"sponsored\"],"
            + " .popup-backdrop, .modal-backdrop, [id*=\"popup-backdrop\"],"
            + " [class*=\"popup-overlay\"], [class*=\"paywall-overlay\"],"
            + " iframe[src*=\"doubleclick\"], iframe[src*=\"googlesyndication\"],"
            + " iframe[src*=\"googleadservices\"], iframe[src*=\"/pagead/\"],"
            + " ins.adsbygoogle, div[id^=\"google_ads_iframe\"]"
            + " { display: none !important; visibility: hidden !important;"
            + " opacity: 0 !important; pointer-events: none !important; }";

    private static final String AD_BLOCK_JS =
            "(function(){"
            + "if(window.__stardiveAdBlockInstalled){return;}"
            + "window.__stardiveAdBlockInstalled=true;"
            + "var css=" + JSONObject.quote(AD_BLOCK_CSS) + ";"
            + "var style=document.createElement('style');"
            + "style.id='stardive-adblock-style';style.textContent=css;"
            + "(document.head||document.documentElement).appendChild(style);"
            + "var SEL='[id*=\"ad-\"],[id*=\"ads\"],[class*=\"ad-banner\"],"
            + "[class*=\"ad-container\"],[class*=\"ad-slot\"],[class*=\"advertisement\"],"
            + ".adsbygoogle,.ad,.ads,.advert,.video-ads,.ytp-ad-module,"
            + ".ytp-ad-overlay-container,.preroll,.pre-roll,.video-ad,.video-ad-overlay,"
            + "[class*=\"sticky-ad\"],[class*=\"sticky-banner\"],[id*=\"sticky-ad\"],"
            + "[id*=\"sticky-banner\"],.popup-backdrop,.modal-backdrop,"
            + "[id*=\"popup-backdrop\"],[class*=\"popup-overlay\"]';"
            + "function clean(){try{var nodes=document.querySelectorAll(SEL);"
            + "for(var i=0;i<nodes.length;i++){var el=nodes[i];"
            + "if(el && el.style){el.style.setProperty('display','none','important');"
            + "el.style.setProperty('visibility','hidden','important');"
            + "el.setAttribute('data-stardive-adblocked','1');}}}catch(e){}}"
            + "clean();"
            + "try{var mo=new MutationObserver(function(muts){var hit=false;"
            + "for(var i=0;i<muts.length;i++){if(muts[i].addedNodes && muts[i].addedNodes.length){hit=true;break;}}"
            + "if(hit){clean();}});"
            + "mo.observe(document.documentElement||document,{childList:true,subtree:true});"
            + "}catch(e){}"
            + "})();";

    private static final String WEB_BRIDGE_JS =
            "(function(){"
            + "window.__stardive={"
            + "openAdFreeBrowser:function(url){return StardiveBridge.openAdFreeBrowser(String(url));},"
            + "extractWebElements:function(){return StardiveBridge.extractWebElements();},"
            + "clickWebId:function(id){return StardiveBridge.clickWebId(Number(id));},"
            + "typeWebId:function(id,text){return StardiveBridge.typeWebId(Number(id),String(text));}"
            + "};"
            + "})();";

    private static volatile AdFreeAiBrowserActivity instance;

    private WebView webView;
    private EditText urlInput;
    private TextView blockedPill;
    private final AtomicInteger blockedCount = new AtomicInteger(0);

    public static void open(Context context, String url) {
        Intent intent = new Intent(context, AdFreeAiBrowserActivity.class);
        if (url != null && !url.trim().isEmpty()) {
            intent.putExtra(EXTRA_URL, url.trim());
        }
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    public static String openSync(Context context, String url) {
        open(context, url);
        return "opened:" + (url == null ? "" : url.trim());
    }

    public static String extractWebElementsSync() {
        AdFreeAiBrowserActivity activity = instance;
        if (activity == null) {
            return "{\"ok\":false,\"error\":\"ad-free browser is not open\"}";
        }
        return activity.extractWebElements();
    }

    public static String clickWebIdSync(int id) {
        AdFreeAiBrowserActivity activity = instance;
        if (activity == null) {
            return "{\"ok\":false,\"error\":\"ad-free browser is not open\"}";
        }
        return activity.clickWebId(id);
    }

    public static String typeWebIdSync(int id, String text) {
        AdFreeAiBrowserActivity activity = instance;
        if (activity == null) {
            return "{\"ok\":false,\"error\":\"ad-free browser is not open\"}";
        }
        return activity.typeWebId(id, text);
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        buildUi();
        String initial = HOME_URL;
        if (getIntent() != null && getIntent().getStringExtra(EXTRA_URL) != null) {
            initial = getIntent().getStringExtra(EXTRA_URL);
        }
        loadUrl(initial);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0F172A);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(0xFF111827);
        toolbar.setPadding(dp(6), dp(6), dp(6), dp(6));

        Button back = new Button(this);
        back.setText("\u2190");
        back.setAllCaps(false);
        back.setTextColor(Color.WHITE);
        back.setBackgroundColor(0xFF23252B);
        back.setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
            } else {
                finish();
            }
        });
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(40)));

        urlInput = new EditText(this);
        urlInput.setSingleLine(true);
        urlInput.setTextColor(Color.WHITE);
        urlInput.setHintTextColor(0xFF94A3B8);
        urlInput.setHint("Search or enter address");
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setBackgroundColor(0xFF1F2937);
        urlInput.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        urlLp.leftMargin = dp(6);
        urlLp.rightMargin = dp(6);
        toolbar.addView(urlInput, urlLp);

        Button go = new Button(this);
        go.setText("Go");
        go.setAllCaps(false);
        go.setTextColor(Color.WHITE);
        go.setBackgroundColor(0xFF0F766E);
        go.setOnClickListener(v -> loadUrl(urlInput.getText().toString()));
        toolbar.addView(go, new LinearLayout.LayoutParams(dp(48), dp(40)));

        blockedPill = new TextView(this);
        blockedPill.setText("Blocked: 0");
        blockedPill.setTextColor(Color.WHITE);
        blockedPill.setTextSize(11);
        blockedPill.setGravity(Gravity.CENTER);
        blockedPill.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xFF23252B);
        pillBg.setCornerRadius(dp(12));
        blockedPill.setBackground(pillBg);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.leftMargin = dp(4);
        toolbar.addView(blockedPill, pillLp);

        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request == null || request.getUrl() == null
                        ? "" : request.getUrl().toString();
                return intercept(url);
            }

            @Override
            @SuppressWarnings("deprecation")
            public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return intercept(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (view == null) {
                    return;
                }
                view.evaluateJavascript(AD_BLOCK_JS, null);
                view.evaluateJavascript(WEB_BRIDGE_JS, null);
            }
        });
        webView.addJavascriptInterface(new WebBridge(), "StardiveBridge");
        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private WebResourceResponse intercept(String url) {
        if (url == null || url.isEmpty()) {
            return null;
        }
        if (AdBlocker.isBlockedUrl(url)) {
            int count = blockedCount.incrementAndGet();
            runOnUiThread(() -> updateBlockedPill(count));
            try {
                WebResourceResponse empty = new WebResourceResponse("text/plain", "utf-8",
                        new ByteArrayInputStream(new byte[0]));
                empty.setStatusCodeAndReasonPhrase(200, "OK");
                return empty;
            } catch (Exception e) {
                return new WebResourceResponse("text/plain", "utf-8",
                        new ByteArrayInputStream(new byte[0]));
            }
        }
        return null;
    }

    private void updateBlockedPill(int count) {
        if (blockedPill != null) {
            blockedPill.setText("Blocked: " + count);
        }
    }

    private void loadUrl(String raw) {
        String input = raw == null ? "" : raw.trim();
        if (input.isEmpty()) {
            input = HOME_URL;
        }
        if (!input.contains("://") && !input.startsWith("about:")) {
            if (input.contains(" ") || !input.contains(".")) {
                input = "https://www.google.com/search?q="
                        + android.net.Uri.encode(input);
            } else {
                input = "https://" + input;
            }
        }
        if (urlInput != null) {
            urlInput.setText(input);
        }
        if (webView != null) {
            webView.loadUrl(input);
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        if (webView != null) {
            try {
                webView.removeJavascriptInterface("StardiveBridge");
                webView.loadUrl("about:blank");
                webView.destroy();
            } catch (Exception ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }

    private String extractWebElements() {
        String js = "(function(){"
                + "var all=document.querySelectorAll('a,button,input,select,textarea,"
                + "[role=button],[role=link],[onclick],[contenteditable=true]');"
                + "var out=[];var n=0;"
                + "for(var i=0;i<all.length && n<120;i++){"
                + "var el=all[i];var r=el.getBoundingClientRect();"
                + "var st=window.getComputedStyle(el);"
                + "if(r.width<=0||r.height<=0||st.visibility==='hidden'||st.display==='none'"
                + "||parseFloat(st.opacity)===0){continue;}"
                + "if(el.getAttribute('data-stardive-adblocked')==='1'){continue;}"
                + "n++;var id=n;el.setAttribute('data-stardive-web-id',String(id));"
                + "var text=(el.innerText||el.textContent||el.value||el.getAttribute('aria-label')"
                + "||el.getAttribute('placeholder')||el.getAttribute('title')||'').trim();"
                + "if(text.length>120){text=text.substring(0,120);}"
                + "var href=el.getAttribute('href')||'';"
                + "out.push({id:id,tag:el.tagName.toLowerCase(),type:el.getAttribute('type')||'',"
                + "text:text,href:href.substring(0,200),x:Math.round(r.left),y:Math.round(r.top),"
                + "w:Math.round(r.width),h:Math.round(r.height)});}"
                + "return JSON.stringify({ok:true,url:location.href,count:out.length,elements:out});"
                + "})()";
        String raw = evalSync(js);
        if (raw == null || raw.isEmpty()) {
            return "{\"ok\":false,\"error\":\"no browser response\"}";
        }
        try {
            JSONObject parsed = new JSONObject(raw);
            if (parsed.has("elements")) {
                return parsed.toString();
            }
        } catch (Exception ignored) {
        }
        return "{\"ok\":true,\"raw\":" + JSONObject.quote(raw) + "}";
    }

    private String clickWebId(int id) {
        if (id <= 0) {
            return "{\"ok\":false,\"error\":\"id must be positive\"}";
        }
        String js = "(function(){"
                + "var el=document.querySelector('[data-stardive-web-id=\"" + id + "\"]');"
                + "if(!el){return JSON.stringify({ok:false,error:'element not found'});}"
                + "try{el.scrollIntoView({block:'center',inline:'center'});}catch(e){}"
                + "try{el.click();}catch(e){return JSON.stringify({ok:false,error:String(e)});}"
                + "return JSON.stringify({ok:true,clicked:" + id + "});"
                + "})()";
        String raw = evalSync(js);
        return raw == null || raw.isEmpty()
                ? "{\"ok\":false,\"error\":\"no browser response\"}" : raw;
    }

    private String typeWebId(int id, String text) {
        if (id <= 0) {
            return "{\"ok\":false,\"error\":\"id must be positive\"}";
        }
        String safeText = text == null ? "" : text;
        String js = "(function(){"
                + "var el=document.querySelector('[data-stardive-web-id=\"" + id + "\"]');"
                + "if(!el){return JSON.stringify({ok:false,error:'element not found'});}"
                + "try{el.focus();}catch(e){}"
                + "var val=" + JSONObject.quote(safeText) + ";"
                + "if(el.isContentEditable){el.textContent=val;}"
                + "else{try{el.value=val;}catch(e){}"
                + "try{el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}}"
                + "return JSON.stringify({ok:true,typed:" + id + "});"
                + "})()";
        String raw = evalSync(js);
        return raw == null || raw.isEmpty()
                ? "{\"ok\":false,\"error\":\"no browser response\"}" : raw;
    }

    private String evalSync(String js) {
        WebView view = webView;
        if (view == null) {
            return "";
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Never block the UI thread; agent calls arrive on worker threads.
            return "";
        }
        final String[] result = new String[1];
        final CountDownLatch latch = new CountDownLatch(1);
        runOnUiThread(() -> {
            try {
                view.evaluateJavascript(js, value -> {
                    result[0] = value;
                    latch.countDown();
                });
            } catch (Exception e) {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) {
                return "";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
        return decodeJsString(result[0]);
    }

    private static String decodeJsString(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "null".equals(trimmed) || "undefined".equals(trimmed)) {
            return "";
        }
        try {
            Object value = new JSONTokener(trimmed).nextValue();
            if (value instanceof String) {
                return (String) value;
            }
            return String.valueOf(value);
        } catch (Exception e) {
            return trimmed;
        }
    }

    public final class WebBridge {
        @JavascriptInterface
        public boolean openAdFreeBrowser(String url) {
            runOnUiThread(() -> loadUrl(url));
            return true;
        }

        @JavascriptInterface
        public String extractWebElements() {
            return AdFreeAiBrowserActivity.this.extractWebElements();
        }

        @JavascriptInterface
        public String clickWebId(int id) {
            return AdFreeAiBrowserActivity.this.clickWebId(id);
        }

        @JavascriptInterface
        public String typeWebId(int id, String text) {
            return AdFreeAiBrowserActivity.this.typeWebId(id, text);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
