package com.swiss9.fourkeeper;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.FileProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import androidx.webkit.ScriptHandler;
import androidx.webkit.ServiceWorkerClientCompat;
import androidx.webkit.ServiceWorkerControllerCompat;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLException;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.dnsoverhttps.DnsOverHttps;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@CapacitorPlugin(name = "EmbeddedWebView")
public class EmbeddedWebViewPlugin extends Plugin {

    private static final String TAG = "4Keeper";
    private static final String PREFS_NAME = "4keeper_webview";
    private static final String APP_DATA_PREFS = "4keeper_appdata";
    private static final String DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";
    /* Per-process secret for the page bridge. Only scripts this plugin injects
     * know it, so a page's own JavaScript cannot drive downloads or playback
     * through FourKeeperHost. */
    private final String secretToken = UUID.randomUUID().toString();

    private static final String TAP_STYLE_JS =
        "(function(){try{document.documentElement.style.touchAction='manipulation';}catch(e){}})();";

    /* Tells the WebView the page owns its palette, so no user-agent darkening
     * repaints a light site. Skipped when Web dark mode is on. */
    private static final String LIGHT_COLOR_SCHEME_JS =
        "(function(){try{var d=document;if(d.querySelector('meta[name=\"color-scheme\"]'))return;"
            + "var m=d.createElement('meta');m.name='color-scheme';m.content='only light';"
            + "(d.head||d.documentElement).appendChild(m);}catch(e){}})();";

    /* Hides ad containers that survive network blocking (in-page slots, GPT
     * wrappers, sponsored boxes, ad pop-ups). Every selector wins with three
     * !important properties. The selectors stay narrow on purpose: bare
     * substrings like "ad", "banner", "overlay" and "popup" also match
     * legitimate iframes, hero banners and site modals, so they are gone.
     * "ad-" only counts as a class/id PREFIX, because "read-more" and
     * "upload-area" contain it too. */
    private static final String AD_HIDE_CSS_JS =
        "(function(){try{"
            + "if(document.getElementById('4k-adhide'))return;"
            + "var css='[id^=\"ad-\"],[id*=\" ad-\"],[class^=\"ad-\"],[class*=\" ad-\"],"
            + "[id*=\"ad-banner\"],[class*=\"ad-banner\"],"
            + "[class*=\"ad-overlay\"],[id*=\"ad-popup\"],[class*=\"sponsored-overlay\"],"
            + "[class*=\"sponsor\"],.adsbox,.ad-slot,.adsbygoogle,"
            + "iframe[src*=\"/ads/\"],iframe[src*=\"/ad/\"],iframe[src*=\"doubleclick\"],"
            + "iframe[src*=\"googleads\"],iframe[src*=\"banners\"],iframe[src*=\"adserver\"]"
            + "{display:none!important;visibility:hidden!important;opacity:0!important;"
            + "height:0!important;min-height:0!important;margin:0!important;"
            + "padding:0!important;border:0!important;overflow:hidden!important;}';"
            + "var s=document.createElement('style');s.id='4k-adhide';s.textContent=css;"
            + "(document.head||document.documentElement).appendChild(s);"
            + "}catch(e){}})();";

    /* A service worker can answer an ad request straight out of the Cache API,
     * which never reaches any interceptor. Wiping the origin's caches sends the
     * next request to the network, where AdBlock sees it; the ad then cannot be
     * re-cached, because it comes back as a 403. */
    private static final String SW_CACHE_CLEAR_JS =
        "(function(){try{if(!window.caches)return;"
            + "caches.keys().then(function(keys){keys.forEach(function(name){"
            + "caches.delete(name);});});}catch(e){}})();";

    /* Anti-fingerprinting. Runs before page scripts when document-start
     * injection is available, so the getters are in place for the first read.
     * Every override is guarded, so re-injection on later navigations is
     * harmless. */
    private static final String FINGERPRINT_JS =
        "(function(){try{"
            + "if(window.__4kPrivacy)return;window.__4kPrivacy=1;"
            + "var define=function(obj,key,value){try{"
            + "Object.defineProperty(obj,key,{get:function(){return value;},configurable:true});"
            + "}catch(e){}};"
            + "var n=window.navigator;"
            + "if(n){"
            + "define(n,'hardwareConcurrency',2);"
            + "define(n,'deviceMemory',2);"
            + "define(n,'platform','Win32');"
            + "}"
            + "var proto=window.HTMLCanvasElement&&HTMLCanvasElement.prototype;"
            + "if(proto&&!proto.__4kNoise){"
            + "var raw=proto.toDataURL;"
            + "proto.toDataURL=function(){"
            + "var args=arguments;"
            + "try{"
            + "var ctx=this.getContext&&this.getContext('2d');"
            + "if(!ctx||!this.width||!this.height)return raw.apply(this,args);"
            + "var w=Math.min(this.width,32),h=Math.min(this.height,32);"
            + "var img=ctx.getImageData(0,0,w,h);"
            + "var backup=new Uint8ClampedArray(img.data);"
            + "for(var i=0;i<img.data.length;i+=4){"
            + "img.data[i]=(img.data[i]+(Math.random()*4|0))&255;"
            + "img.data[i+1]=(img.data[i+1]+(Math.random()*4|0))&255;"
            + "img.data[i+2]=(img.data[i+2]+(Math.random()*4|0))&255;}"
            + "ctx.putImageData(img,0,0);"
            + "try{return raw.apply(this,args);}"
            + "finally{try{var restore=ctx.createImageData(w,h);"
            + "restore.data.set(backup);ctx.putImageData(restore,0,0);}catch(e){}}"
            + "}catch(e){return raw.apply(this,args);}"
            + "};"
            + "proto.__4kNoise=1;}"
            + "if(proto&&!proto.__4kImageNoise){"
            + "var rawImage=proto.getImageData;"
            + "proto.getImageData=function(){"
            + "var img=rawImage.apply(this,arguments);"
            + "try{for(var i=0;i<img.data.length;i+=97){"
            + "img.data[i]=(img.data[i]+(Math.random()*3|0))&255;}}catch(e){}"
            + "return img;};"
            + "proto.__4kImageNoise=1;}"
            + "var spoofGpu=function(gl){if(!gl||gl.__4kGpu)return;"
            + "var raw=gl.getParameter;"
            + "gl.getParameter=function(p){"
            + "try{if(p===37445)return 'Intel Inc.';"
            + "if(p===37446)return 'Intel(R) UHD Graphics 620';}catch(e){}"
            + "return raw.apply(this,arguments);};"
            + "gl.__4kGpu=1;};"
            + "spoofGpu(window.WebGLRenderingContext&&WebGLRenderingContext.prototype);"
            + "spoofGpu(window.WebGL2RenderingContext&&WebGL2RenderingContext.prototype);"
            + "}catch(e){}})();";

    private static final String MEDIA_SCAN_JS =
        "(function(){var out=[];var seen={};"
            + "function kind(u){if(!u)return '';if(/\\.m3u8?(\\?|#|$)/i.test(u))return 'hls';"
            + "if(/\\.mpd(\\?|#|$)/i.test(u))return 'dash';"
            + "if(/\\.(mp4|webm|m4v|mkv|mov)(\\?|#|$)/i.test(u))return 'video';"
            + "if(/\\.(mp3|m4a|aac|ogg)(\\?|#|$)/i.test(u))return 'audio';return '';}"
            + "function add(u,k){if(!u)return;try{u=new URL(u,location.href).href}catch(e){return}"
            + "if(!/^https?:/i.test(u))return;if(seen[u])return;seen[u]=1;out.push({url:u,kind:k});}"
            + "var n=document.querySelectorAll('video,audio,source');"
            + "for(var i=0;i<n.length;i++){var el=n[i];var s=el.currentSrc||el.src||el.getAttribute('src');"
            + "var k=kind(s||'');if(k)add(s,k);"
            + "var c=el.querySelectorAll?el.querySelectorAll('source'):[];"
            + "for(var j=0;j<c.length;j++){var cs=c[j].src||c[j].getAttribute('src');var ck=kind(cs||'');if(ck)add(cs,ck);}}"
            + "var a=document.querySelectorAll('a[href]');"
            + "for(var l=0;l<a.length&&out.length<8;l++){var h=a[l].href;var hk=kind(h||'');if(hk)add(h,hk);}"
            + "return out.slice(0,8);})()";

    /* Quetta-style media sniffer: the UI lives in assets/4k-sniffer.js so the
     * shadow-DOM markup stays readable, and the token is only substituted at
     * injection time, so the page never holds it as a string it can read. */
    private String snifferScript = null;

    private String snifferJs() {
        if (snifferScript == null) snifferScript = assetScript("4k-sniffer.js");
        return snifferScript.replace("__4K_TOKEN__", secretToken);
    }

    private String assetScript(String name) {
        try (InputStream in = getContext().getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        } catch (Exception error) {
            return "";
        }
    }

    /* A blocked ad frame leaves its full-screen wrapper behind; this one
     * removes it and unlocks the scroll the site froze with it. Read once, so
     * every page load costs a string copy rather than an asset read. */
    private String overlayScript = null;

    private String overlayJs() {
        if (overlayScript == null) overlayScript = assetScript("4k-overlay.js");
        return overlayScript;
    }

    private static final String[] TRACKER_HOSTS = new String[] {
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "google-analytics.com",
        "googletagmanager.com",
        "googletagservices.com",
        "adservice.google.com",
        "amazon-adsystem.com",
        "facebook.net",
        "connect.facebook.net",
        "scorecardresearch.com",
        "quantserve.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "adsrvr.org",
        "adnxs.com",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "hotjar.com",
        "mixpanel.com",
        "segment.io",
        "segment.com",
        "branch.io",
        "appsflyer.com",
        "adjust.com",
        "amplitude.com",
        "fullstory.com",
        "heapanalytics.com",
        "bugsnag.com",
        "newrelic.com",
        "nr-data.net",
        "clarity.ms",
        "yandex.ru/metrika",
        "mc.yandex.ru",
        "statcounter.com",
        "matomo.cloud",
        "plausible.io",
        "umami.is",
        "bat.bing.com",
        "snap.licdn.com",
        "px.ads.linkedin.com",
        "analytics.tiktok.com",
        "ads-twitter.com",
        "static.ads-twitter.com",
        "analytics.google.com"
    };

    /* URL-shape rules for ads that live on a first-party domain. They are
     * compiled into ONE pattern, so a request costs a single matcher pass
     * instead of a loop over dozens of regexes. Everything here runs on the
     * WebView's IO thread (never the UI thread) and touches no disk and no
     * SharedPreferences, so a page with hundreds of sub-resources cannot stall
     * the interface. */
    private static final String[] AD_URL_RULES = new String[] {
        "[/.@-]ads?[/._-]",
        "[/._-]ads?\\d*\\.(js|json|xml|html?|php|gif|png|jpe?g|css)",
        "^https?://[^/]*ads?\\.",
        "/adserver",
        "/adservice",
        "/advert",
        "/adframe",
        "/adsense",
        "/adslot",
        "/adunit",
        "/pagead/",
        "/popunder",
        "/pop-up",
        "/interstitial",
        "/banners?/",
        "[/._-]banners?([/._-]|$)",
        "/sponsors?/",
        "/sponsored/",
        "/prebid",
        "/bidder",
        "/vast",
        "/vpaid",
        "/vmap",
        "preroll",
        "midroll",
        "postroll",
        "[?&]ssai",
        "/companion",
        "/tracking/(pixel|collect|beacon|impression)",
        "/pixel\\.gif",
        "/beacon\\.gif",
        "/analytics\\.(js|json)",
        "doubleclick\\.net",
        "googlesyndication",
        "googleadservices",
        "google-analytics",
        "googletagmanager",
        "amazon-adsystem",
        "/gampad/",
        "/gpt/",
        "[/.]gpt\\.js",
        "facebook\\.com/tr",
        "/tr\\?ev="
    };

    private static final Pattern AD_URL_PATTERN = Pattern.compile(
        joinAlternation(AD_URL_RULES),
        Pattern.CASE_INSENSITIVE
    );

    private static String joinAlternation(String[] rules) {
        StringBuilder builder = new StringBuilder();
        for (String rule : rules) {
            if (builder.length() > 0) builder.append('|');
            builder.append("(?:").append(rule).append(')');
        }
        return builder.toString();
    }

    /* Extensions that should be downloaded instead of rendered by the page. */
    private static final String[] DOWNLOAD_EXTENSIONS = new String[] {
        "apk", "zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2", "iso",
        "exe", "msi", "dmg", "deb", "rpm", "torrent", "pdf", "epub", "mobi",
        "mp3", "m4a", "flac", "wav", "ogg", "opus",
        "mp4", "m4v", "mkv", "avi", "mov", "wmv", "flv", "webm", "ts",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods"
    };

    /* Long-press bridge for the custom in-app context menu. The script is
     * idempotent, only ever reports the tapped link/image to the native side,
     * and never touches the page itself: the menu is Capacitor UI, so no Android
     * system menu can leak through. */
    private static final String CONTEXT_MENU_JS =
        "(function(){try{"
            + "if(window.__fourKeeperContextMenu)return;window.__fourKeeperContextMenu=1;"
            + "document.addEventListener('contextmenu',function(e){"
            + "var node=e.target,img=null,vid=null,link=null;"
            + "while(node&&node!==document.body){"
            + "if(!img&&node.tagName==='IMG')img=node;"
            + "if(!vid&&node.tagName==='VIDEO')vid=node;"
            + "if(!link&&node.tagName==='A'&&node.href)link=node;"
            + "node=node.parentElement;}"
            + "if(!link&&!img&&!vid)return;"
            + "e.preventDefault();"
            + "var image=img?(img.currentSrc||img.src||''):'';"
            + "var video=vid?(vid.currentSrc||vid.src||''):'';"
            + "var text=((link&&link.textContent)||(img&&img.alt)||'').replace(/\\s+/g,' ').trim().slice(0,160);"
            + "try{window.FourKeeperHost.showContextMenu((link&&link.href)||'',image,video,text,"
            + "Math.round(e.clientX||0),Math.round(e.clientY||0));}catch(err){}"
            + "},true);"
            + "}catch(e){}})();";

    private static class Tab {
        final int id;
        final WebView view;
        String url = "";
        String title = "";
        ScriptHandler privacyHandler;
        /* Main-frame URLs in navigation order. WebView drops its own entry when
         * an error page replaces a failed load, so Back needs this stack to
         * still reach the last page that actually rendered. */
        final ArrayList<String> history = new ArrayList<>();
        boolean errorPage = false;
        /* A restored session tab: its URL is known, but nothing is fetched
         * until the user opens it, so a cold start is not eight page loads. */
        String pendingUrl;

        Tab(int id, WebView view) {
            this.id = id;
            this.view = view;
        }
    }

    /* Swipe down at the top of a page to reload it, the way a downloader-first
     * browser is expected to behave. The listener only observes touches and
     * always lets the WebView handle them, so normal scrolling is untouched. */
    private class PullToRefreshListener implements View.OnTouchListener {
        private static final int THRESHOLD_DP = 72;

        private final WebView view;
        private float startX = 0f;
        private float startY = 0f;
        private float pullDistance = 0f;
        private boolean tracking = false;
        private boolean armed = false;

        PullToRefreshListener(WebView view) {
            this.view = view;
        }

        @Override
        public boolean onTouch(View target, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = event.getX();
                    startY = event.getY();
                    pullDistance = 0f;
                    tracking = event.getPointerCount() == 1;
                    armed = tracking && !view.canScrollVertically(-1) && view.getScrollY() <= 0;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (!tracking || !armed) return false;
                    if (event.getPointerCount() > 1) {
                        reset();
                        return false;
                    }
                    float dy = event.getY() - startY;
                    float dx = Math.abs(event.getX() - startX);
                    if (dy <= 0 || dx > dy * 1.5f) {
                        pullDistance = 0f;
                        return false;
                    }
                    pullDistance = Math.max(pullDistance, dy);
                    return false;
                case MotionEvent.ACTION_UP:
                    boolean reload = tracking && armed
                        && pullDistance > dp(THRESHOLD_DP)
                        && !view.canScrollVertically(-1);
                    reset();
                    if (reload) {
                        String url = view.getUrl();
                        if (url != null && !url.isEmpty() && !url.startsWith("about:")) {
                            view.reload();
                        }
                    }
                    return false;
                case MotionEvent.ACTION_CANCEL:
                    reset();
                    return false;
                default:
                    return false;
            }
        }

        private void reset() {
            tracking = false;
            armed = false;
            pullDistance = 0f;
        }
    }

    private final Map<Integer, Tab> tabs = new LinkedHashMap<>();
    private int activeTabId = -1;

    /* The playback service drives the page's own player through the one bridge
     * instance; the active tab owns whatever is making the sound. */
    private static volatile EmbeddedWebViewPlugin instance;

    static void webMediaCommand(String command) {
        EmbeddedWebViewPlugin plugin = instance;
        if (plugin == null) return;
        Activity activity = plugin.getActivity();
        Tab tab = plugin.tabs.get(plugin.activeTabId);
        if (activity == null || tab == null) return;
        String js = "toggle".equals(command)
            ? "(function(){var v=document.querySelector('video');if(!v)return;"
                + "if(v.paused){v.play();}else{v.pause();}})()"
            : "play".equals(command)
                ? "(function(){var v=document.querySelector('video');if(v)v.play();})()"
                : "(function(){var v=document.querySelector('video');if(v)v.pause();})()";
        activity.runOnUiThread(() -> tab.view.evaluateJavascript(js, null));
    }

    /** PiP shows the page, never the dashboard: the tab WebView is all the small
     * window can usefully hold, and the shell is restored on the way out. */
    static void setPipMode(boolean inPip) {
        EmbeddedWebViewPlugin plugin = instance;
        Activity activity = plugin == null ? null : plugin.getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            if (inPip) plugin.bringPageToFront();
            else if (plugin.uiOverlayActive) plugin.bringOverlayToFront();
        });
    }

    private int nextTabId = 1;

    private int boundsX = 0;
    private int boundsY = 0;
    private int boundsWidth = 0;
    private int boundsHeight = 0;
    private int boundsReserveBottom = 0;
    private boolean boundsApplied = false;
    private boolean browserVisible = true;

    private boolean webDarkMode = false;
    private boolean javaScriptEnabled = true;
    private boolean popupsEnabled = true;
    private boolean safeBrowsingEnabled = true;
    /* Read from the WebView's IO thread inside shouldInterceptRequest, so the
     * flags must be volatile or a settings change could stay invisible there. */
    private volatile boolean trackingProtectionEnabled = true;
    private volatile boolean adBlockEnabled = true;
    private AdBlockManager adBlockManager;
    /* EasyList/EasyPrivacy rules and cosmetics; parsed once in load(). */
    private volatile FilterEngine filterEngine;
    /* Diagnostics only: counters live on the WebView IO thread and are read by
     * adBlockStatus, so they prove whether requests reach interception at all. */
    private volatile long interceptCalls;
    private volatile long engineBlockCalls;
    private volatile String lastBlockedUrl = "";
    private volatile boolean doNotTrack = true;
    /* DoH only covers the requests OkHttp proxies; whatever stays native keeps
     * the WebView's own system resolver. */
    private volatile boolean dohEnabled = false;
    /** Which DoH endpoint {@link #getDohClient()} asks; see {@link #dohUrl}. */
    private volatile String dohProvider = "adguard";
    /** Used when the provider is "custom"; anything but https:// is ignored. */
    private volatile String dohCustomUrl = "";
    private final OkHttpClient proxyClient = new OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build();
    private volatile OkHttpClient dohClient;
    private boolean fingerprintBlockEnabled = true;
    private boolean desktopMode = false;
    private boolean pinchZoomEnabled = true;
    private boolean zoomControlsVisible = false;
    private boolean downloadNotifications = true;
    private boolean autoOpenPdf = false;
    private boolean autoOpenDownload = false;
    private boolean parallelDownloads = true;
    private int connectionsPerFile = 4;
    /** Download bandwidth cap in KB/s; 0 means unlimited. */
    private volatile int speedLimitKb = 0;
    private boolean askDownloadLocation = false;
    private String downloadLocation = "";
    private int textZoom = 100;
    private String cookiesMode = "all";

    private boolean uiOverlayActive = false;
    private boolean snifferEnabled = true;
    private String readingHelperScript = null;

    private SharedPreferences prefs;
    private ExecutorService downloadExecutor;
    /* yt-dlp jobs run one at a time: the finished file is identified by its
     * timestamp in the shared download folder. */
    private ExecutorService ytdlpExecutor;
    /* Formats of the last in-page probe, as JSON; "" while a probe runs. The
     * injected script cannot receive listener events, so it polls this. */
    private volatile String ytdlpFormatsJson = "";
    private boolean ytdlpReady;
    /* A stale extractor is what turns YouTube into "Sign in to confirm you're not
     * a bot", so launch refreshes yt-dlp unless Downloader settings opt out. */
    private boolean autoUpdateYtdlp = true;
    /* Size probes for the download prompt: a slow server must never delay a
     * page or hold one of the download workers, so they get their own thread. */
    private ExecutorService probeExecutor;
    private final Object serialDownloadLock = new Object();
    private final Object downloadRecordLock = new Object();
    /* Downloads currently served by the multi-threaded engine, so a cancel
     * from the downloads list can stop the worker threads. */
    private final Map<Long, MultiThreadDownloader> activeDownloaders = new ConcurrentHashMap<>();
    /* Downloads the user paused: their workers are stopped but the record and
     * the partial file stay, so the list can offer Resume. */
    private final Set<Long> pausedDownloads = ConcurrentHashMap.newKeySet();
    /* Paused progress survives the process: the engine rewrites this file on
     * every pause and chunk completion, and load() turns it back into rows. */
    private File downloadStateFile;
    private ActivityResultLauncher<String> createDocumentLauncher;
    private PendingDownload pendingDownload;
    private BroadcastReceiver downloadReceiver;
    private static final int MAX_MEDIA_ITEMS = 8;
    private static final int MAX_REPORTED_MEDIA = 64;
    private final Map<Integer, LinkedHashMap<String, String>> tabMedia = new HashMap<>();
    /* URLs already reported for a tab. The media map is capped, so without this
     * an evicted URL would be reported again the next time the page requested
     * it; on a media-heavy page that cycled detections and JS repaints forever. */
    private final Map<Integer, LinkedHashSet<String>> reportedMedia = new HashMap<>();

    /* Origins whose Cache API was wiped this run; see clearServiceWorkerCache. */
    private final Set<String> clearedCacheOrigins = new LinkedHashSet<>();

    private static class PendingDownload {
        final String url;
        final String userAgent;
        final String filename;
        final String mime;
        final int tabId;

        PendingDownload(String url, String userAgent, String filename, String mime, int tabId) {
            this.url = url;
            this.userAgent = userAgent;
            this.filename = filename;
            this.mime = mime;
            this.tabId = tabId;
        }
    }

    @Override
    public void load() {
        instance = this;
        prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        webDarkMode = prefs.getBoolean("webDarkMode", false);
        javaScriptEnabled = prefs.getBoolean("javaScriptEnabled", true);
        popupsEnabled = prefs.getBoolean("popupsEnabled", true);
        safeBrowsingEnabled = prefs.getBoolean("safeBrowsingEnabled", true);
        trackingProtectionEnabled = prefs.getBoolean("trackingProtectionEnabled", true);
        adBlockEnabled = prefs.getBoolean("adBlockEnabled", true);
        doNotTrack = prefs.getBoolean("doNotTrack", true);
        dohEnabled = prefs.getBoolean("dohEnabled", false);
        dohProvider = prefs.getString("dohProvider", "adguard");
        dohCustomUrl = prefs.getString("dohCustomUrl", "");
        fingerprintBlockEnabled = prefs.getBoolean("fingerprintBlockEnabled", true);
        desktopMode = prefs.getBoolean("desktopMode", false);
        pinchZoomEnabled = prefs.getBoolean("pinchZoomEnabled", true);
        zoomControlsVisible = prefs.getBoolean("zoomControlsVisible", false);
        downloadNotifications = prefs.getBoolean("downloadNotifications", true);
        autoOpenPdf = prefs.getBoolean("autoOpenPdf", false);
        autoOpenDownload = prefs.getBoolean("autoOpenDownload", false);
        parallelDownloads = prefs.getBoolean("parallelDownloads", true);
        connectionsPerFile = MultiThreadDownloader.normalizeConnections(prefs.getInt("connectionsPerFile", 4));
        askDownloadLocation = prefs.getBoolean("askDownloadLocation", false);
        downloadLocation = prefs.getString("downloadLocation", "");
        autoUpdateYtdlp = prefs.getBoolean("autoUpdateYtdlp", true);
        textZoom = prefs.getInt("textZoom", 100);
        cookiesMode = prefs.getString("cookiesMode", "all");

        adBlockManager = new AdBlockManager(getContext(), getContext().getFilesDir());
        /* A resource served from the WebView cache never reaches the request
         * interceptor, so a cached ad replays even with the lists loaded. */
        if (adBlockEnabled) {
            try {
                WebView probe = new WebView(getContext());
                probe.clearCache(true);
                probe.destroy();
            } catch (Exception error) {
                Log.w(TAG, "Could not clear the WebView cache", error);
            }
        }
        installServiceWorkerAdBlock();
        /* Built before any tab exists: an unusable endpoint must be known and
         * fallen back from at startup, not in the middle of a navigation. */
        if (dohEnabled) getDohClient();
        downloadExecutor = Executors.newFixedThreadPool(4);
        probeExecutor = Executors.newSingleThreadExecutor();
        ytdlpExecutor = Executors.newSingleThreadExecutor();
        /* Reading the bundled ~81k hosts on the UI thread delayed the bridge, and
         * with it the first frame. It now runs next to the download bookkeeping
         * and is in place long before the first page asks for a sub-resource. */
        AdBlockManager manager = adBlockManager;
        downloadExecutor.execute(manager::loadListsFromDisk);
        /* The filter lists are ~110k rules: they load next to the hosts file so
         * the first page's sub-resources already see a compiled engine. */
        filterEngine = FilterEngine.get(getContext());
        /* Pages opened while the ~110k rules are still parsing have their ad
         * requests answered and disk-cached by the WebView; cached responses
         * never reach shouldInterceptRequest, so the ads would replay with
         * blocking bypassed until the cache evicted them. Drop every tab's
         * cache the moment the engine becomes usable. */
        filterEngine.load(downloadExecutor, this::clearAllTabCaches);
        /* Unpacking python and ffmpeg is seconds of disk work and the update
         * check is network: doing both while the first page loads is what made
         * a fresh install stutter. They run after the first frames instead; a
         * yt-dlp action before that still owns the thread and does its own
         * init, so nothing is lost. */
        new Handler(Looper.getMainLooper()).postDelayed(() -> ytdlpExecutor.execute(() -> {
            try {
                ensureYtdlp();
                /* Silent: no toast, no PluginCall, nothing on the UI thread. */
                if (autoUpdateYtdlp) updateYtdlpCore();
            } catch (Exception error) {
                /* Never ignored: an unpack failure here disables every yt-dlp
                 * feature until the next launch, and logcat is the only trace. */
                Log.e(TAG, "yt-dlp init failed", error);
            }
        }), 8000);
        downloadStateFile = new File(getContext().getFilesDir(), "paused_downloads.json");
        registerDownloadWatcher();
        registerCreateDocumentLauncher();
        makeBridgeTransparent();
        /* Record repair and paused-state restore read two JSON files plus every
         * partial file; doing it inline delayed plugin load, and with it the
         * dashboard. The shell fills in after "downloadsRestored". */
        downloadExecutor.execute(() -> {
            markStaleDownloads();
            restorePausedDownloads();
            notifyListeners("downloadsRestored", new JSObject());
        });
    }

    /** Replaces the cached hosts with the union of the enabled filter lists. */
    @PluginMethod
    public void updateAdBlockLists(PluginCall call) {
        JSONArray raw = call.getData().optJSONArray("urls");
        List<String> urls = new ArrayList<>();
        if (raw != null) {
            for (int i = 0; i < raw.length(); i++) {
                String url = raw.optString(i, "").trim();
                if (!url.isEmpty()) urls.add(url);
            }
        }
        AdBlockManager manager = adBlockManager;
        if (manager == null) {
            call.reject("Ad blocking is not ready yet.");
            return;
        }
        getBridge().execute(() -> {
            int hosts = manager.updateLists(urls);
            JSArray failed = new JSArray();
            for (String url : manager.getFailedListUrls()) failed.put(url);
            JSObject data = new JSObject();
            data.put("hosts", hosts);
            data.put("failed", failed);
            notifyListeners("adblockUpdated", data);
            call.resolve(data);
        });
    }

    /**
     * Read-only report for the in-app diagnostics: current counters plus three
     * fixed decisions. Nothing here rebuilds the engine or blocks a request.
     */
    @PluginMethod
    public void adBlockStatus(PluginCall call) {
        getBridge().execute(() -> {
            FilterEngine engine = filterEngine;
            AdBlockManager manager = adBlockManager;
            JSObject data = new JSObject();
            data.put("adBlockEnabled", adBlockEnabled);
            data.put("trackingProtection", trackingProtectionEnabled);
            data.put("hostsBlocked", manager == null ? -1 : manager.size());
            data.put("engineReady", engine != null && engine.isReady());
            data.put("networkRules", engine == null ? 0 : engine.networkRuleCount());
            data.put("cosmeticRules", engine == null ? 0 : engine.cosmeticRuleCount());
            data.put("exceptionRules", engine == null ? 0 : engine.exceptionRuleCount());
            data.put("genericRules", engine == null ? 0 : engine.genericRuleCount());
            data.put("interceptCalls", interceptCalls);
            data.put("engineBlockCalls", engineBlockCalls);
            data.put("lastBlockedUrl", lastBlockedUrl);
            String loadError = engine == null ? "engine not constructed" : engine.lastLoadError();
            data.put("loadError", loadError == null ? JSONObject.NULL : loadError);
            if (engine != null && engine.isReady()) {
                JSObject probe = new JSObject();
                probe.put("googlesyndication", engine.networkDecision(
                    "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
                    "pagead2.googlesyndication.com", "example.com", false));
                probe.put("googleAnalytics", engine.networkDecision(
                    "https://ssl.google-analytics.com/ga.js",
                    "ssl.google-analytics.com", "example.com", false));
                probe.put("pixelFacebook", engine.networkDecision(
                    "https://pixel.facebook.com/pixel",
                    "pixel.facebook.com", "example.com", false));
                data.put("probe", probe);
            }
            call.resolve(data);
        });
    }

    private void makeBridgeTransparent() {
        try {
            WebView bridgeView = getBridge().getWebView();
            if (bridgeView != null) {
                bridgeView.setBackgroundColor(Color.TRANSPARENT);
            }
        } catch (Exception ignored) {
        }
    }

    private SharedPreferences appData() {
        return getContext().getSharedPreferences(APP_DATA_PREFS, Context.MODE_PRIVATE);
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            getContext().getResources().getDisplayMetrics()
        );
    }

    private FrameLayout rootView() {
        Activity activity = getActivity();
        return activity == null ? null : activity.findViewById(android.R.id.content);
    }

    private void persistSettings() {
        if (prefs == null) return;
        prefs.edit()
            .putBoolean("webDarkMode", webDarkMode)
            .putBoolean("javaScriptEnabled", javaScriptEnabled)
            .putBoolean("popupsEnabled", popupsEnabled)
            .putBoolean("safeBrowsingEnabled", safeBrowsingEnabled)
            .putBoolean("trackingProtectionEnabled", trackingProtectionEnabled)
            .putBoolean("adBlockEnabled", adBlockEnabled)
            .putBoolean("doNotTrack", doNotTrack)
            .putBoolean("dohEnabled", dohEnabled)
            .putString("dohProvider", dohProvider)
            .putString("dohCustomUrl", dohCustomUrl)
            .putInt("speedLimit", speedLimitKb)
            .putBoolean("fingerprintBlockEnabled", fingerprintBlockEnabled)
            .putBoolean("desktopMode", desktopMode)
            .putBoolean("pinchZoomEnabled", pinchZoomEnabled)
            .putBoolean("zoomControlsVisible", zoomControlsVisible)
            .putBoolean("downloadNotifications", downloadNotifications)
            .putBoolean("autoOpenPdf", autoOpenPdf)
            .putBoolean("autoOpenDownload", autoOpenDownload)
            .putBoolean("parallelDownloads", parallelDownloads)
            .putInt("connectionsPerFile", connectionsPerFile)
            .putBoolean("askDownloadLocation", askDownloadLocation)
            .putString("downloadLocation", downloadLocation)
            .putBoolean("autoUpdateYtdlp", autoUpdateYtdlp)
            .putInt("textZoom", textZoom)
            .putString("cookiesMode", cookiesMode)
            .apply();
    }

    private Tab getActiveTab() {
        return tabs.get(activeTabId);
    }

    private FrameLayout.LayoutParams boundsParams() {
        int width = Math.max(0, dp(boundsWidth));
        int height = Math.max(0, dp(boundsHeight));
        int left = Math.max(0, dp(boundsX));
        int top = Math.max(0, dp(boundsY));
        /* The page WebView must never reach into the strip reserved for the
         * Capacitor shell's bottom navigation. The shell already measures its
         * container above the nav; this clamp stops a stale measurement (for
         * example one taken while the toolbar was hidden) from covering the nav
         * and swallowing Home taps. */
        FrameLayout root = rootView();
        if (root != null) {
            int rootHeight = root.getHeight();
            int rootWidth = root.getWidth();
            int reserved = Math.max(0, dp(boundsReserveBottom));
            if (rootHeight > 0) {
                int available = rootHeight - top - reserved;
                if (available >= 0 && height > available) {
                    height = available;
                }
            }
            if (rootWidth > 0 && left + width > rootWidth) {
                width = Math.max(0, rootWidth - left);
            }
        }
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, height);
        params.leftMargin = left;
        params.topMargin = top;
        return params;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void applySettingsTo(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(javaScriptEnabled);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        /* Desktop mode must not squeeze the whole page into the viewport:
         * overview mode is what shrinks a wide desktop layout to a tiny,
         * unreadable scale. Keep the wide viewport but let the page render at
         * its natural width and scroll instead. */
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(!desktopMode);
        settings.setBuiltInZoomControls(pinchZoomEnabled);
        settings.setSupportZoom(pinchZoomEnabled);
        settings.setDisplayZoomControls(zoomControlsVisible);
        settings.setTextZoom(textZoom);
        settings.setMediaPlaybackRequiresUserGesture(false);
        /* Leaving this off makes WebView drop window.open() before it ever
         * reaches onCreateWindow, which crashes pages that use the handle. The
         * window itself is never shown: onCreateWindow intercepts it. */
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        if (desktopMode) {
            settings.setUserAgentString(DESKTOP_USER_AGENT);
        } else {
            settings.setUserAgentString(null);
        }
        view.setInitialScale(0);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                settings.setSafeBrowsingEnabled(safeBrowsingEnabled);
            } catch (Exception ignored) {
            }
        }

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(!"none".equals(cookiesMode));
        cookies.setAcceptThirdPartyCookies(view, "all".equals(cookiesMode));

        applyDarkMode(view);
    }

    private void applyDarkMode(WebView view) {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.getSettings(), webDarkMode);
            }
        } catch (Exception ignored) {
        }
        /* Older WebViews, and any view whose feature check failed, honour the
         * legacy flag instead. Without it the app's own dark theme can darken
         * pages the user never asked to darken. */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                view.getSettings().setForceDark(
                    webDarkMode ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF
                );
                /* A page that ships its own dark theme keeps it; the user-agent
                 * only darkens what has no theme at all. */
                if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                    WebSettingsCompat.setForceDarkStrategy(
                        view.getSettings(),
                        WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
                    );
                }
            } catch (Exception ignored) {
            }
        }
    }

    /* Loads a page with the privacy headers the user enabled. Link taps are
     * covered by proxiedResponse(); this keeps the first request of a load on
     * the WebView's own stack. */
    private void loadPage(WebView view, String url) {
        if (view == null || url == null || url.isEmpty()) return;
        if (doNotTrack) {
            Map<String, String> headers = new HashMap<>();
            headers.put("DNT", "1");
            headers.put("Sec-GPC", "1");
            view.loadUrl(url, headers);
            return;
        }
        view.loadUrl(url);
    }

    /* One entry per rendered page. Going back through the WebView lands on the
     * previous entry again, so that repeat is folded instead of appended. */
    private static void recordHistory(Tab tab, String url) {
        if (tab == null || url == null || url.isEmpty()) return;
        int last = tab.history.size() - 1;
        if (last >= 0 && url.equals(tab.history.get(last))) return;
        if (last >= 1 && url.equals(tab.history.get(last - 1))) {
            tab.history.remove(last);
            return;
        }
        tab.history.add(url);
        if (tab.history.size() > 50) tab.history.remove(0);
    }

    /** Back is possible through the WebView or through our own stack. */
    private static boolean canGoBack(Tab tab) {
        if (tab == null) return false;
        return tab.view.canGoBack() || tab.errorPage || tab.history.size() >= 2;
    }

    private void applyActiveVisibility() {
        for (Tab tab : tabs.values()) {
            int desired = (tab.id == activeTabId && browserVisible) ? View.VISIBLE : View.INVISIBLE;
            if (tab.view.getVisibility() != desired) {
                tab.view.setVisibility(desired);
            }
        }
    }

    private View capacitorContainer() {
        View root = rootView();
        View current = null;
        try {
            current = getBridge().getWebView();
        } catch (Exception ignored) {
        }
        if (root == null || current == null) return null;
        while (current.getParent() instanceof View) {
            View parent = (View) current.getParent();
            if (parent == root) return current;
            current = parent;
        }
        return current;
    }

    private void bringOverlayToFront() {
        View container = capacitorContainer();
        if (container != null) container.bringToFront();
    }

    private void bringPageToFront() {
        Tab tab = getActiveTab();
        if (tab != null) {
            tab.view.bringToFront();
        } else {
            bringOverlayToFront();
        }
    }

    private void activateTab(Tab tab) {
        if (tab == null) return;
        activeTabId = tab.id;
        applyActiveVisibility();
        if (!uiOverlayActive) {
            tab.view.bringToFront();
        } else {
            bringOverlayToFront();
        }
        /* A restored tab only reaches the network when it is opened. */
        if (tab.pendingUrl != null) {
            String pending = tab.pendingUrl;
            tab.pendingUrl = null;
            loadPage(tab.view, pending);
        }
        /* The button is drawn per page, so a tab that was in the background
         * still has its own (empty or filled) sniffer state. */
        pushSniffer(tab.id);
    }

    /**
     * Page-side bridge for the context menu. Only annotated methods are exposed
     * to page JavaScript and each one just forwards tap metadata to the app UI;
     * nothing here reads files, settings or download records.
     */
    private class PageBridge {
        private final int tabId;

        PageBridge(int tabId) {
            this.tabId = tabId;
        }

        @JavascriptInterface
        public void showContextMenu(String link, String image, String video, String text, int x, int y) {
            final String linkUrl = link == null ? "" : link;
            final String imageUrl = image == null ? "" : image;
            final String videoUrl = video == null ? "" : video;
            final String label = text == null ? "" : text;
            final int tapX = x;
            final int tapY = y;
            Activity activity = getActivity();
            if (activity == null) return;
            activity.runOnUiThread(() -> {
                JSObject data = new JSObject();
                data.put("tabId", tabId);
                data.put("linkUrl", linkUrl);
                data.put("imageUrl", imageUrl);
                data.put("videoUrl", videoUrl);
                data.put("text", label);
                data.put("x", tapX);
                data.put("y", tapY);
                notifyListeners("contextMenuRequest", data);
            });
        }

        /* Sniffer actions. Both arrive on a WebView thread, so the work is
         * handed to the UI thread; nothing here trusts the page beyond the URL
         * it was given (the download path validates the scheme again). */
        @JavascriptInterface
        public void downloadMedia(String url, String kind, String token) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            Activity activity = getActivity();
            if (activity == null) return;
            final String target = url;
            final String mime = mimeForMediaKind(kind, url);
            activity.runOnUiThread(() -> enqueueDownload(target, "", "", mime, tabId));
        }

        /* An HLS playlist is a text index, so the plain downloader would only
         * save a few KB of it. The segments are fetched and muxed natively. */
        @JavascriptInterface
        public void downloadHls(String url, String token) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            Activity activity = getActivity();
            if (activity == null) return;
            final String target = url;
            activity.runOnUiThread(() -> startHlsDownload(target, "", tabId));
        }

        /* YouTube and the short-video networks assemble their streams inside
         * their own player, so nothing usable is sniffed from the page: yt-dlp
         * extracts the real formats and merges them. */
        @JavascriptInterface
        public void downloadYtdlp(String url, String token, String titleText) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            Activity activity = getActivity();
            if (activity == null) return;
            final String target = url;
            final String title = titleText == null ? "" : titleText.trim();
            activity.runOnUiThread(() ->
                startYtdlpDownload(target, tabId, title, "bestvideo+bestaudio/best", null));
        }

        /* Quality presets from the unified page sheet: yt-dlp merges the matching
         * streams itself, so no format probe round trip is needed first. */
        @JavascriptInterface
        public void downloadYtdlpAt(String url, String token, String titleText, String quality) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            Activity activity = getActivity();
            if (activity == null) return;
            final String target = url;
            final String title = titleText == null ? "" : titleText.trim();
            final String format = ytdlpQualitySelector(quality);
            activity.runOnUiThread(() -> startYtdlpDownload(target, tabId, title, format, null));
        }

        /* The in-page yt-dlp tab: probe the page, then poll ytdlpFormats(). */
        @JavascriptInterface
        public void probeYtdlp(String url, String token) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            ytdlpFormatsJson = "";
            probeYtdlpFormats(url, tabId, "");
        }

        /* JSON of the last probe, "" while it is still running. */
        @JavascriptInterface
        public String ytdlpFormats(String token) {
            return secretToken.equals(token) ? ytdlpFormatsJson : "";
        }

        /* One tap on a listed format: the id goes to yt-dlp as picked (a
         * video-only id gets bestaudio merged in), and a typed name becomes both
         * the record label and the file name. */
        @JavascriptInterface
        public void downloadYtdlpFormat(String url, String token, String titleText,
                                        String formatId, String fileName) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            Activity activity = getActivity();
            if (activity == null) {
                toast("The app is not in the foreground.");
                return;
            }
            final String target = url;
            final String title = titleText == null ? "" : titleText.trim();
            final String name = fileName == null ? "" : fileName.trim();
            final String format = formatId == null || formatId.trim().isEmpty()
                ? "bestvideo+bestaudio/best" : formatId.trim();
            activity.runOnUiThread(() ->
                startYtdlpDownload(target, tabId, title, format, name.isEmpty() ? null : name));
        }

        @JavascriptInterface
        public void playMedia(String url, String kind, String token) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            /* Strict routing: only a direct stream or a local file reaches
             * ExoPlayer; a page URL belongs to the WebView's own player. */
            boolean direct = mediaKind(url) != null
                || url.startsWith("file:") || url.startsWith("content:")
                || "video".equals(kind) || "audio".equals(kind)
                || "hls".equals(kind) || "dash".equals(kind);
            if (!direct || isComplexSite(url)) {
                toast("Playing in WebView");
                return;
            }
            openPlayer(url, kind);
        }

        /* Only a direct stream or a local file reaches ExoPlayer. */
        @JavascriptInterface
        public void playYtdlp(String url, String token) {
            if (!secretToken.equals(token)) return;
            if (url == null || url.isEmpty()) return;
            if (isComplexSite(url)) {
                toast("Playing in WebView");
                return;
            }
            playYtdlpPage(url);
        }

        /* A gesture counts only while this app's window is in front. A page
         * left in the background must never move the phone's volume or screen. */
        private boolean windowFocused() {
            return MainActivity.windowFocused;
        }

        /* Left half of the player gesture: 0..1, or -1 to hand brightness back
         * to the system setting. */
        @JavascriptInterface
        public void setBrightness(float value, String token) {
            if (!secretToken.equals(token)) return;
            if (!windowFocused()) return;
            Activity activity = getActivity();
            if (activity == null) return;
            final float level = value < 0 ? -1f : Math.max(0.02f, Math.min(1f, value));
            activity.runOnUiThread(() -> {
                try {
                    WindowManager.LayoutParams params = activity.getWindow().getAttributes();
                    params.screenBrightness = level;
                    activity.getWindow().setAttributes(params);
                } catch (Exception error) {
                    Log.w(TAG, "Could not set brightness", error);
                }
            });
        }

        /* Right half of the gesture. A swipe yields an absolute level, so the
         * stream index is set directly instead of nudging a relative delta. */
        @JavascriptInterface
        public void setVolume(float value, String token) {
            if (!secretToken.equals(token)) return;
            if (!windowFocused()) return;
            try {
                AudioManager audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
                if (audio == null) return;
                int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int level = Math.round(Math.max(0f, Math.min(1f, value)) * max);
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
            } catch (Exception error) {
                Log.w(TAG, "Could not set volume", error);
            }
        }

        /* The page reports its own player state; it decides whether leaving the
         * app enters PiP and whether the background notification stays up. */
        @JavascriptInterface
        public void videoState(boolean playing, String title, String token) {
            if (!secretToken.equals(token)) return;
            MainActivity.webVideoPlaying = playing;
            if (playing) MediaPlaybackService.startWeb(getContext(), title);
            else MediaPlaybackService.stopWeb(getContext());
        }

        /* Position and duration for the notification, sent about once a second
         * while the page plays. Nothing is stored here. */
        @JavascriptInterface
        public void mediaProgress(double positionMs, double durationMs, boolean playing,
                                  String title, String token) {
            if (!secretToken.equals(token)) return;
            MediaPlaybackService.updateWebProgress(title, (long) positionMs, (long) durationMs, playing);
        }

        /* The player's real size, so PiP keeps the video's own shape. */
        @JavascriptInterface
        public void videoSize(double width, double height, String token) {
            if (!secretToken.equals(token)) return;
            MainActivity.webVideoWidth = (int) width;
            MainActivity.webVideoHeight = (int) height;
        }

        /* Gesture start point: the page asks where the level is now, so a swipe
         * adjusts from it instead of jumping to the middle. */
        @JavascriptInterface
        public float mediaLevel(String kind, String token) {
            if (!secretToken.equals(token)) return -1f;
            try {
                if ("volume".equals(kind)) {
                    AudioManager audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
                    if (audio == null) return -1f;
                    int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    return max <= 0 ? -1f : audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max;
                }
                Activity activity = getActivity();
                if (activity == null) return -1f;
                /* -1 means the window follows the system setting, which the page
                 * cannot read; the middle is the honest starting point. */
                float value = activity.getWindow().getAttributes().screenBrightness;
                return value < 0 ? 0.5f : value;
            } catch (Exception error) {
                Log.w(TAG, "Could not read the media level", error);
                return -1f;
            }
        }

        @JavascriptInterface
        public void enterPip(String token) {
            requestPiP(token);
        }

        /* The page's own PiP button. The playing flag stays whatever the page
         * reported, so leaving the app later still asks "is it playing?". */
        @JavascriptInterface
        public void requestPiP(String token) {
            if (!secretToken.equals(token)) return;
            Activity activity = getActivity();
            if (!(activity instanceof MainActivity)) return;
            activity.runOnUiThread(((MainActivity) activity)::enterPip);
        }
    }

    /* Placeholder stream for the temporary fallback in openPlayer(). */
    private static final String PLAYER_FALLBACK_URL =
        "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4";

    /* The stream the sniffer recorded last for a tab, or null. */
    private String[] lastTabMedia(int tabId) {
        synchronized (tabMedia) {
            LinkedHashMap<String, String> items = tabMedia.get(tabId);
            if (items == null || items.isEmpty()) return null;
            String last = null;
            for (String key : items.keySet()) last = key;
            return new String[] { last, items.get(last) };
        }
    }

    /** Debug entry point from Downloader settings: proves the player activity
     * itself still launches, with no sniffer or site involved. */
    @PluginMethod
    public void testNativePlayer(PluginCall call) {
        openPlayer(PLAYER_FALLBACK_URL, "video");
        call.resolve();
    }

    /** The one place a player intent is built: every entry point names the
     * activity explicitly, so no intent filter has to resolve it. */
    private void openPlayer(String url, String kind) {
        Activity activity = getActivity();
        if (activity == null) {
            toast("The app is not in the foreground.");
            return;
        }
        /* A page URL handed to the player plays nothing, so an empty resolve is
         * reported instead of silently starting a demo clip. */
        if (url == null || url.isEmpty()) {
            toast("No stream found for this page.");
            return;
        }
        final String target = url;
        final String resolved = kind == null ? "" : kind;
        activity.runOnUiThread(() -> {
            Intent intent = new Intent(activity, VideoPlayerActivity.class);
            intent.putExtra(VideoPlayerActivity.EXTRA_URL, target);
            intent.putExtra(VideoPlayerActivity.EXTRA_KIND, resolved);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                Toast.makeText(activity, "Launching Player...", Toast.LENGTH_SHORT).show();
                activity.startActivity(intent);
            } catch (Exception error) {
                Log.e(TAG, "Could not open the player", error);
                toast("Could not open the player.");
            }
        });
    }

    /* Plays a page by resolving one progressive mp4 with yt-dlp: a DASH
     * video+audio pair cannot be opened by ExoPlayer without a merge. Every step
     * is logged and toasted, because a silent resolve looks exactly like a dead
     * button on the device. */
    private void playYtdlpPage(String page) {
        ExecutorService executor = ytdlpExecutor;
        if (executor == null) {
            toast("The player is not ready yet.");
            return;
        }
        executor.execute(() -> {
            String stream = null;
            /* NewPipeExtractor first: it answers with a direct stream URL for the
             * sites it knows, and yt-dlp's YouTube client is the part that broke. */
            if (NewPipeDownloader.isSupported(page)) {
                String direct = NewPipeDownloader.playUrl(page);
                if (direct == null) {
                    try {
                        NewPipeDownloader.extractStreams(page);
                        direct = NewPipeDownloader.playUrl(page);
                    } catch (Exception error) {
                        Log.w(TAG, "NewPipe play extraction failed: " + page, error);
                    }
                }
                if (direct != null) {
                    Log.d(TAG, "NewPipe player url: " + direct);
                    openPlayer(direct, "video");
                    return;
                }
                Log.d(TAG, "NewPipe has no muxed stream for " + page + ", using yt-dlp");
            }
            try {
                toast("Extracting stream\u2026");
                Log.d(TAG, "yt-dlp -g -f \"best[ext=mp4]/best\" " + page);
                ensureYtdlp();
                YoutubeDLRequest request = new YoutubeDLRequest(page);
                request.addOption("--no-playlist");
                request.addOption("--no-check-certificate");
                addYtdlpWorkarounds(request);
                request.addOption("-f", "best[ext=mp4]/best");
                File cookies = youtubeCookiesFile();
                if (cookies != null) request.addOption("--cookies", cookies.getAbsolutePath());
                request.addOption("-g");
                YoutubeDLResponse response = YoutubeDL.getInstance().execute(request, null, null);
                Log.d(TAG, "yt-dlp exit=" + response.getExitCode()
                    + " out=" + response.getOut() + " err=" + response.getErr());
                if (response.getExitCode() == 0) stream = firstHttpLine(response.getOut());
                else toast("yt-dlp failed: " + firstLine(response.getErr()));
            } catch (Exception error) {
                Log.e(TAG, "yt-dlp play failed: " + page, error);
                toast("yt-dlp error: " + error.getMessage());
            }
            if (stream == null) {
                toast("No stream URL from yt-dlp. Try Download.");
                return;
            }
            Log.d(TAG, "player url: " + stream);
            /* No extension filter: yt-dlp answers with googlevideo URLs whose
             * mime type is in the query string, and ExoPlayer already opens
             * HLS, DASH and progressive media on its own. */
            openPlayer(stream, "video");
        });
    }

    private Tab createTabInternal(String url) {
        int id = nextTabId++;
        WebView view = new WebView(getContext());
        view.setBackgroundColor(Color.parseColor("#09090b"));
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setOverScrollMode(View.OVER_SCROLL_NEVER);
        /* Hardware layers keep the page composited; the drawing cache only adds
         * a second full-page bitmap and is a known white-screen source. */
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        view.setDrawingCacheEnabled(false);
        applySettingsTo(view);
        view.setWebViewClient(new TabClient(id));
        view.setWebChromeClient(new TabChromeClient(id));
        view.addJavascriptInterface(new PageBridge(id), "FourKeeperHost");
        view.setDownloadListener((downloadUrl, userAgent, contentDisposition, mimeType, contentLength) ->
            promptDownload(downloadUrl, userAgent, contentDisposition, mimeType, contentLength, id)
        );
        view.setOnTouchListener(new PullToRefreshListener(view));
        view.setVisibility(View.INVISIBLE);

        Tab tab = new Tab(id, view);
        tabs.put(id, tab);
        syncFingerprintScript(tab);

        FrameLayout root = rootView();
        if (root != null) {
            root.addView(view, boundsParams());
        }
        if (uiOverlayActive) {
            bringOverlayToFront();
        }

        if (url != null && !url.trim().isEmpty()) {
            tab.url = url;
            loadPage(view, url);
        }
        return tab;
    }

    private void destroyTab(Tab tab) {
        if (tab == null) return;
        forgetTabMedia(tab.id);
        try {
            tab.view.stopLoading();
        } catch (Exception ignored) {
        }
        try {
            ViewGroup parent = (ViewGroup) tab.view.getParent();
            if (parent != null) {
                parent.removeView(tab.view);
            }
        } catch (Exception ignored) {
        }
        try {
            tab.view.setOnTouchListener(null);
            tab.view.setWebChromeClient(null);
            /* Detach the clients so no late callback can reach a destroyed view. */
            tab.view.setWebViewClient(new WebViewClient());
            if (tab.privacyHandler != null) {
                tab.privacyHandler.remove();
                tab.privacyHandler = null;
            }
        } catch (Exception ignored) {
        }
        try {
            tab.view.destroy();
        } catch (Exception ignored) {
            /* A WebView whose renderer already died can throw here; the tab is
             * removed from the map either way, so the reference is dropped. */
        }
    }

    private void removeTabInternal(int id, boolean selectNeighbour) {
        List<Integer> order = new ArrayList<>(tabs.keySet());
        int index = order.indexOf(id);
        Tab tab = tabs.remove(id);
        destroyTab(tab);
        if (id == activeTabId) {
            activeTabId = -1;
            if (selectNeighbour && !tabs.isEmpty()) {
                List<Tab> remaining = new ArrayList<>(tabs.values());
                int nextIndex = Math.max(0, Math.min(index, remaining.size() - 1));
                activateTab(remaining.get(nextIndex));
            } else {
                applyActiveVisibility();
            }
        } else {
            applyActiveVisibility();
        }
    }

    private JSObject tabState(Tab tab) {
        JSObject object = new JSObject();
        if (tab == null) {
            object.put("id", -1);
            object.put("url", "");
            object.put("title", "");
            object.put("canGoBack", false);
            object.put("canGoForward", false);
            return object;
        }
        object.put("id", tab.id);
        object.put("url", tab.url == null ? "" : tab.url);
        object.put("title", tab.title == null ? "" : tab.title);
        object.put("canGoBack", canGoBack(tab));
        object.put("canGoForward", tab.view.canGoForward());
        return object;
    }

    private JSObject allTabsState() {
        JSArray array = new JSArray();
        for (Tab tab : tabs.values()) {
            array.put(tabState(tab));
        }
        JSObject result = new JSObject();
        result.put("tabs", array);
        result.put("activeTabId", activeTabId);
        return result;
    }

    private static boolean isTracker(String host) {
        if (host == null) return false;
        String lower = host.toLowerCase();
        for (String tracker : TRACKER_HOSTS) {
            if (lower.equals(tracker) || lower.endsWith("." + tracker)) return true;
        }
        return false;
    }

    /* Tracker endpoints served from a first-party host, where only the path
     * gives them away. Every rule needs a query marker or an exact pixel name,
     * so a language path such as /tr/ or a normal page never trips it. */
    private static final Pattern TRACKER_PATH_PATTERN = Pattern.compile(
        "(?:/tr\\?(?:[^#]*&)?ev=|/g/collect|/collect\\?v=|/__utm\\.gif|/pixel\\.gif|/beacon\\.gif)",
        Pattern.CASE_INSENSITIVE
    );

    private static boolean isTrackerPath(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            return TRACKER_PATH_PATTERN.matcher(url).find();
        } catch (Exception error) {
            return false;
        }
    }

    /* Media from an ad host is a creative, not the stream the user wants. The
     * blocker's own test decides, so the downloader list can never fill up with
     * hosts the browser already answers with 403 (exoclick, exosrv, exdynsrv,
     * juicyads, trafficjunky, popads...). The old check was a private regex
     * that knew four networks, which is why ad clips still reached the list. */
    private boolean isAdMedia(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            String host = Uri.parse(url).getHost();
            return isBlockedRequest(host, url);
        } catch (Exception error) {
            return false;
        }
    }

    private boolean isAdHost(String host) {
        AdBlockManager manager = adBlockManager;
        return manager != null && manager.isBlocked(host);
    }

    /**
     * Full ad test for one request: the downloaded host set first and then the
     * combined URL pattern for first-party ad paths such as /ads/, /pagead/ or
     * ad-banner.js. Runs on the WebView IO thread, allocates nothing per rule
     * and never waits on the network, so it cannot block the UI.
     */
    private boolean isBlockedRequest(String host, String url) {
        if (isAdHost(host)) return true;
        return isBlockedPathUrl(url);
    }

    /** The path half of {@link #isBlockedRequest}, without the hosts file. */
    private boolean isBlockedPathUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        /* Path-level rules: /ads/, /banners/, /popunder/, /sponsored/ are ads
         * whatever domain serves them. */
        if (AdBlockManager.isBlockedPath(url)) return true;
        try {
            return AD_URL_PATTERN.matcher(url).find();
        } catch (Exception error) {
            return false;
        }
    }

    /** True when tapping the URL should open the download sheet, not the page. */
    private static boolean isDownloadUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        int cut = lower.indexOf('#');
        if (cut >= 0) lower = lower.substring(0, cut);
        cut = lower.indexOf('?');
        if (cut >= 0) lower = lower.substring(0, cut);
        if (lower.endsWith("/")) return false;
        for (String extension : DOWNLOAD_EXTENSIONS) {
            if (lower.endsWith("." + extension)) return true;
        }
        return false;
    }

    /** The host of the page a request belongs to; $domain= needs it. */
    private String pageHost(int tabId) {
        Tab tab = tabs.get(tabId);
        return tab == null ? "" : hostOf(tab.url);
    }

    /* Uri.parse allocates a whole object per request, and this runs for every
     * sub-resource on the WebView IO thread. */
    private static String hostOf(String url) {
        if (url == null || url.isEmpty()) return "";
        int scheme = url.indexOf("://");
        int start = scheme < 0 ? 0 : scheme + 3;
        int end = url.length();
        for (int i = start; i < end; i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        int colon = url.indexOf(':', start);
        if (colon >= 0 && colon < end) end = colon;
        return url.substring(start, end).toLowerCase(Locale.US);
    }

    /* Once per origin per app run: the point is to break the cached-ad loop, not
     * to re-download every asset on each navigation. */
    private void clearServiceWorkerCache(WebView view, String url) {
        String host = hostOf(url);
        if (host.isEmpty() || !clearedCacheOrigins.add(host)) return;
        view.evaluateJavascript(SW_CACHE_CLEAR_JS, null);
    }

    /** Adds the EasyList element-hiding CSS for the page's host. */
    private void injectCosmeticFiltering(WebView view, String url) {
        FilterEngine engine = filterEngine;
        if (engine == null) return;
        String host = hostOf(url);
        if (host.isEmpty()) return;
        String css = engine.cosmeticCss(host);
        if (css.isEmpty()) return;
        String script;
        try {
            script = COSMETIC_STYLE_JS.replace("__4K_CSS__", JSONObject.quote(css));
        } catch (Exception error) {
            return;
        }
        view.evaluateJavascript(script, null);
    }

    /** Drops the injected style when the block is switched off at runtime. */
    private static void removeCosmeticFiltering(WebView view) {
        view.evaluateJavascript(
            "(function(){try{window.__4kCosmeticOn=false;"
                + "clearInterval(window.__4kCosmeticTimer);"
                + "var s=document.getElementById('4k-cosmetic');"
                + "if(s&&s.parentNode)s.parentNode.removeChild(s);}catch(e){}})();", null);
    }

    /**
     * The list's selectors land in one style element, re-applied on a timer so
     * a framework that swaps document.head cannot silently drop them (the same
     * reason the sniffer re-appends its host).
     */
    private static final String COSMETIC_STYLE_JS =
        "(function(){try{var css=__4K_CSS__;window.__4kCosmeticOn=true;"
            + "function apply(){if(!window.__4kCosmeticOn)return;"
            + "var s=document.getElementById('4k-cosmetic');"
            + "if(!s){s=document.createElement('style');s.id='4k-cosmetic';"
            + "s.textContent=css;(document.head||document.documentElement).appendChild(s);}}"
            + "apply();clearInterval(window.__4kCosmeticTimer);"
            + "window.__4kCosmeticTimer=setInterval(apply,1500);"
            + "}catch(e){}})();";

    /* 403, not 200: an empty 200 body is a successful resource, so the ad script
     * keeps going and the page waits for it. A forbidden answer is what the
     * hosts file used to do. */
    private static WebResourceResponse blockedResponse() {
        WebResourceResponse response =
            new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
        response.setStatusCodeAndReasonPhrase(403, "Forbidden");
        return response;
    }

    /* Ad-block blocks only: tracking protection keeps its own path. */
    private WebResourceResponse countedBlock(String url) {
        engineBlockCalls++;
        lastBlockedUrl = url.length() > 200 ? url.substring(0, 200) : url;
        return blockedResponse();
    }

    /* The one AdBlock decision, shared by the tab's WebViewClient and the service
     * worker client: a worker's own fetches never reach the former. */
    private boolean blocksRequest(String url, String host, boolean mainFrame, String documentHost) {
        try {
            return decide(url, host, mainFrame, documentHost);
        } catch (Exception error) {
            /* This runs inside a WebView callback (the service worker client has
             * its own thread); an exception escaping one of those kills the
             * process. Failing open keeps the page alive. */
            Log.w(TAG, "AdBlock decision failed for " + host, error);
            return false;
        }
    }

    private boolean decide(String url, String host, boolean mainFrame, String documentHost) {
        /* Network rules never block a main-frame navigation: EasyList matches
         * tracking-redirect URLs like google.com/goto?url=..., which Google uses
         * for normal search-result clicks, and a 403 on the main document kills
         * the whole page. */
        if (!adBlockEnabled || mainFrame) return false;
        /* The hosts file is parsed on a background thread at startup, so the
         * first page's requests used to race it and one ad-free moment was
         * enough for the page to cache its adverts. This runs on the WebView IO
         * thread, where waiting one parse is legal. */
        AdBlockManager manager = adBlockManager;
        if (manager != null && manager.size() == 0) manager.loadListsFromDisk();
        FilterEngine engine = filterEngine;
        if (engine == null) return isBlockedRequest(host, url);
        /* Exceptions (@@) come first so they can unblock a host the hosts file
         * lists, then the hosts file, then the rules; the path patterns are the
         * last layer. */
        int decision = engine.networkDecision(url, host, documentHost, isAdHost(host));
        if (decision == FilterEngine.DECISION_BLOCK) return true;
        return decision == FilterEngine.DECISION_NONE && isBlockedPathUrl(url);
    }

    /* Requests a page's service worker makes for its own fetch handlers never
     * pass through the tab's WebViewClient, which is how ad networks on pages
     * like xhamster kept serving creatives. The client is process-wide and has
     * no tab, so the page host that $domain= rules need is unknown here. */
    private void installServiceWorkerAdBlock() {
        try {
            if (!WebViewFeature.isFeatureSupported(
                WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)) {
                Log.w(TAG, "Service worker interception unsupported by this WebView");
                return;
            }
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                new ServiceWorkerClientCompat() {
                    @Override
                    public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                        Uri uri = request == null ? null : request.getUrl();
                        if (uri == null) return null;
                        String url = uri.toString();
                        String host = uri.getHost() == null
                            ? "" : uri.getHost().toLowerCase(Locale.US);
                        return blocksRequest(url, host, false, "")
                            ? countedBlock(url) : null;
                    }
                });
        } catch (Exception error) {
            Log.w(TAG, "Service worker interception unavailable", error);
        }
    }

    /* Link taps never pass through loadPage(), so DNT and DoH are applied to
     * the WebView's own requests here, on its IO thread. Anything OkHttp cannot
     * reproduce exactly (POST bodies, byte ranges, downloads, media streams) is
     * left to the WebView's native networking. Returns null in that case and on
     * any failure, which also makes the WebView fall back to its own stack.
     * shortcut: OkHttp follows redirects itself, so a redirected document keeps
     * the URL it was requested from; replace with a native load if a site's
     * relative links break after a redirect. */
    private WebResourceResponse proxiedResponse(WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (uri == null) return null;
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return null;
        if (!"GET".equalsIgnoreCase(request.getMethod())) return null;
        String url = uri.toString();
        if (isDownloadUrl(url) || mediaKind(url) != null) return null;
        try {
            Request.Builder builder = new Request.Builder().url(url).get();
            for (Map.Entry<String, String> header : request.getRequestHeaders().entrySet()) {
                String name = header.getKey();
                if (name == null || header.getValue() == null) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                /* Host and connection belong to the connection OkHttp opens
                 * itself, Accept-Encoding would disable its transparent gzip,
                 * Cookie is rebuilt from the cookie jar below, and the
                 * conditional/range headers are dropped so a 304 or a partial
                 * body is never handed over as if it were a full resource. */
                if (lower.equals("host") || lower.equals("connection") || lower.equals("accept-encoding")
                    || lower.equals("cookie") || lower.equals("range") || lower.equals("if-range")
                    || lower.equals("if-none-match") || lower.equals("if-modified-since")) {
                    continue;
                }
                builder.header(name, header.getValue());
            }
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) builder.header("Cookie", cookies);
            if (doNotTrack) {
                builder.header("DNT", "1").header("Sec-GPC", "1");
            }
            OkHttpClient client = dohEnabled ? getDohClient() : proxyClient;
            Response response = client.newCall(builder.build()).execute();
            for (String setCookie : response.headers("Set-Cookie")) {
                CookieManager.getInstance().setCookie(url, setCookie);
            }
            ResponseBody body = response.body();
            MediaType type = body.contentType();
            /* A main-frame document that dies halfway is replaced by the WebView's
             * own error page and the navigation is lost. Reading it fully first
             * turns any failure into a clean null below, which hands the
             * navigation to the WebView's native stack instead of an error page. */
            byte[] document = request.isForMainFrame() ? body.bytes() : null;
            Map<String, String> headers = new LinkedHashMap<>();
            for (String name : response.headers().names()) {
                String lower = name.toLowerCase(Locale.ROOT);
                /* OkHttp already ungzipped the body: forwarding the encoding or
                 * the compressed length makes the WebView misread the stream. */
                if (lower.equals("content-encoding") || lower.equals("content-length")
                    || lower.equals("transfer-encoding") || lower.equals("connection")) {
                    continue;
                }
                headers.put(name, response.header(name));
            }
            String mime = type == null ? null : type.type() + "/" + type.subtype();
            String charset = type == null || type.charset() == null ? null : type.charset().name();
            InputStream stream = document == null
                ? body.byteStream()
                : new ByteArrayInputStream(document);
            return new WebResourceResponse(mime, charset, response.code(), response.message(), headers, stream);
        } catch (Exception error) {
            return null;
        }
    }

    /* One endpoint per provider; the selector in Browser settings only picks
     * which of these OkHttp asks. Unknown values fall back to Cloudflare. */
    private static String dohUrl(String provider, String custom) {
        if ("custom".equals(provider)) {
            String url = custom == null ? "" : custom.trim();
            /* A plain-http resolver would send every lookup in the clear. */
            if (url.startsWith("https://")) return url;
        }
        if ("google".equals(provider)) return "https://dns.google/dns-query";
        if ("quad9".equals(provider)) return "https://dns.quad9.net/dns-query";
        if ("adguard".equals(provider)) return "https://dns.adguard-dns.com/dns-query";
        return "https://cloudflare-dns.com/dns-query";
    }

    /* A DoH endpoint that the network cannot reach must not cost the user a page:
     * every lookup that fails falls back to the system resolver instead of
     * failing the request, which is what made the first loads after launch hang
     * until the resolver was dropped. */
    private static final class FallbackDns implements Dns {
        private final Dns primary;

        FallbackDns(Dns primary) {
            this.primary = primary;
        }

        @Override
        public List<InetAddress> lookup(String hostname) throws UnknownHostException {
            try {
                List<InetAddress> answer = primary.lookup(hostname);
                if (answer != null && !answer.isEmpty()) return answer;
            } catch (IOException ignored) {
                /* Fall through to the system resolver. */
            }
            return Dns.SYSTEM.lookup(hostname);
        }
    }

    /* The selected provider's DoH endpoint resolves the names OkHttp connects to.
     * shortcut: IPv6 answers are dropped, because a network without a working
     * IPv6 route made OkHttp spend a connect timeout per address before falling
     * back; revisit if IPv6-only networks must work. */
    private OkHttpClient getDohClient() {
        OkHttpClient client = dohClient;
        if (client == null) {
            try {
                DnsOverHttps dns = new DnsOverHttps.Builder()
                    .client(new OkHttpClient())
                    .url(HttpUrl.get(dohUrl(dohProvider, dohCustomUrl)))
                    .resolvePrivateAddresses(true)
                    .includeIPv6(false)
                    .build();
                client = proxyClient.newBuilder().dns(new FallbackDns(dns)).build();
                dohClient = client;
            } catch (Exception error) {
                /* A rejected endpoint must not take the browser down with it:
                 * the system resolver is the fallback, and the field stays null
                 * so the next request tries DoH again. */
                Log.w(TAG, "DoH unavailable, using system DNS", error);
                return proxyClient;
            }
        }
        return client;
    }

    /* Called from onResume: a pooled connection and a resolver answer kept from
     * before the app was backgrounded belong to the network the phone had then,
     * which is what surfaces as ERR_NAME_NOT_RESOLVED on the first page after
     * reopening. Dropping both makes the next request start clean. */
    static void flushDnsCache() {
        try {
            EmbeddedWebViewPlugin plugin = instance;
            if (plugin == null) return;
            plugin.dohClient = null;
            plugin.proxyClient.connectionPool().evictAll();
        } catch (Exception error) {
            /* Called from WebView callbacks: a failed flush must never be the
             * reason the app dies. */
            Log.w(TAG, "DNS flush failed", error);
        }
    }

    private void injectFingerprintScript(WebView view) {
        if (view == null || !fingerprintBlockEnabled || !javaScriptEnabled) return;
        try {
            view.evaluateJavascript(FINGERPRINT_JS, null);
        } catch (Exception ignored) {
        }
    }

    /* Document-start injection is the only point where the overrides exist
     * before page scripts read them. onPageStarted keeps the evaluateJavascript
     * fallback for WebViews without that feature. */
    private void syncFingerprintScript(Tab tab) {
        if (tab == null) return;
        try {
            if (tab.privacyHandler != null) {
                tab.privacyHandler.remove();
                tab.privacyHandler = null;
            }
        } catch (Exception ignored) {
        }
        if (!fingerprintBlockEnabled || !javaScriptEnabled) return;
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                tab.privacyHandler = WebViewCompat.addDocumentStartJavaScript(
                    tab.view,
                    FINGERPRINT_JS,
                    Collections.singleton("*")
                );
            }
        } catch (Exception ignored) {
        }
    }

    private String encodeFavicon(Bitmap bitmap) {
        if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) return null;
        try {
            Bitmap scaled = Bitmap.createScaledBitmap(bitmap, 32, 32, true);
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.PNG, 85, stream);
            if (scaled != bitmap) scaled.recycle();
            return "data:image/png;base64," + Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP);
        } catch (Exception error) {
            return null;
        }
    }

    private class TabClient extends WebViewClient {
        private final int tabId;

        TabClient(int tabId) {
            this.tabId = tabId;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String scheme = uri.getScheme();
            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                /* A main-frame link that points straight at a file is a download,
                 * not a page: ask the user first instead of navigating. */
                if (request.isForMainFrame() && isDownloadUrl(uri.toString())) {
                    promptDownload(
                        uri.toString(),
                        view.getSettings().getUserAgentString(),
                        null,
                        "",
                        0L,
                        tabId
                    );
                    return true;
                }
                return false;
            }
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(intent);
            } catch (Exception ignored) {
            }
            return true;
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            /* YouTube and X swap pages with pushState: onPageStarted never runs,
             * so the previous page's streams stayed on the sheet and its button
             * showed up on a search page. A changed main-frame URL clears them. */
            if (isReload || url == null) return;
            Tab tab = tabs.get(tabId);
            if (tab == null || url.equals(tab.url)) return;
            tab.url = url;
            clearTabMedia(tabId, "navigation");
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            clearTabMedia(tabId, "navigation");
            Tab tab = tabs.get(tabId);
            if (tab != null && url != null && !"about:blank".equals(url) && !url.startsWith("data:")) {
                tab.url = url;
                tab.errorPage = false;
                recordHistory(tab, url);
            }
            injectFingerprintScript(view);
            JSObject data = new JSObject();
            data.put("tabId", tabId);
            data.put("activeTabId", activeTabId);
            data.put("url", url == null ? "" : url);
            notifyListeners("pageStarted", data);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            Tab tab = tabs.get(tabId);
            if (tab != null) {
                if (url != null && !"about:blank".equals(url)) tab.url = url;
                tab.title = view.getTitle() == null ? tab.title : view.getTitle();
            }
            view.evaluateJavascript(TAP_STYLE_JS, null);
            if (!webDarkMode) {
                view.evaluateJavascript(LIGHT_COLOR_SCHEME_JS, null);
            }
            if (adBlockEnabled) {
                view.evaluateJavascript(AD_HIDE_CSS_JS, null);
                injectCosmeticFiltering(view, url);
                clearServiceWorkerCache(view, url);
                view.evaluateJavascript(overlayJs(), null);
            }
            if (javaScriptEnabled) {
                view.evaluateJavascript(CONTEXT_MENU_JS, null);
            }
            if (snifferEnabled) {
                view.evaluateJavascript(snifferJs(), null);
                view.evaluateJavascript(MEDIA_SCAN_JS, value -> handleScannedMedia(tabId, value));
                pushSniffer(tabId);
            }
            JSObject data = tabState(tab);
            data.put("tabId", tabId);
            data.put("activeTabId", activeTabId);
            data.put("canGoBack", canGoBack(tab));
            data.put("canGoForward", view.canGoForward());
            data.put("title", view.getTitle() == null ? "" : view.getTitle());
            String icon = encodeFavicon(view.getFavicon());
            if (icon != null) {
                data.put("favicon", icon);
            }
            notifyListeners("pageLoaded", data);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (!request.isForMainFrame()) return;
            /* The resolver gave up on a name: drop the pooled connections and
             * the DoH client so the user's retry starts from a clean state. */
            if (error.getErrorCode() == ERROR_HOST_LOOKUP) flushDnsCache();
            String failedUrl = request.getUrl().toString();
            String message = String.valueOf(error.getDescription());
            JSObject data = new JSObject();
            data.put("tabId", tabId);
            data.put("activeTabId", activeTabId);
            data.put("url", failedUrl);
            data.put("code", error.getErrorCode());
            data.put("message", message);
            notifyListeners("pageError", data);
            Tab tab = tabs.get(tabId);
            if (tab != null) {
                tab.errorPage = true;
                /* The failed navigation never became a page: drop it so Back
                 * returns to the previous one instead of retrying a dead URL. */
                int last = tab.history.size() - 1;
                if (last >= 0 && failedUrl.equals(tab.history.get(last))) {
                    tab.history.remove(last);
                }
            }
            view.loadDataWithBaseURL(null, errorPage(message, failedUrl), "text/html", "utf-8", null);
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            /* Android calls this on a WebView IO thread, never the UI thread, and
             * every request the app makes passes through here. Proxying through
             * OkHttp costs a fresh TLS handshake per connection and bypasses the
             * WebView's connection pool, HTTP/2 and disk cache; doing that for
             * every sub-resource is what made pages take 4-8 seconds. Only
             * requests that genuinely need OkHttp are proxied: DoH (the system
             * resolver cannot use it) and the main document when the DoNotTrack
             * header has to ride along. Everything else stays native after one
             * in-memory host lookup. */
            final Uri uri = request.getUrl();
            if (uri == null) return null;
            final String url = uri.toString();
            interceptCalls++;

            /* Hardcoded networks were only a probe while the list lookup was
             * unreachable from here; the real host set is checked below. */
            final String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
            if (blocksRequest(url, host, request.isForMainFrame(), pageHost(tabId))) {
                return countedBlock(url);
            }

            final boolean trackers = trackingProtectionEnabled;
            final boolean mainFrame = request.isForMainFrame();
            final boolean documentHeader = doNotTrack && mainFrame;
            /* The media sniffer is its own feature: with tracking protection off
             * this used to return before detectMediaRequest, so a page's streams
             * were only found when the user happened to have that toggle on.
             * Without the sniff, a blob/MSE player and a first-party HLS never
             * reach the list at all. */
            final boolean sniff = snifferEnabled;
            if (!trackers && !dohEnabled && !documentHeader && !sniff) return null;
            if (!mainFrame) {
                /* Host and path are both checked: a tracker on a first-party
                 * host only shows up in the path. */
                if (trackers && (isTracker(host) || isTrackerPath(url))) return blockedResponse();
                if (sniff) detectMediaRequest(tabId, request);
            }
            /* Only DoH and the DoNotTrack main document reach the proxy. */
            if (dohEnabled || documentHeader) {
                WebResourceResponse response = proxiedResponse(request);
                if (response != null) return response;
            }
            return null;
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            Activity activity = getActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    if (tabs.containsKey(tabId)) {
                        removeTabInternal(tabId, true);
                    }
                });
            }
            JSObject data = new JSObject();
            data.put("tabId", tabId);
            notifyListeners("tabCrashed", data);
            return true;
        }
    }

    private class TabChromeClient extends WebChromeClient {
        private final int tabId;
        /* The site's fullscreen view while it is on screen, with the callback
         * that has to be told when it leaves. */
        private View customView;
        private CustomViewCallback customViewCallback;

        TabChromeClient(int tabId) {
            this.tabId = tabId;
        }

        /**
         * A page asked for a popup (target=_blank or window.open). The page must
         * get a real window handle or its follow-up .focus()/.close() throws and
         * kills the calling script, so hand WebView a throwaway WebView and
         * abort the load as soon as the URL is known. Nothing is ever shown: the
         * shell offers the URL as a new tab instead.
         */
        @Override
        public boolean onCreateWindow(
            WebView view,
            boolean isDialog,
            boolean isUserGesture,
            android.os.Message resultMsg
        ) {
            WebView popup = new WebView(view.getContext());
            popup.setWebViewClient(
                new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView target, WebResourceRequest request) {
                        requestTab(request.getUrl().toString(), target);
                        return true;
                    }

                    @Override
                    public boolean shouldOverrideUrlLoading(WebView target, String url) {
                        requestTab(url, target);
                        return true;
                    }
                }
            );
            WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(popup);
            resultMsg.sendToTarget();
            return true;
        }

        /** Reports an intercepted popup URL, then disposes the throwaway view. */
        private void requestTab(String url, WebView popup) {
            String scheme = url == null ? null : Uri.parse(url).getScheme();
            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                JSObject data = new JSObject();
                data.put("url", url);
                data.put("tabId", tabId);
                notifyListeners("newTabRequested", data);
            }
            /* Destroy on the next turn: destroying inside the load callback
             * aborts the WebView mid-call. */
            popup.postDelayed(popup::destroy, 1000);
        }

        /**
         * The page's own fullscreen button hands WebView a custom view.
         * Capacitor ships no fullscreen container, so the framework default
         * leaves a black screen: attach the view to the activity's decor view,
         * which already covers the display, and the site's own landscape player
         * works. Every failure is toasted, never swallowed.
         */
        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            Activity activity = getActivity();
            Log.d(TAG, "onShowCustomView activity=" + activity + " hasView=" + (view != null)
                + " current=" + (customView != null));
            if (activity == null || view == null || customView != null) {
                try {
                    callback.onCustomViewHidden();
                } catch (Exception ignored) {
                }
                toast("Fullscreen failed.");
                return;
            }
            try {
                ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
                customView = view;
                customViewCallback = callback;
                view.setBackgroundColor(Color.BLACK);
                decor.addView(view, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
                Log.d(TAG, "Fullscreen view attached to the decor view");
            } catch (Exception error) {
                Log.e(TAG, "Fullscreen failed", error);
                customView = null;
                customViewCallback = null;
                try {
                    callback.onCustomViewHidden();
                } catch (Exception ignored) {
                }
                toast("Fullscreen failed.");
            }
        }

        @Override
        public void onHideCustomView() {
            View view = customView;
            CustomViewCallback callback = customViewCallback;
            customView = null;
            customViewCallback = null;
            Activity activity = getActivity();
            if (activity != null) {
                ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
                if (view != null && view.getParent() == decor) decor.removeView(view);
                decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
            /* The page keeps drawing its own player only after the callback
             * confirms the custom view is gone. */
            if (callback != null) callback.onCustomViewHidden();
        }

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            JSObject data = new JSObject();
            data.put("tabId", tabId);
            data.put("activeTabId", activeTabId);
            data.put("progress", newProgress);
            notifyListeners("loadProgress", data);
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            Tab tab = tabs.get(tabId);
            if (tab != null && title != null) tab.title = title;
            JSObject data = new JSObject();
            data.put("tabId", tabId);
            data.put("activeTabId", activeTabId);
            data.put("title", title == null ? "" : title);
            notifyListeners("titleChanged", data);
        }

        @Override
        public void onReceivedIcon(WebView view, Bitmap icon) {
            String encoded = encodeFavicon(icon);
            if (encoded == null) return;
            JSObject data = new JSObject();
            data.put("tabId", tabId);
            data.put("favicon", encoded);
            data.put("url", view.getUrl() == null ? "" : view.getUrl());
            notifyListeners("faviconChanged", data);
        }
    }

    /* Sites that build their media inside their own player. A watch page has no
     * stream URL to hand to ExoPlayer, and the page player is already there. */
    private static final String[] COMPLEX_SITES = {
        "youtube.com", "youtu.be", "twitter.com", "x.com", "instagram.com",
        "tiktok.com", "facebook.com", "vimeo.com", "twitch.tv"
    };

    private static boolean isComplexSite(String url) {
        if (url == null || url.isEmpty()) return false;
        String host;
        try {
            host = Uri.parse(url).getHost();
        } catch (Exception error) {
            return false;
        }
        if (host == null) return false;
        host = host.toLowerCase(Locale.US);
        if (host.startsWith("www.") || host.startsWith("m.") || host.startsWith("mobile.")) {
            host = host.substring(host.indexOf('.') + 1);
        }
        for (String site : COMPLEX_SITES) {
            if (host.equals(site) || host.endsWith("." + site)) return true;
        }
        return false;
    }

    private static String mediaKind(String url) {
        if (url == null || url.isEmpty()) return null;
        String lower = url.toLowerCase();
        int cut = lower.indexOf('#');
        if (cut >= 0) lower = lower.substring(0, cut);
        cut = lower.indexOf('?');
        if (cut >= 0) lower = lower.substring(0, cut);
        if (lower.endsWith(".m3u8") || lower.endsWith(".m3u")) return "hls";
        if (lower.endsWith(".mpd")) return "dash";
        if (lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".m4v")
            || lower.endsWith(".mkv") || lower.endsWith(".mov")) return "video";
        if (lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".aac")
            || lower.endsWith(".ogg")) return "audio";
        return null;
    }

    /* Thumbnails, hover previews and sprite sheets are HLS playlists too, and a
     * page requests dozens of them. They are never the stream the user wants. */
    private static boolean isPreviewMedia(String url) {
        String lower = url.toLowerCase(Locale.US);
        return lower.contains("thumb") || lower.contains("preview")
            || lower.contains("sprite") || lower.contains("poster");
    }

    private void detectMediaRequest(int tabId, WebResourceRequest request) {
        try {
            if (!snifferEnabled) return;
            if (request == null || request.getUrl() == null || request.isForMainFrame()) return;
            final String url = request.getUrl().toString();
            final String kind = mediaKind(url);
            if (kind == null) return;
            /* Ad creative is media too, and it is often the first stream a page
             * requests: drop it before it reaches the sniffer list. */
            if (isAdMedia(url)) return;
            /* Called on a WebView IO thread for every sub-resource. Skip URLs we
             * already know about before hopping to the UI thread, otherwise a
             * media-heavy page queues thousands of redundant runnables. */
            synchronized (tabMedia) {
                LinkedHashSet<String> seen = reportedMedia.get(tabId);
                if (seen != null && seen.contains(url)) return;
            }
            final int mediaTabId = tabId;
            Activity activity = getActivity();
            if (activity == null) return;
            activity.runOnUiThread(() -> recordTabMedia(mediaTabId, url, kind, "network"));
        } catch (Exception ignored) {
        }
    }

    private void recordTabMedia(int tabId, String url, String kind, String source) {
        if (tabId < 0 || url == null || url.isEmpty()) return;
        /* A JS scan already in flight can land after the sniffer was switched off
         * for the dashboard; drop it instead of reviving the list. */
        if (!snifferEnabled) return;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return;
        /* Ads are sniffed too when blocking is off or the host is not listed. */
        if (isAdMedia(url)) return;
        String resolved = kind == null || kind.isEmpty() ? mediaKind(url) : kind;
        if (resolved == null) return;
        if ("hls".equals(resolved) && isPreviewMedia(url)) return;
        boolean added = false;
        synchronized (tabMedia) {
            LinkedHashSet<String> seen = reportedMedia.get(tabId);
            if (seen == null) {
                seen = new LinkedHashSet<>();
                reportedMedia.put(tabId, seen);
            }
            /* Report each URL at most once per navigation, even after it has been
             * evicted from the capped list. */
            if (seen.contains(url) || seen.size() >= MAX_REPORTED_MEDIA) return;
            seen.add(url);
            LinkedHashMap<String, String> items = tabMedia.get(tabId);
            if (items == null) {
                items = new LinkedHashMap<>();
                tabMedia.put(tabId, items);
            }
            if (!items.containsKey(url)) {
                /* One HLS entry per tab: a player asks for the master playlist and
                 * then every variant, and only the first is the stream itself. */
                if ("hls".equals(resolved) && items.containsValue("hls")) return;
                items.put(url, resolved);
                while (items.size() > MAX_MEDIA_ITEMS) {
                    String oldest = items.keySet().iterator().next();
                    items.remove(oldest);
                }
                added = true;
            }
        }
        if (!added) return;
        JSObject data = new JSObject();
        data.put("tabId", tabId);
        data.put("activeTabId", activeTabId);
        data.put("url", url);
        data.put("kind", resolved);
        data.put("source", source == null ? "" : source);
        data.put("title", mediaTitleForTab(tabId));
        notifyListeners("mediaDetected", data);
        pushSniffer(tabId);
    }

    private void handleScannedMedia(int tabId, String value) {
        if (value == null || value.isEmpty() || "null".equals(value)) return;
        try {
            JSONArray found = new JSONArray(value);
            for (int i = 0; i < found.length(); i++) {
                JSONObject item = found.optJSONObject(i);
                if (item == null) continue;
                recordTabMedia(tabId, item.optString("url", ""), item.optString("kind", ""), "page");
            }
        } catch (Exception ignored) {
        }
    }

    private void clearTabMedia(int tabId, String reason) {
        boolean had;
        synchronized (tabMedia) {
            had = tabMedia.remove(tabId) != null;
            reportedMedia.remove(tabId);
        }
        if (!had) return;
        JSObject data = new JSObject();
        data.put("tabId", tabId);
        data.put("activeTabId", activeTabId);
        data.put("reason", reason == null ? "" : reason);
        notifyListeners("mediaCleared", data);
        pushSniffer(tabId);
    }

    /* Draws the floating button inside the page for one tab. Only the visible
     * tab is pushed: a background tab must never paint over the page the user
     * is reading. */
    private void pushSniffer(int tabId) {
        if (!snifferEnabled || !javaScriptEnabled) return;
        if (tabId != activeTabId) return;
        Tab tab = tabs.get(tabId);
        if (tab == null) return;
        JSONArray items = new JSONArray();
        synchronized (tabMedia) {
            LinkedHashMap<String, String> map = tabMedia.get(tabId);
            if (map != null) {
                for (Map.Entry<String, String> entry : map.entrySet()) {
                    try {
                        JSONObject item = new JSONObject();
                        item.put("url", entry.getKey());
                        item.put("kind", entry.getValue());
                        items.put(item);
                    } catch (Exception ignored) {
                        /* org.json throws a checked JSONException in the Android
                         * stub jar; one bad item must not drop the rest. */
                    }
                }
            }
        }
        try {
            tab.view.evaluateJavascript(
                "window.__4kSniffer&&window.__4kSniffer.update(" + items + ");", null);
        } catch (Exception ignored) {
        }
    }

    private static String mimeForMediaKind(String kind, String url) {
        String resolved = kind == null || kind.isEmpty() ? mediaKind(url) : kind;
        if ("hls".equals(resolved)) return "application/vnd.apple.mpegurl";
        if ("dash".equals(resolved)) return "application/dash+xml";
        if ("audio".equals(resolved)) {
            String lower = url == null ? "" : url.toLowerCase(Locale.US);
            return lower.contains(".m4a") || lower.contains(".aac") ? "audio/mp4" : "audio/mpeg";
        }
        return "video/mp4";
    }

    private void forgetTabMedia(int tabId) {
        synchronized (tabMedia) {
            tabMedia.remove(tabId);
            reportedMedia.remove(tabId);
        }
    }

    private String mediaTitleForTab(int tabId) {
        Tab tab = tabs.get(tabId);
        return tab == null || tab.title == null ? "" : tab.title;
    }

    private static String escapeHtml(String text) {
        if (text == null) return "";
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;");
    }

    /* The failed load keeps a way out and a second chance: Retry, Back to the
     * page that worked, and an automatic retry the moment the connection is
     * back. A dead end page is worse than the error itself. */
    private static String errorPage(String message, String url) {
        String target;
        try {
            /* Quoted for a JS string, with the tag delimiters neutralised so a
             * hostile URL cannot close the script block. */
            target = JSONObject.quote(url == null ? "" : url)
                .replace("<", "\\u003c")
                .replace(">", "\\u003e");
        } catch (Exception ignored) {
            target = "''";
        }
        return "<!DOCTYPE html><html><head>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<style>"
            + "html,body{margin:0;height:100%;background:#09090b;color:#a1a1aa;font-family:system-ui,sans-serif;}"
            + "body{display:flex;flex-direction:column;align-items:center;justify-content:center;box-sizing:border-box;padding:32px;text-align:center;}"
            + "h1{margin:0 0 10px;font-size:18px;font-weight:600;color:#ffffff;}"
            + "p{margin:3px 0;font-size:13px;word-break:break-word;}"
            + ".hint{margin-top:14px;font-size:12px;color:#71717a;}"
            + ".actions{display:flex;gap:10px;margin-top:20px;}"
            + "a,button{display:inline-block;border-radius:12px;padding:11px 18px;font-size:14px;"
            + "font-weight:600;text-decoration:none;cursor:pointer;color:#fafafa;"
            + "background:transparent;border:1px solid #3f3f46;}"
            + "a{background:#fafafa;color:#09090b;border-color:#fafafa;}"
            + "</style></head><body>"
            + "<h1>Can't open this page</h1>"
            + "<p>" + escapeHtml(message) + "</p>"
            + "<p>" + escapeHtml(url) + "</p>"
            + "<div class='actions'><a href=\"" + escapeHtml(url) + "\">Try again</a>"
            + "<button type='button' onclick=\"try{history.back()}catch(e){}\">Go back</button></div>"
            + "<p class='hint'>Retrying by itself when the connection returns.</p>"
            + "<script>(function(){"
            + "var target=" + target + ",done=false,tries=0;"
            + "function go(){if(done)return;done=true;location.href=target;}"
            + "window.addEventListener('online',function(){setTimeout(go,800);});"
            + "var timer=setInterval(function(){"
            + "if(done||++tries>8){clearInterval(timer);return;}"
            + "try{fetch(target,{method:'HEAD',mode:'no-cors',cache:'no-store'}).then(go,function(){});}catch(e){}"
            + "},4000);"
            + "document.addEventListener('visibilitychange',function(){"
            + "if(document.visibilityState==='hidden')done=true;});"
            + "})();</script>"
            + "</body></html>";
    }

    @PluginMethod
    public void mount(PluginCall call) {
        int x = call.getInt("x", 0);
        int y = call.getInt("y", 0);
        int width = call.getInt("width", 0);
        int height = call.getInt("height", 0);
        int reserveBottom = call.getInt("reserveBottom", 0);

        runOnUi(call, () -> {
            boolean unchanged = boundsApplied
                && boundsX == x
                && boundsY == y
                && boundsWidth == width
                && boundsHeight == height
                && boundsReserveBottom == reserveBottom;
            boundsX = x;
            boundsY = y;
            boundsWidth = width;
            boundsHeight = height;
            boundsReserveBottom = reserveBottom;
            if (unchanged) {
                call.resolve();
                return;
            }
            boundsApplied = true;
            for (Tab tab : tabs.values()) {
                tab.view.setLayoutParams(boundsParams());
            }
            /* Resolve only after the layout params are applied, so the shell can
             * await mount() and know the page view no longer overlaps the nav. */
            call.resolve();
        });
    }

    @PluginMethod
    public void createTab(PluginCall call) {
        String url = call.getString("url", "");
        boolean activate = call.getData().optBoolean("activate", true);
        boolean lazy = call.getData().optBoolean("lazy", false);
        String title = call.getString("title", "");

        runOnUi(call, () -> {
            Tab tab = createTabInternal(lazy ? "" : (url == null ? "" : url.trim()));
            if (lazy && url != null && !url.trim().isEmpty()) {
                tab.url = url.trim();
                tab.title = title == null ? "" : title;
                tab.pendingUrl = tab.url;
            }
            if (activate || activeTabId == -1) {
                activateTab(tab);
            }
            JSObject result = tabState(tab);
            result.put("activeTabId", activeTabId);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void switchTab(PluginCall call) {
        Integer id = call.getInt("id");
        if (id == null) {
            call.reject("A tab id is required.");
            return;
        }
        runOnUi(call, () -> {
            Tab tab = tabs.get(id);
            if (tab == null) {
                call.reject("Unknown tab.");
                return;
            }
            activateTab(tab);
            JSObject result = tabState(tab);
            result.put("activeTabId", activeTabId);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void closeTab(PluginCall call) {
        Integer id = call.getInt("id");
        if (id == null) {
            call.reject("A tab id is required.");
            return;
        }
        runOnUi(call, () -> {
            if (!tabs.containsKey(id)) {
                call.reject("Unknown tab.");
                return;
            }
            removeTabInternal(id, true);
            JSObject result = allTabsState();
            result.put("active", tabState(getActiveTab()));
            call.resolve(result);
        });
    }

    @PluginMethod
    public void closeAllTabs(PluginCall call) {
        String url = call.getString("url", "");
        runOnUi(call, () -> {
            for (Integer id : new ArrayList<>(tabs.keySet())) {
                destroyTab(tabs.remove(id));
            }
            activeTabId = -1;
            Tab fresh = null;
            if (url != null && !url.trim().isEmpty()) {
                fresh = createTabInternal(url.trim());
                activateTab(fresh);
            }
            JSObject result = allTabsState();
            result.put("active", tabState(fresh));
            call.resolve(result);
        });
    }

    @PluginMethod
    public void getTabs(PluginCall call) {
        runOnUi(call, () -> {
            JSObject result = allTabsState();
            result.put("active", tabState(getActiveTab()));
            call.resolve(result);
        });
    }

    @PluginMethod
    public void getTabMedia(PluginCall call) {
        JSArray items = new JSArray();
        synchronized (tabMedia) {
            for (Map.Entry<Integer, LinkedHashMap<String, String>> entry : tabMedia.entrySet()) {
                for (Map.Entry<String, String> media : entry.getValue().entrySet()) {
                    JSObject item = new JSObject();
                    item.put("tabId", entry.getKey());
                    item.put("url", media.getKey());
                    item.put("kind", media.getValue());
                    item.put("title", mediaTitleForTab(entry.getKey()));
                    items.put(item);
                }
            }
        }
        JSObject result = new JSObject();
        result.put("items", items);
        result.put("activeTabId", activeTabId);
        call.resolve(result);
    }

    /* App-side copy of the bridge token. Pages cannot reach plugin methods, so
     * this never hands the secret to page JavaScript. */
    @PluginMethod
    public void getBridgeToken(PluginCall call) {
        JSObject result = new JSObject();
        result.put("token", secretToken);
        call.resolve(result);
    }

    @PluginMethod
    public void loadUrl(PluginCall call) {
        String url = call.getString("url");
        if (url == null || url.trim().isEmpty()) {
            call.reject("A URL is required.");
            return;
        }
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            if (tab == null) {
                tab = createTabInternal(url);
                activateTab(tab);
            } else {
                tab.pendingUrl = null;
                tab.url = url;
                loadPage(tab.view, url);
            }
            JSObject result = tabState(tab);
            result.put("activeTabId", activeTabId);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void goBack(PluginCall call) {
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            boolean moved = false;
            if (tab != null) {
                if (tab.view.canGoBack()) {
                    tab.view.goBack();
                    moved = true;
                } else if (tab.errorPage && !tab.history.isEmpty()) {
                    /* The error page replaced the WebView's entry, so its own
                     * history is gone: reopen the last page that rendered. */
                    loadPage(tab.view, tab.history.get(tab.history.size() - 1));
                    moved = true;
                } else if (tab.history.size() >= 2) {
                    tab.history.remove(tab.history.size() - 1);
                    loadPage(tab.view, tab.history.get(tab.history.size() - 1));
                    moved = true;
                }
            }
            JSObject result = new JSObject();
            result.put("moved", moved);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void goForward(PluginCall call) {
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            boolean moved = tab != null && tab.view.canGoForward();
            if (moved) tab.view.goForward();
            JSObject result = new JSObject();
            result.put("moved", moved);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void reload(PluginCall call) {
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            if (tab != null) tab.view.reload();
        });
        call.resolve();
    }

    @PluginMethod
    public void stopLoading(PluginCall call) {
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            if (tab != null) tab.view.stopLoading();
        });
        call.resolve();
    }

    /**
     * Queue a direct download for a media URL that the sniffer surfaced on the
     * dashboard. Uses the same pipeline as a WebView DownloadListener so the
     * file lands in the configured download folder and shows up in the list.
     */
    @PluginMethod
    public void downloadMedia(PluginCall call) {
        String url = call.getString("url", "");
        if (url == null || url.trim().isEmpty()) {
            call.reject("A media URL is required.");
            return;
        }
        String mime = call.getString("mime", "");
        String kind = call.getString("kind", "");
        if ((mime == null || mime.isEmpty()) && kind != null) {
            if (kind.equalsIgnoreCase("audio")) mime = "audio/*";
            else if (kind.equalsIgnoreCase("video")) mime = "video/*";
        }
        Integer tabId = call.getInt("tabId");
        int sourceTabId = (tabId != null && tabId >= 0) ? tabId : activeTabId;
        final String targetUrl = url.trim();
        final String targetMime = mime == null ? "" : mime;
        runOnUi(call, () -> enqueueDownload(targetUrl, null, null, targetMime, sourceTabId));
        call.resolve();
    }

    /**
     * Merges an HLS stream into one MP4 with media3 Transformer. The playlist is
     * fetched, the segments are pulled through ExoPlayer and the muxer writes a
     * single file, so the list ends up with a real video instead of a 7 KB
     * playlist. Runs on the UI thread because Transformer needs a Looper.
     */
    @PluginMethod
    public void downloadHls(PluginCall call) {
        String url = call.getString("url", "");
        if (url == null || url.trim().isEmpty()) {
            call.reject("An HLS URL is required.");
            return;
        }
        String filename = call.getString("filename", "");
        Integer tabId = call.getInt("tabId");
        int sourceTabId = (tabId != null && tabId >= 0) ? tabId : activeTabId;
        final String targetUrl = url.trim();
        final String targetName = filename == null ? "" : filename;
        runOnUi(call, () -> startHlsDownload(targetUrl, targetName, sourceTabId));
        call.resolve();
    }

    /**
     * Starts a download the user confirmed in the download prompt. The filename
     * the prompt showed is passed through as a Content-Disposition header so
     * URLUtil keeps it instead of re-guessing a different name.
     */
    @PluginMethod
    public void startDownload(PluginCall call) {
        String url = call.getString("url", "");
        if (url == null || url.trim().isEmpty()) {
            call.reject("A download URL is required.");
            return;
        }
        String filename = call.getString("filename", "");
        String mime = call.getString("mime", "");
        String userAgent = call.getString("userAgent", "");
        Integer tabId = call.getInt("tabId");
        int sourceTabId = (tabId != null && tabId >= 0) ? tabId : activeTabId;
        String disposition = "attachment";
        if (filename != null && !filename.trim().isEmpty()) {
            disposition = "attachment; filename=\"" + safeFilename(filename) + "\"";
        }
        final String targetUrl = url.trim();
        final String targetDisposition = disposition;
        final String targetMime = mime == null ? "" : mime;
        final String targetAgent = userAgent == null ? "" : userAgent;
        runOnUi(call, 
            () -> enqueueDownload(targetUrl, targetAgent, targetDisposition, targetMime, sourceTabId)
        );
        call.resolve();
    }

    @PluginMethod
    public void setVisibility(PluginCall call) {
        boolean visible = call.getBoolean("visible", true);
        browserVisible = visible;
        runOnUi(call, this::applyActiveVisibility);
        call.resolve();
    }

    /**
     * Enables/disables the media sniffer (detects video/audio on pages). When
     * disabled the sniffer no longer records media for any tab and no
     * {mediaDetected, mediaCleared} events are emitted. Turned off when the
     * user is on the dashboard to save battery.
     */
    @PluginMethod
    public void setSnifferEnabled(PluginCall call) {
        snifferEnabled = call.getBoolean("enabled", true);
        runOnUi(call, () -> {
            if (!snifferEnabled) {
                for (Tab tab : tabs.values()) {
                    try {
                        tab.view.evaluateJavascript(
                            "window.__4kSniffer&&window.__4kSniffer.update([]);", null);
                    } catch (Exception ignored) {
                    }
                }
            } else {
                /* A page that finished loading while the sniffer was off has no
                 * button yet, so install the script before pushing the list. */
                Tab tab = getActiveTab();
                if (tab != null) {
                    try {
                        tab.view.evaluateJavascript(snifferJs(), null);
                    } catch (Exception ignored) {
                    }
                }
                pushSniffer(activeTabId);
            }
            call.resolve();
        });
    }

    @PluginMethod
    public void setVisible(PluginCall call) {
        boolean visible = call.getBoolean("visible", true);
        browserVisible = visible;
        runOnUi(call, this::applyActiveVisibility);
        call.resolve();
    }

    @PluginMethod
    public void setWebViewVisibility(PluginCall call) {
        boolean visible = call.getBoolean("visible", true);
        browserVisible = visible;
        runOnUi(call, this::applyActiveVisibility);
        call.resolve();
    }

    @PluginMethod
    public void setUiOverlay(PluginCall call) {
        boolean overlay = call.getBoolean("active", false);
        runOnUi(call, () -> {
            makeBridgeTransparent();
            uiOverlayActive = overlay;
            if (overlay) {
                bringOverlayToFront();
            } else {
                bringPageToFront();
            }
            call.resolve();
        });
    }

    @PluginMethod
    public void setWindowBackground(PluginCall call) {
        String value = call.getString("color", "");
        int color;
        try {
            color = Color.parseColor(value);
        } catch (IllegalArgumentException error) {
            call.reject("Invalid color.");
            return;
        }
        Activity activity = getActivity();
        if (activity == null) {
            call.reject("The app is not in the foreground.");
            return;
        }
        activity.runOnUiThread(() -> {
            activity.getWindow().getDecorView().setBackgroundColor(color);
            call.resolve();
        });
    }

    @PluginMethod
    public void captureScreenshot(PluginCall call) {
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            if (tab == null) {
                call.reject("WebView is not available.");
                return;
            }
            try {
                int width = tab.view.getWidth();
                int height = tab.view.getHeight();
                if (width <= 0) width = dp(boundsWidth);
                if (height <= 0) height = dp(boundsHeight);
                if (width <= 0 || height <= 0) {
                    call.reject("WebView has no size.");
                    return;
                }

                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                bitmap.eraseColor(Color.parseColor("#09090b"));
                tab.view.draw(canvas);

                ByteArrayOutputStream stream = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
                bitmap.recycle();

                String encoded = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP);
                JSObject result = new JSObject();
                result.put("data", encoded);
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Failed to capture screenshot: " + error.getMessage());
            }
        });
    }

    @PluginMethod
    public void applySettings(PluginCall call) {
        JSObject data = call.getData();
        if (data.has("javaScriptEnabled")) javaScriptEnabled = data.optBoolean("javaScriptEnabled", true);
        if (data.has("cookiesMode")) cookiesMode = data.optString("cookiesMode", "all");
        if (data.has("popups")) popupsEnabled = data.optBoolean("popups", true);
        if (data.has("textZoom")) textZoom = clamp(data.optInt("textZoom", 100), 50, 200);
        if (data.has("desktopMode")) desktopMode = data.optBoolean("desktopMode", false);
        if (data.has("safeBrowsing")) safeBrowsingEnabled = data.optBoolean("safeBrowsing", true);
        if (data.has("darkMode")) webDarkMode = data.optBoolean("darkMode", false);
        if (data.has("trackingProtection")) trackingProtectionEnabled = data.optBoolean("trackingProtection", false);
        if (data.has("isAdBlockEnabled")) {
            boolean enabled = data.optBoolean("isAdBlockEnabled", true);
            /* A cached ad never reaches shouldInterceptRequest, so switching
             * blocking on has to drop what the WebViews already stored. */
            if (enabled && !adBlockEnabled) {
                Activity owner = getActivity();
                if (owner != null) {
                    owner.runOnUiThread(() -> {
                        for (Tab tab : tabs.values()) tab.view.clearCache(true);
                    });
                }
            }
            adBlockEnabled = enabled;
            /* The cosmetic styles are already inside live pages, so turning
             * blocking off has to take them away again. */
            if (!enabled) {
                Activity owner = getActivity();
                if (owner != null) {
                    owner.runOnUiThread(() -> {
                        for (Tab tab : tabs.values()) removeCosmeticFiltering(tab.view);
                    });
                }
            }
        }
        if (data.has("isFingerprintBlockEnabled")) fingerprintBlockEnabled = data.optBoolean("isFingerprintBlockEnabled", true);
        if (data.has("doNotTrack")) doNotTrack = data.optBoolean("doNotTrack", true);
        if (data.has("dnsOverHttps")) {
            boolean enabled = data.optBoolean("dnsOverHttps", false);
            if (enabled != dohEnabled) {
                dohEnabled = enabled;
                /* Sockets opened through the old resolver are now wrong. */
                flushDnsCache();
            }
        }
        if (data.has("dohProvider")) {
            String provider = data.optString("dohProvider", "cloudflare");
            String custom = data.optString("dohCustomUrl", dohCustomUrl).trim();
            if (!provider.equals(dohProvider) || !custom.equals(dohCustomUrl)) {
                dohProvider = provider;
                dohCustomUrl = custom;
                /* The cached client is pinned to the old endpoint. */
                flushDnsCache();
            }
        }
        if (data.has("speedLimit")) {
            speedLimitKb = Math.max(0, data.optInt("speedLimit", 0));
            /* A cap changed while files are running applies to them too. */
            for (MultiThreadDownloader running : activeDownloaders.values()) {
                running.setSpeedLimitKb(speedLimitKb);
            }
        }
        if (data.has("zoomControls")) zoomControlsVisible = data.optBoolean("zoomControls", false);
        if (data.has("pinchZoom")) pinchZoomEnabled = data.optBoolean("pinchZoom", true);
        if (data.has("downloadNotifications")) downloadNotifications = data.optBoolean("downloadNotifications", true);
        if (data.has("autoOpenPdf")) autoOpenPdf = data.optBoolean("autoOpenPdf", false);
        if (data.has("autoOpenDownload")) autoOpenDownload = data.optBoolean("autoOpenDownload", false);
        if (data.has("parallelDownloads")) parallelDownloads = data.optBoolean("parallelDownloads", true);
        if (data.has("connectionsPerFile")) connectionsPerFile = MultiThreadDownloader.normalizeConnections(data.optInt("connectionsPerFile", 4));
        if (data.has("askDownloadLocation")) askDownloadLocation = data.optBoolean("askDownloadLocation", false);
        if (data.has("downloadLocation")) downloadLocation = data.optString("downloadLocation", "");
        if (data.has("autoUpdateYtdlp")) autoUpdateYtdlp = data.optBoolean("autoUpdateYtdlp", true);

        persistSettings();
        runOnUi(call, () -> {
            for (Tab tab : tabs.values()) {
                applySettingsTo(tab.view);
                syncFingerprintScript(tab);
            }
        });
        call.resolve();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    @PluginMethod
    public void setWebDarkMode(PluginCall call) {
        webDarkMode = call.getBoolean("enabled", false);
        persistSettings();
        runOnUi(call, () -> {
            for (Tab tab : tabs.values()) {
                applyDarkMode(tab.view);
            }
        });
        call.resolve();
    }

    @PluginMethod
    public void setDarkMode(PluginCall call) {
        webDarkMode = call.getBoolean("enabled", false);
        persistSettings();
        runOnUi(call, () -> {
            for (Tab tab : tabs.values()) {
                applyDarkMode(tab.view);
            }
        });
        call.resolve();
    }

    @PluginMethod
    public void setDesktopMode(PluginCall call) {
        boolean enabled = call.getBoolean("enabled", true);
        desktopMode = enabled;
        persistSettings();
        runOnUi(call, () -> {
            for (Tab tab : tabs.values()) {
                applySettingsTo(tab.view);
            }
        });
        call.resolve();
    }

    private String readingHelperScript() {
        if (readingHelperScript == null) readingHelperScript = assetScript("4k-reading.js");
        return readingHelperScript;
    }

    @PluginMethod
    public void toggleReadingMode(PluginCall call) {
        boolean enabled = call.getBoolean("enabled", true);
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            if (tab == null) {
                JSObject result = new JSObject();
                result.put("applied", false);
                call.resolve(result);
                return;
            }
            String helper = readingHelperScript();
            if (helper.isEmpty()) {
                JSObject result = new JSObject();
                result.put("applied", false);
                call.resolve(result);
                return;
            }
            String js = "(function(){try{" + helper + "\nif(!window.__4kReader){return false;}return window.__4kReader."
                + (enabled ? "enable" : "disable") + "();}catch(e){return false;}})();";
            tab.view.evaluateJavascript(js, value -> {
                JSObject result = new JSObject();
                result.put("applied", "true".equals(value));
                call.resolve(result);
            });
        });
    }

    @PluginMethod
    public void getReadingMode(PluginCall call) {
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            if (tab == null) {
                JSObject result = new JSObject();
                result.put("enabled", false);
                call.resolve(result);
                return;
            }
            tab.view.evaluateJavascript(
                "(function(){try{return !!(window.__4kReader&&window.__4kReader.active());}catch(e){return false;}})();",
                value -> {
                    JSObject result = new JSObject();
                    result.put("enabled", "true".equals(value));
                    call.resolve(result);
                }
            );
        });
    }

    @PluginMethod
    public void fetchUrl(PluginCall call) {
        String url = call.getString("url");
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            call.reject("A valid http(s) URL is required.");
            return;
        }
        getBridge().execute(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setConnectTimeout(3000);
                connection.setReadTimeout(3000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", DESKTOP_USER_AGENT);
                connection.setRequestProperty("Accept", "application/json, text/javascript, */*");
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) {
                    call.reject("HTTP " + code);
                    return;
                }
                InputStream in = connection.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                in.close();
                String body = out.toString("UTF-8");
                JSObject result = new JSObject();
                result.put("body", body);
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Request failed: " + error.getMessage());
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    @PluginMethod
    public void getNavigationState(PluginCall call) {
        runOnUi(call, () -> {
            Tab tab = getActiveTab();
            JSObject result = new JSObject();
            result.put("canGoBack", canGoBack(tab));
            result.put("canGoForward", tab != null && tab.view.canGoForward());
            result.put("url", tab == null ? "" : (tab.url == null ? "" : tab.url));
            call.resolve(result);
        });
    }

    @PluginMethod
    public void clearBrowsingData(PluginCall call) {
        boolean cookies = call.getBoolean("cookies", true);
        boolean cache = call.getBoolean("cache", true);
        boolean clearHistory = call.getBoolean("history", true);
        boolean downloads = call.getBoolean("downloads", false);
        if (cookies) clearCookiesAndStorage();
        runOnUi(call, () -> {
            for (Tab tab : tabs.values()) {
                if (cache) tab.view.clearCache(true);
                if (clearHistory) tab.view.clearHistory();
            }
            if (downloads) appData().edit().remove("downloads").apply();
            call.resolve();
        });
    }

    @PluginMethod
    public void clearCookies(PluginCall call) {
        clearCookiesAndStorage();
        call.resolve();
    }

    private void clearCookiesAndStorage() {
        try {
            CookieManager cookies = CookieManager.getInstance();
            cookies.removeAllCookies(null);
            cookies.flush();
            WebStorage.getInstance().deleteAllData();
        } catch (Exception ignored) {
        }
    }

    /** Must run on the UI thread: drops the HTTP cache of every open tab. */
    private void clearAllTabCaches() {
        Activity owner = getActivity();
        if (owner == null) return;
        owner.runOnUiThread(() -> {
            for (Tab tab : tabs.values()) tab.view.clearCache(true);
        });
    }

    @PluginMethod
    public void clearCache(PluginCall call) {
        runOnUi(call, () -> {
            for (Tab tab : tabs.values()) {
                tab.view.clearCache(true);
            }
        });
        call.resolve();
    }

    @PluginMethod
    public void storageGetAll(PluginCall call) {
        JSObject result = new JSObject();
        try {
            for (Map.Entry<String, ?> entry : appData().getAll().entrySet()) {
                Object value = entry.getValue();
                if (value instanceof String) {
                    result.put(entry.getKey(), (String) value);
                }
            }
        } catch (Exception ignored) {
        }
        call.resolve(result);
    }

    @PluginMethod
    public void storageSet(PluginCall call) {
        String key = call.getString("key");
        String value = call.getString("value");
        if (key == null || value == null) {
            call.reject("key and value are required.");
            return;
        }
        appData().edit().putString(key, value).apply();
        call.resolve();
    }

    @PluginMethod
    public void storageRemove(PluginCall call) {
        String key = call.getString("key");
        if (key == null) {
            call.reject("key is required.");
            return;
        }
        appData().edit().remove(key).apply();
        call.resolve();
    }

    @PluginMethod
    public void getAppInfo(PluginCall call) {
        JSObject result = new JSObject();
        Context context = getContext();
        result.put("packageName", context.getPackageName());
        result.put("androidVersion", Build.VERSION.RELEASE);
        result.put("androidSdk", Build.VERSION.SDK_INT);
        result.put("deviceModel", (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER) + " " + (Build.MODEL == null ? "" : Build.MODEL));
        try {
            PackageManager manager = context.getPackageManager();
            PackageInfo info = manager.getPackageInfo(context.getPackageName(), 0);
            result.put("versionName", info.versionName == null ? "" : info.versionName);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result.put("versionCode", info.getLongVersionCode());
            } else {
                result.put("versionCode", info.versionCode);
            }
        } catch (Exception ignored) {
            result.put("versionName", "");
            result.put("versionCode", 0);
        }
        try {
            ApplicationInfo appInfo = context.getApplicationInfo();
            result.put("debug", (appInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        } catch (Exception ignored) {
            result.put("debug", false);
        }
        String webViewVersion = "";
        try {
            PackageInfo webViewInfo = WebViewCompat.getCurrentWebViewPackage(context);
            if (webViewInfo != null && webViewInfo.versionName != null) {
                webViewVersion = webViewInfo.versionName;
            }
        } catch (Exception ignored) {
        }
        result.put("webViewVersion", webViewVersion);
        call.resolve(result);
    }

    private JSONArray readDownloadRecords() {
        synchronized (downloadRecordLock) {
            try {
                String raw = appData().getString("downloads", "[]");
                return new JSONArray(raw == null ? "[]" : raw);
            } catch (Exception error) {
                return new JSONArray();
            }
        }
    }

    private void writeDownloadRecords(JSONArray records) {
        synchronized (downloadRecordLock) {
            while (records.length() > 100) {
                records.remove(0);
            }
            appData().edit().putString("downloads", records.toString()).apply();
        }
    }

    private void addDownloadRecord(JSONObject record) {
        synchronized (downloadRecordLock) {
            JSONArray records = readDownloadRecords();
            records.put(record);
            writeDownloadRecords(records);
        }
    }

    private void markStaleDownloads() {
        synchronized (downloadRecordLock) {
            JSONArray records = readDownloadRecords();
            boolean changed = false;
            for (int i = 0; i < records.length(); i++) {
                JSONObject record = records.optJSONObject(i);
                if (record == null || !record.optBoolean("custom", false)) continue;
                String status = record.optString("status", "");
                if ("running".equals(status) || "pending".equals(status) || "paused".equals(status)) {
                    try {
                        record.put("status", "failed");
                        changed = true;
                    } catch (Exception ignored) {
                    }
                }
            }
            if (changed) writeDownloadRecords(records);
        }
    }

    /**
     * Turns transfers that a process death interrupted back into paused rows
     * with their saved byte counts. Nothing is restarted here: the list offers
     * Resume, which continues from the offsets the engine wrote to disk.
     */
    private void restorePausedDownloads() {
        JSONArray states = MultiThreadDownloader.readStates(downloadStateFile);
        if (states.length() == 0) return;
        synchronized (downloadRecordLock) {
            JSONArray records = readDownloadRecords();
            boolean changed = false;
            for (int i = 0; i < states.length(); i++) {
                JSONObject state = states.optJSONObject(i);
                if (state == null) continue;
                long id = state.optLong("id", -1);
                String path = state.optString("file", "");
                File file = path.isEmpty() ? null : new File(path);
                if (id < 0 || file == null || !file.exists() || file.length() <= 0) continue;
                long total = state.optLong("totalBytes", 0);
                long bytes = MultiThreadDownloader.savedBytes(state);
                JSONObject record = null;
                for (int j = 0; j < records.length(); j++) {
                    JSONObject entry = records.optJSONObject(j);
                    if (entry != null && entry.optLong("id", -1) == id) {
                        record = entry;
                        break;
                    }
                }
                try {
                    if (record == null) {
                        if (bytes <= 0) continue;
                        record = new JSONObject();
                        record.put("id", id);
                        record.put("filename", file.getName());
                        record.put("url", state.optString("url", ""));
                        record.put("mime", "");
                        record.put("timestamp", System.currentTimeMillis());
                        record.put("tabId", -1);
                        record.put("custom", true);
                        record.put("uri", Uri.fromFile(file).toString());
                        records.put(record);
                    }
                    record.put("connections", state.optInt("connections", connectionsPerFile));
                    record.put("status", "paused");
                    record.put("bytes", bytes);
                    record.put("totalBytes", total > 0 ? total : bytes);
                    changed = true;
                } catch (Exception ignored) {
                }
            }
            if (changed) writeDownloadRecords(records);
        }
    }

    private JSONObject findDownloadRecord(long id) {
        JSONArray records = readDownloadRecords();
        for (int i = records.length() - 1; i >= 0; i--) {
            JSONObject record = records.optJSONObject(i);
            if (record != null && record.optLong("id", -1) == id) return record;
        }
        return null;
    }

    /** True when the record's file or SAF document still exists. */
    private boolean uriExists(String value) {
        if (value == null || value.isEmpty()) return false;
        try {
            Uri uri = Uri.parse(value);
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                String path = uri.getPath();
                return path != null && new File(path).exists();
            }
            Cursor cursor = getContext()
                .getContentResolver()
                .query(uri, new String[] { OpenableColumns.SIZE }, null, null, null);
            if (cursor == null) return false;
            try {
                return cursor.moveToFirst();
            } finally {
                cursor.close();
            }
        } catch (Exception error) {
            return false;
        }
    }

    private void updateCustomRecord(long id, String status, long bytes, long total) {
        updateCustomRecord(id, status, bytes, total, null);
    }

    private void updateCustomRecord(long id, String status, long bytes, long total, File file) {
        updateCustomRecord(id, status, bytes, total, file, null);
    }

    /* `file` is the finished output when the job picked its own name (yt-dlp),
     * so the row can show and open what was actually written. `error` is yt-dlp's
     * stderr text, kept on the record for the row's "View error". */
    private void updateCustomRecord(long id, String status, long bytes, long total, File file, String error) {
        synchronized (downloadRecordLock) {
            JSONArray records = readDownloadRecords();
            for (int i = 0; i < records.length(); i++) {
                JSONObject record = records.optJSONObject(i);
                if (record == null || record.optLong("id", -1) != id) continue;
                try {
                    record.put("status", status);
                    record.put("bytes", bytes);
                    record.put("totalBytes", total);
                    if (file != null) {
                        record.put("filename", file.getName());
                        record.put("uri", Uri.fromFile(file).toString());
                    }
                    if (error != null) record.put("error", error);
                } catch (Exception ignored) {
                }
            }
            writeDownloadRecords(records);
        }
    }

    private void registerCreateDocumentLauncher() {
        if (getActivity() == null) return;
        try {
            createDocumentLauncher = getActivity().registerForActivityResult(
                new ActivityResultContracts.CreateDocument("*/*"),
                uri -> {
                    PendingDownload pending = pendingDownload;
                    pendingDownload = null;
                    if (uri == null || pending == null) return;
                    try {
                        getContext().getContentResolver().takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        );
                    } catch (Exception ignored) {
                    }
                    startCustomDownload(uri, pending.filename, pending.url, pending.userAgent, pending.mime, pending.tabId);
                }
            );
        } catch (Exception ignored) {
            createDocumentLauncher = null;
        }
    }

    private void registerDownloadWatcher() {
        downloadReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id < 0) return;
                handleManagerDownloadComplete(id);
            }
        };
        try {
            IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            if (Build.VERSION.SDK_INT >= 33) {
                getContext().registerReceiver(downloadReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                getContext().registerReceiver(downloadReceiver, filter);
            }
        } catch (Exception ignored) {
        }
    }

    private void handleManagerDownloadComplete(long id) {
        JSONObject record = findDownloadRecord(id);
        if (record == null) return;
        String filename = record.optString("filename", "Download");
        String mime = record.optString("mime", "");
        boolean isPdf = isPdf(filename, mime);
        if (autoOpenDownload || (autoOpenPdf && isPdf)) {
            openManagerDownload(id);
        }
        if (downloadNotifications) toast("Downloaded " + filename);
        JSObject data = new JSObject();
        data.put("id", id);
        data.put("filename", filename);
        data.put("tabId", record.optInt("tabId", -1));
        notifyListeners("downloadFinished", data);
    }

    private static boolean isPdf(String filename, String mime) {
        String lowerName = filename == null ? "" : filename.toLowerCase();
        String lowerMime = mime == null ? "" : mime.toLowerCase();
        return lowerMime.contains("pdf") || lowerName.endsWith(".pdf");
    }

    private boolean startViewIntent(Uri uri, String mime) {
        try {
            if (uri == null) return false;
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                File file = new File(uri.getPath());
                uri = FileProvider.getUriForFile(
                    getContext(),
                    getContext().getPackageName() + ".fileprovider",
                    file
                );
            }
            /* Downloads often arrive as application/octet-stream, which no
             * installer accepts; fall back to the extension's real type so an
             * apk opens the package installer. */
            if (mime == null || mime.isEmpty() || "application/octet-stream".equalsIgnoreCase(mime)) {
                mime = mimeForName(uri.getLastPathSegment());
            }
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            /* The user picks the app: a downloaded video often has more than one
             * player installed and Android's default is rarely the wanted one. */
            Intent chooser = Intent.createChooser(intent, "Open with");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getContext().startActivity(chooser);
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private boolean openManagerDownload(long id) {
        DownloadManager manager = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) return false;
        Cursor cursor = null;
        try {
            cursor = manager.query(new DownloadManager.Query().setFilterById(id));
            if (cursor == null || !cursor.moveToFirst()) return false;
            int statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
            int uriIndex = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
            int mimeIndex = cursor.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE);
            int status = statusIndex >= 0 ? cursor.getInt(statusIndex) : -1;
            if (status != DownloadManager.STATUS_SUCCESSFUL) return false;
            String localUri = uriIndex >= 0 ? cursor.getString(uriIndex) : null;
            if (localUri == null || localUri.isEmpty()) return false;
            String mime = mimeIndex >= 0 ? cursor.getString(mimeIndex) : null;
            return startViewIntent(Uri.parse(localUri), mime);
        } catch (Exception error) {
            return false;
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private void enqueueDownload(String url, String userAgent, String contentDisposition, String mimeType, int sourceTabId) {
        try {
            String filename = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType);
            /* googlevideo links carry no file name, and URLUtil answers the bare
             * word "unknown" for them: give the file a usable name instead. */
            if (filename == null || filename.isEmpty() || "unknown".equalsIgnoreCase(filename)) {
                filename = "video-" + System.currentTimeMillis() + "." + extensionFor(mimeType);
            }
            String mime = mimeType == null ? "" : mimeType;

            if (askDownloadLocation && createDocumentLauncher != null && pendingDownload == null) {
                pendingDownload = new PendingDownload(url, userAgent, filename, mime, sourceTabId);
                try {
                    createDocumentLauncher.launch(filename);
                    return;
                } catch (Exception ignored) {
                    pendingDownload = null;
                }
            }

            if (!downloadLocation.isEmpty()) {
                Uri target = createTreeDocument(Uri.parse(downloadLocation), filename, mime);
                if (target != null) {
                    startCustomDownload(target, filename, url, userAgent, mime, sourceTabId);
                    return;
                }
                toast("Could not save to the selected folder. Using app downloads.");
            }

            startNativeDownload(url, filename, mime, userAgent, sourceTabId);
        } catch (Exception error) {
            toast("Could not start the download.");
        }
    }

    /**
     * Asks the app before a link tap turns into a download. Called from the
     * WebView's UI thread for link taps and from the download listener; the size
     * probe always runs on {@link #probeExecutor}, never on the UI thread.
     */
    private void promptDownload(
        String url,
        String userAgent,
        String contentDisposition,
        String mime,
        long sizeHint,
        int sourceTabId
    ) {
        if (url == null || url.isEmpty()) return;
        String filename = safeFilename(
            android.webkit.URLUtil.guessFileName(url, contentDisposition, mime)
        );
        String resolvedMime = mime == null ? "" : mime;
        if (resolvedMime.isEmpty() || "application/octet-stream".equalsIgnoreCase(resolvedMime)) {
            resolvedMime = mimeForName(filename);
        }
        final String finalName = filename;
        final String finalMime = resolvedMime;
        final String agent = userAgent == null ? "" : userAgent;
        if (sizeHint > 0) {
            emitDownloadPrompt(url, finalName, finalMime, agent, sizeHint, sourceTabId);
            return;
        }
        ExecutorService executor = probeExecutor;
        if (executor == null) {
            emitDownloadPrompt(url, finalName, finalMime, agent, 0L, sourceTabId);
            return;
        }
        try {
            executor.execute(() ->
                emitDownloadPrompt(url, finalName, finalMime, agent, probeSize(url), sourceTabId)
            );
        } catch (Exception error) {
            /* The executor can be shutting down while a page is still live. */
            emitDownloadPrompt(url, finalName, finalMime, agent, 0L, sourceTabId);
        }
    }

    private void emitDownloadPrompt(
        String url,
        String filename,
        String mime,
        String userAgent,
        long size,
        int tabId
    ) {
        Activity activity = getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            JSObject data = new JSObject();
            data.put("url", url);
            data.put("filename", filename);
            data.put("mime", mime);
            data.put("userAgent", userAgent);
            data.put("size", size);
            data.put("tabId", tabId);
            notifyListeners("showDownloadPrompt", data);
        });
    }

    /** HEAD probe for the prompt's size line. Short timeouts: a slow server must
     * not delay the sheet, the size is simply shown as unknown. */
    private static long probeSize(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(6000);
            connection.setRequestMethod("HEAD");
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "*/*");
            int code = connection.getResponseCode();
            if (code >= 200 && code < 400) {
                String header = connection.getHeaderField("Content-Length");
                if (header != null) {
                    try {
                        long length = Long.parseLong(header.trim());
                        if (length > 0) return length;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (connection != null) connection.disconnect();
        }
        return 0L;
    }

    /* The extension a name should carry when the URL has none of its own. */
    private static String extensionFor(String mime) {
        String type = mime == null ? "" : mime.toLowerCase(Locale.US);
        if (type.contains("webm")) return "webm";
        if (type.contains("mp4") || type.contains("m4v")) return "mp4";
        if (type.contains("mpeg") || type.contains("mp3")) return "mp3";
        if (type.contains("m4a") || type.contains("aac")) return "m4a";
        if (type.contains("ogg") || type.contains("opus")) return "ogg";
        if (type.startsWith("audio/")) return "m4a";
        if (type.startsWith("video/")) return "mp4";
        return "bin";
    }

    /** Keeps a prompt filename harmless: no path separators, quotes or newlines. */
    private static String safeFilename(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty()) return "download";
        value = value.replace('\\', '_').replace('/', '_').replace('"', '_').replace('=', '_');
        value = value.replace('\n', '_').replace('\r', '_');
        if (value.length() > 120) {
            int dot = value.lastIndexOf('.');
            String ext = dot > 0 && value.length() - dot <= 8 ? value.substring(dot) : "";
            value = value.substring(0, 120 - ext.length()) + ext;
        }
        return value;
    }

    private static String mimeForName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.US);
        int dot = lower.lastIndexOf('.');
        if (dot < 0) return "application/octet-stream";
        switch (lower.substring(dot + 1)) {
            case "apk": return "application/vnd.android.package-archive";
            case "zip": return "application/zip";
            case "rar": return "application/x-rar-compressed";
            case "7z": return "application/x-7z-compressed";
            case "pdf": return "application/pdf";
            case "epub": return "application/epub+zip";
            case "mp3": return "audio/mpeg";
            case "m4a": return "audio/mp4";
            case "mp4": return "video/mp4";
            case "mkv": return "video/x-matroska";
            case "webm": return "video/webm";
            case "jpg":
            case "jpeg": return "image/jpeg";
            case "png": return "image/png";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            default: return "application/octet-stream";
        }
    }

    private static final long HLS_PROGRESS_INTERVAL_MS = 600;

    private void startHlsDownload(String url, String requestedName, int sourceTabId) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            toast("Only http(s) streams can be merged.");
            return;
        }
        File dir = MainActivity.downloadFolder(getContext());
        if (!dir.exists() && !dir.mkdirs()) {
            toast("Could not create the download folder.");
            return;
        }
        String filename = requestedName == null ? "" : requestedName.trim();
        if (filename.isEmpty()) {
            filename = android.webkit.URLUtil.guessFileName(url, null, "video/mp4");
            /* guessFileName answers "unknown" for a URL with no usable last
             * segment (blob: sources, googlevideo query URLs), and a file named
             * "unknown.mp4" is the bug this replaces. */
            if (filename == null || filename.isEmpty() || "unknown".equalsIgnoreCase(filename)) {
                filename = "video-" + System.currentTimeMillis() + ".mp4";
            }
        }
        if (!filename.toLowerCase().endsWith(".mp4")) {
            int dot = filename.lastIndexOf('.');
            filename = (dot > 0 ? filename.substring(0, dot) : filename) + ".mp4";
        }
        File target = uniqueDownloadFile(dir, filename);
        final String name = target.getName();
        final long id = System.currentTimeMillis() * 1000L + (long) (Math.random() * 1000);

        try {
            JSONObject record = new JSONObject();
            record.put("id", id);
            record.put("filename", name);
            record.put("url", url);
            record.put("mime", "video/mp4");
            record.put("timestamp", System.currentTimeMillis());
            record.put("tabId", sourceTabId);
            record.put("custom", true);
            record.put("status", "running");
            record.put("bytes", 0);
            record.put("totalBytes", 0);
            record.put("connections", 1);
            record.put("uri", Uri.fromFile(target).toString());
            addDownloadRecord(record);
        } catch (Exception error) {
            toast("Could not start the HLS download.");
            return;
        }

        JSObject started = new JSObject();
        started.put("id", id);
        started.put("filename", name);
        started.put("url", url);
        started.put("tabId", sourceTabId);
        notifyListeners("downloadStarted", started);
        toast("Merging HLS into MP4…");

        /* No forced transmux: Transformer copies the stream when the codecs fit
         * the MP4 muxer (the normal HLS case) and only re-encodes exotic ones. */
        EditedMediaItem item = new EditedMediaItem.Builder(MediaItem.fromUri(url)).build();
        Composition composition = new Composition.Builder(new EditedMediaItemSequence(item)).build();

        final Handler handler = new Handler(Looper.getMainLooper());
        final ProgressHolder holder = new ProgressHolder();
        final Transformer[] running = new Transformer[1];

        /* 1.4.1 has no progress callback, so the exported percentage is polled. */
        Runnable poll = new Runnable() {
            @Override
            public void run() {
                Transformer transformer = running[0];
                if (transformer == null) return;
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    JSObject data = new JSObject();
                    data.put("id", id);
                    data.put("progress", holder.progress / 100f);
                    notifyListeners("hlsDownloadProgress", data);
                }
                handler.postDelayed(this, HLS_PROGRESS_INTERVAL_MS);
            }
        };

        Transformer transformer = new Transformer.Builder(getContext())
            .addListener(new Transformer.Listener() {
                @Override
                public void onCompleted(Composition composition, ExportResult result) {
                    handler.removeCallbacks(poll);
                    long size = result != null && result.fileSizeBytes > 0 ? result.fileSizeBytes : target.length();
                    updateCustomRecord(id, "successful", size, size, null);
                    notifyDownloadProgress(id, size, size, "successful");
                    JSObject finished = new JSObject();
                    finished.put("id", id);
                    finished.put("tabId", sourceTabId);
                    notifyListeners("downloadFinished", finished);
                    if (downloadNotifications) toast("Downloaded " + name);
                }

                @Override
                public void onError(Composition composition, ExportResult result, ExportException error) {
                    handler.removeCallbacks(poll);
                    try {
                        target.delete();
                    } catch (Exception ignored) {
                    }
                    updateCustomRecord(id, "failed", 0, 0, null);
                    notifyDownloadProgress(id, 0, 0, "failed");
                    String detail = error == null || error.getMessage() == null ? "unknown error" : error.getMessage();
                    toast("HLS merge failed: " + detail);
                }
            })
            .build();

        running[0] = transformer;
        handler.post(poll);
        transformer.start(composition, target.getAbsolutePath());
    }

    /* Sites whose media only exists inside their own player; the same list the
     * sniffer offers as a page row. */
    private static final Pattern YTDLP_HOST_PATTERN = Pattern.compile(
        "(^|\\.)(youtube\\.com|youtu\\.be|twitter\\.com|x\\.com|instagram\\.com|tiktok\\.com)$"
    );

    private static boolean isYtdlpPage(String url) {
        String host = url == null ? null : Uri.parse(url).getHost();
        return host != null && YTDLP_HOST_PATTERN.matcher(host.toLowerCase(Locale.US)).find();
    }

    /** Unpacks the bundled python and ffmpeg once; safe from any thread. */
    private synchronized void ensureYtdlp() throws Exception {
        if (ytdlpReady) return;
        YoutubeDL.getInstance().init(getContext());
        FFmpeg.getInstance().init(getContext());
        ytdlpReady = true;
    }

    /**
     * Downloads the latest stable yt-dlp. updateYoutubeDL() writes to the same
     * files-dir path the next execute() uses, so it applies at once. Blocking,
     * so only the yt-dlp thread calls it.
     */
    private YoutubeDL.UpdateStatus updateYtdlpCore() throws Exception {
        ensureYtdlp();
        return YoutubeDL.getInstance().updateYoutubeDL(getContext(), YoutubeDL.UpdateChannel._STABLE);
    }

    @PluginMethod
    public void updateYtdlp(PluginCall call) {
        ExecutorService executor = ytdlpExecutor;
        if (executor == null) {
            call.reject("The downloader is not ready yet.");
            return;
        }
        executor.execute(() -> {
            try {
                YoutubeDL.UpdateStatus status = updateYtdlpCore();
                JSObject result = new JSObject();
                result.put("status", status == YoutubeDL.UpdateStatus.DONE ? "updated" : "already_up_to_date");
                call.resolve(result);
            } catch (Exception error) {
                /* Offline or rate-limited: the installed binary still works, but
                 * the reason has to reach logcat and the user. */
                Log.e(TAG, "yt-dlp update failed", error);
                call.reject("Update failed. The bundled yt-dlp may be outdated and blocked by YouTube.");
            }
        });
    }

    /**
     * Compares the extractor compiled into this APK with the newest GitHub
     * release. Sites change their APIs constantly, so an outdated extractor is
     * the usual reason a page that worked last week stops extracting.
     */
    @PluginMethod
    public void checkNewPipeUpdate(PluginCall call) {
        ExecutorService executor = ytdlpExecutor;
        if (executor == null) {
            call.reject("The downloader is not ready yet.");
            return;
        }
        executor.execute(() -> {
            try {
                Request request = new Request.Builder()
                    .url("https://api.github.com/repos/TeamNewPipe/NewPipeExtractor/releases/latest")
                    .header("Accept", "application/vnd.github+json")
                    .build();
                String tag;
                try (Response response = proxyClient.newCall(request).execute()) {
                    ResponseBody body = response.body();
                    if (!response.isSuccessful() || body == null) {
                        call.reject("GitHub answered " + response.code() + ".");
                        return;
                    }
                    tag = new JSONObject(body.string()).optString("tag_name", "");
                }
                Log.d(TAG, "NewPipe update check: local " + NewPipeDownloader.VERSION + " remote " + tag);
                JSObject result = new JSObject();
                result.put("currentVersion", NewPipeDownloader.VERSION);
                result.put("latestVersion", tag);
                result.put("updateAvailable", isNewerVersion(tag, NewPipeDownloader.VERSION));
                call.resolve(result);
            } catch (Exception error) {
                Log.e(TAG, "NewPipe update check failed", error);
                call.reject("Could not reach GitHub. Check your connection.");
            }
        });
    }

    /* "v0.27.10" is newer than "v0.27.1": the numbers are compared, not the text. */
    private static boolean isNewerVersion(String remote, String local) {
        String[] remoteParts = remote.replaceAll("^[vV]", "").split("\\.");
        String[] localParts = local.replaceAll("^[vV]", "").split("\\.");
        int length = Math.max(remoteParts.length, localParts.length);
        for (int i = 0; i < length; i++) {
            int newer = numberAt(remoteParts, i);
            int current = numberAt(localParts, i);
            if (newer != current) return newer > current;
        }
        return false;
    }

    private static int numberAt(String[] parts, int index) {
        if (index >= parts.length) return 0;
        try {
            return Integer.parseInt(parts[index].trim());
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    /**
     * Downloads a page with yt-dlp. Sites like YouTube, X, Instagram and TikTok
     * build their media inside their own player, so there is no stream URL to
     * sniff: yt-dlp picks the best video+audio pair and ffmpeg merges them.
     */
    private long startYtdlpDownload(String url, int sourceTabId, String title, String formatId,
                                    String customName) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            toast("Only http(s) pages can be downloaded.");
            return -1L;
        }
        ExecutorService executor = ytdlpExecutor;
        if (executor == null) {
            toast("The downloader is not ready yet.");
            return -1L;
        }
        /* No format chosen: the in-page picker is the only chooser now, so a
         * plain Download takes the best video+audio pair yt-dlp can merge. */
        final String format = formatId == null || formatId.trim().isEmpty()
            ? "bestvideo+bestaudio/best" : formatId;
        /* A NewPipe pick is already a finished stream URL: no extraction and no
         * merge, the multi-thread downloader fetches it as it is. */
        JSONObject pick = NewPipeDownloader.pick(url, formatId);
        if (pick != null) {
            String name = customName != null && !customName.trim().isEmpty() ? customName : title;
            String clean = cleanFileName(name);
            if (clean.isEmpty()) clean = "video";
            /* A video-only pick is half a video: pair it with the page's audio
             * and mux both, otherwise the saved file is silent. */
            if (!pick.optBoolean("audio", true)) {
                return startMuxedDownload(url, pick, clean, sourceTabId);
            }
            return startNativeDownload(pick.optString("url", ""),
                clean + "." + pick.optString("ext", "mp4"),
                pick.optString("mime", ""), "", sourceTabId);
        }
        File dir = MainActivity.downloadFolder(getContext());
        if (!dir.exists() && !dir.mkdirs()) {
            toast("Could not create the download folder.");
            return -1L;
        }
        String host = Uri.parse(url).getHost();
        if (host == null || host.isEmpty()) host = "Video";
        if (host.startsWith("www.")) host = host.substring(4);
        /* The page title is what the user recognises in the list; the host is
         * only the fallback when the page had none. A name typed in the picker
         * wins, so the record shows the same name the run writes to disk. */
        final String label = customName != null && !customName.trim().isEmpty()
            ? safeYtdlpName(customName)
            : (title == null || title.isEmpty() ? host + " video" : title);
        final File folder = dir;
        final long id = System.currentTimeMillis() * 1000L + (long) (Math.random() * 1000);
        /* yt-dlp names the file after the video title, which is only known once
         * it starts, so the row adopts the file the run produced. */
        final long startedAt = System.currentTimeMillis() - 2000L;

        try {
            JSONObject record = new JSONObject();
            record.put("id", id);
            record.put("filename", label);
            record.put("url", url);
            record.put("mime", "video/mp4");
            /* yt-dlp runs one child process, so its row offers Cancel, not Pause. */
            record.put("engine", "ytdlp");
            record.put("timestamp", System.currentTimeMillis());
            record.put("tabId", sourceTabId);
            record.put("custom", true);
            record.put("status", "running");
            record.put("bytes", 0);
            record.put("totalBytes", 0);
            record.put("connections", 1);
            addDownloadRecord(record);
        } catch (Exception error) {
            toast("Could not start the yt-dlp download.");
            return -1L;
        }

        JSObject started = new JSObject();
        started.put("id", id);
        started.put("filename", label);
        started.put("url", url);
        started.put("tabId", sourceTabId);
        notifyListeners("downloadStarted", started);
        toast("Downloading with yt-dlp…");

        executor.execute(() -> {
            File output;
            /* yt-dlp writes into a folder of its own, so a failed run is deleted
             * whole instead of guessing which file in the download folder it
             * left behind. */
            File job = new File(folder, ".ytdlp-" + id);
            if (!job.isDirectory() && !job.mkdirs()) {
                ytdlpFailed(id, "Could not create the download folder.");
                return;
            }
            try {
                ensureYtdlp();
                YoutubeDLRequest request = new YoutubeDLRequest(url);
                request.addOption("-f", ytdlpFormatSelector(format));
                File cookies = youtubeCookiesFile();
                if (cookies != null) request.addOption("--cookies", cookies.getAbsolutePath());
                request.addOption("-o", new File(job, safeYtdlpName(customName) + ".%(ext)s").getAbsolutePath());
                /* One tap on a watch page must not queue its whole playlist. */
                request.addOption("--no-playlist");
                addYtdlpWorkarounds(request);
                /* --print implies --quiet and --simulate: --no-simulate keeps the
                 * download and --progress keeps the percentage lines the row needs. */
                request.addOption("--no-simulate");
                request.addOption("--progress");
                request.addOption("--print", "after_move:filepath");
                YoutubeDLResponse response = YoutubeDL.getInstance().execute(request, "4k-" + id, new Function3<Float, Long, String, Unit>() {
                    private int lastPercent = -1;

                    @Override
                    public Unit invoke(Float progress, Long etaSeconds, String line) {
                        int percent = progress == null ? 0 : Math.round(progress);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            notifyYtdlpProgress(id, percent, etaSeconds == null ? 0L : etaSeconds);
                        }
                        return Unit.INSTANCE;
                    }
                });
                /* A toast vanishes, and yt-dlp explains a failure on stderr;
                 * both streams go to logcat so a silent failure is diagnosable. */
                Log.d(TAG, "yt-dlp exit " + response.getExitCode() + " " + url
                    + "\n" + response.getOut() + "\n" + response.getErr());
                /* A non-zero exit means nothing usable was written: whatever the
                 * run left is an error page or a broken fragment, never the
                 * video, so it is deleted instead of being listed as a download. */
                if (response.getExitCode() != 0) {
                    deleteTree(job);
                    ytdlpFailed(id, response.getErr());
                    return;
                }
                output = printedDownloadFile(response.getOut());
                if (output == null) output = newestDownloadFile(job, startedAt);
            } catch (YoutubeDLException error) {
                /* The library puts yt-dlp's stderr into the exception message,
                 * so this is the text that says why the site refused. */
                Log.e(TAG, "yt-dlp failed: " + url, error);
                deleteTree(job);
                ytdlpFailed(id, error.getMessage());
                return;
            } catch (Exception error) {
                Log.e(TAG, "yt-dlp failed: " + url, error);
                deleteTree(job);
                ytdlpFailed(id, error.getMessage());
                return;
            }
            if (output == null) {
                deleteTree(job);
                ytdlpFailed(id, "yt-dlp finished but wrote no file.");
                return;
            }
            /* The finished file belongs in the download folder, not in the
             * hidden work folder; a failed rename keeps it where it is. */
            File moved = uniqueDownloadFile(folder, output.getName());
            if (output.renameTo(moved)) {
                deleteTree(job);
                output = moved;
            }
            long size = output.length();
            updateCustomRecord(id, "successful", size, size, output);
            notifyDownloadProgress(id, size, size, "successful");
            JSObject finished = new JSObject();
            finished.put("id", id);
            finished.put("tabId", sourceTabId);
            notifyListeners("downloadFinished", finished);
            if (downloadNotifications) toast("Downloaded " + output.getName());
        });
        return id;
    }

    /** One line per format; tabs keep "audio only" and "1920x1080" parseable. */
    private static final String YTDLP_FORMAT_TEMPLATE =
        "%(format_id)s\t%(ext)s\t%(resolution)s\t%(filesize,filesize_approx)s\t%(vcodec)s\t%(acodec)s\t%(abr)s";

    /* Format ids the last probe reported as audio-only (140, 251, ...). Merging
     * one with +bestaudio asks yt-dlp for two audio tracks. */
    private static final Set<String> YTDLP_AUDIO_ONLY =
        Collections.synchronizedSet(new LinkedHashSet<String>());

    /* An audio-only pick is already a complete file; a video-only one needs the
     * best audio merged in, and "/<id>" keeps a plain format working when it has
     * a soundtrack of its own. */
    private static String ytdlpFormatSelector(String formatId) {
        if (formatId.indexOf('+') >= 0 || formatId.indexOf('/') >= 0) return formatId;
        if (YTDLP_AUDIO_ONLY.contains(formatId)) return formatId;
        return formatId + "+bestaudio/" + formatId;
    }

    /* Presets from the page sheet. Each carries a '+' or '/', so
     * ytdlpFormatSelector() hands it to yt-dlp unchanged. */
    private static String ytdlpQualitySelector(String quality) {
        if ("1080".equals(quality)) return "bestvideo[height<=1080]+bestaudio/best[height<=1080]";
        if ("audio".equals(quality)) return "bestaudio/best";
        return "bestvideo+bestaudio/best";
    }

    /* The name the sheet asked for, with the characters no filesystem accepts
     * replaced. An empty pick keeps yt-dlp's own %(title)s template. */
    private static String safeYtdlpName(String name) {
        String clean = cleanFileName(name);
        if (clean.isEmpty()) return "%(title)s";
        /* A bare % is read as an output-template field ("100% real" made yt-dlp
         * abort), so a user name escapes every percent before it reaches -o. */
        return clean.replace("%", "%%");
    }

    /* A plain filename: no % escaping, because it is never a template. */
    private static String cleanFileName(String name) {
        if (name == null) return "";
        String clean = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", " ").trim();
        if (clean.length() > 90) clean = clean.substring(0, 90).trim();
        return clean;
    }

    /* The failure the user has to see: yt-dlp's own stderr text, untruncated, so
     * the failed row can show all of it and the toast only its first line. */
    private void notifyYtdlpError(long id, String message) {
        JSObject data = new JSObject();
        data.put("id", id);
        data.put("message", message == null || message.isEmpty() ? "unknown error" : message);
        notifyListeners("ytdlpError", data);
    }

    /* One failure path: the record keeps the whole stderr text, so "View error"
     * on the row still has it after a restart. */
    private void ytdlpFailed(long id, String detail) {
        String text = detail == null || detail.trim().isEmpty() ? "yt-dlp failed" : detail.trim();
        updateCustomRecord(id, "failed", 0, 0, null, text);
        notifyDownloadProgress(id, 0, 0, "failed");
        notifyYtdlpError(id, text);
        toast("yt-dlp failed: " + firstLine(text));
    }

    /* Cookies come only from the file the user imports in Settings: the WebView
     * jar is a live session token, not a Netscape file yt-dlp can consume. */
    private File youtubeCookiesFile() {
        File file = new File(getContext().getFilesDir(), "youtube_cookies.txt");
        return file.isFile() && file.length() > 0 ? file : null;
    }

    /* YouTube is NewPipeDownloader's job now, so no --extractor-args are sent
     * here any more: they only applied to the yt-dlp YouTube client. The
     * certificate check stays off because some Android network stacks reject
     * the extractor's chain. */
    private void addYtdlpWorkarounds(YoutubeDLRequest request) {
        request.addOption("--no-check-certificate");
    }

    /* Lists the formats of a page so the sheet can offer resolutions instead of
     * guessing "best". --print implies --simulate, so nothing is downloaded, and
     * a template keeps the output stable: the -F table's columns are not. */
    private void probeYtdlpFormats(String url, int sourceTabId, String title) {
        ExecutorService executor = ytdlpExecutor;
        if (executor == null) {
            toast("The downloader is not ready yet.");
            return;
        }
        executor.execute(() -> {
            JSArray formats = newPipeFormats(url);
            if (formats.length() == 0) formats = ytdlpFormats(url);
            if (formats.length() == 0) {
                /* Never fall through to a blind download: yt-dlp's generic
                 * extractor accepts almost any page, so "download" ended up
                 * fetching the site itself instead of a video. No formats means
                 * no video on that page. */
                Log.d(TAG, "No formats for " + url);
                toast("No video found on that page.");
                return;
            }
            JSObject data = new JSObject();
            data.put("url", url);
            data.put("title", title == null ? "" : title);
            data.put("tabId", sourceTabId);
            data.put("formats", formats);
            ytdlpFormatsJson = data.toString();
            notifyListeners("ytdlpFormatsFound", data);
        });
    }

    /* NewPipe's formats, or an empty list when it cannot serve this page. */
    private JSArray newPipeFormats(String url) {
        if (!NewPipeDownloader.isSupported(url)) return new JSArray();
        try {
            return new JSArray(NewPipeDownloader.extractStreams(url).toString());
        } catch (Exception error) {
            Log.w(TAG, "NewPipe extraction failed: " + url, error);
            return new JSArray();
        }
    }

    /* The yt-dlp format table, or an empty list when the site refused. */
    private JSArray ytdlpFormats(String url) {
        try {
            ensureYtdlp();
            YoutubeDLRequest request = new YoutubeDLRequest(url);
            request.addOption("--no-playlist");
            request.addOption("--no-warnings");
            addYtdlpWorkarounds(request);
            File cookies = youtubeCookiesFile();
            if (cookies != null) request.addOption("--cookies", cookies.getAbsolutePath());
            request.addOption("--print", YTDLP_FORMAT_TEMPLATE);
            YoutubeDLResponse response = YoutubeDL.getInstance().execute(request, null, null);
            if (response.getExitCode() == 0) return parseYtdlpFormats(response.getOut());
            Log.d(TAG, "yt-dlp formats failed: " + url + " " + firstLine(response.getErr()));
        } catch (Exception failure) {
            Log.d(TAG, "yt-dlp formats failed: " + url + " " + failure.getMessage());
        }
        return new JSArray();
    }

    /* "NA" is what yt-dlp prints for an unknown size or codec, and an error line
     * starts with the extractor name, so both are skipped. */
    private static JSArray parseYtdlpFormats(String out) {
        JSArray formats = new JSArray();
        if (out == null) return formats;
        for (String line : out.split("\n")) {
            String[] parts = line.split("\t");
            if (parts.length < 6) continue;
            String id = parts[0].trim();
            if (id.isEmpty() || "NA".equals(id) || id.startsWith("[")) continue;
            String ext = parts[1].trim();
            /* Storyboards (sb0, sb1, ...) are mhtml sprite sheets for the scrub
             * preview: picking one downloads an image, never a video. */
            if ("mhtml".equalsIgnoreCase(ext) || id.matches("sb\\d*")) continue;
            long size = 0L;
            try {
                size = Long.parseLong(parts[3].trim());
            } catch (Exception ignored) {
            }
            boolean video = !"none".equalsIgnoreCase(parts[4].trim());
            boolean audio = !"none".equalsIgnoreCase(parts[5].trim());
            if (audio && !video) YTDLP_AUDIO_ONLY.add(id);
            else YTDLP_AUDIO_ONLY.remove(id);
            JSObject format = new JSObject();
            format.put("id", id);
            format.put("ext", ext);
            format.put("resolution", parts[2].trim());
            format.put("size", size);
            format.put("video", video);
            format.put("audio", audio);
            format.put("vcodec", parts[4].trim());
            format.put("acodec", parts[5].trim());
            /* 128kbps and friends: the audio tab is otherwise a list of
             * extensions with nothing to tell the formats apart. */
            String abr = parts.length > 6 ? parts[6].trim() : "";
            if ("NA".equals(abr)) abr = "";
            format.put("abr", abr);
            formats.put(format);
        }
        return formats;
    }

    /** Starts the download for the format the sheet picked. */
    @PluginMethod
    public void startYtdlpDownload(PluginCall call) {
        String url = call.getString("url", "");
        if (url == null || url.isEmpty()) {
            call.reject("Missing URL.");
            return;
        }
        String formatId = call.getString("formatId", "");
        /* An empty pick must not fall back into the probe: that reopens the
         * picker the call came from, forever. */
        if (formatId == null || formatId.isEmpty()) {
            toast("Choose a quality first.");
            notifyYtdlpError(-1, "No format selected");
            call.resolve();
            return;
        }
        String title = call.getString("title", "");
        String customName = call.getString("customName", "");
        Integer tab = call.getInt("tabId");
        long id = startYtdlpDownload(url, tab == null ? activeTabId : tab, title, formatId, customName);
        JSObject result = new JSObject();
        result.put("id", id);
        call.resolve(result);
    }

    /* --print after_move:filepath prints the finished path on its own line, so
     * the last line naming an existing file is the merged output. */
    private File printedDownloadFile(String out) {
        if (out == null) return null;
        String[] lines = out.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            File file = new File(lines[i].trim());
            if (file.isAbsolute() && file.isFile()) return file;
        }
        return null;
    }

    /* A failed or interrupted run leaves .part fragments and the .ytdl resume
     * marker behind; the job folder is deleted whole so nothing of it remains. */
    private static void deleteTree(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory()) deleteTree(file);
                else file.delete();
            }
        }
        dir.delete();
    }

    /* yt-dlp explains a failure on stderr; the first line is the message. */
    private static String firstLine(String text) {
        if (text != null) {
            for (String line : text.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) return trimmed;
            }
        }
        return "unknown error";
    }

    /* -g prints one URL per selected format; the first http(s) line is the one
     * ExoPlayer can open. */
    private static String firstHttpLine(String out) {
        if (out != null) {
            for (String line : out.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed;
            }
        }
        return null;
    }

    /* Fallback when the printed path is missing: the newest file in the folder
     * that is not a part file. shortcut: another download finishing in the same
     * second could be picked instead, which needs per-job output folders. */
    private File newestDownloadFile(File dir, long since) {
        File[] files = dir.listFiles();
        File newest = null;
        if (files == null) return null;
        for (File file : files) {
            if (!file.isFile() || file.getName().contains(".part")) continue;
            if (file.lastModified() < since) continue;
            if (newest == null || file.lastModified() >= newest.lastModified()) newest = file;
        }
        return newest;
    }

    private void notifyYtdlpProgress(long id, int percent, long etaSeconds) {
        Activity activity = getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            JSObject data = new JSObject();
            data.put("id", id);
            data.put("progress", percent / 100f);
            data.put("eta", etaSeconds);
            notifyListeners("ytdlpProgress", data);
        });
    }

    /**
     * A NewPipe pick marked "audio": false is a video-only stream, so saving it
     * alone writes a silent file. This fetches the page's best audio stream too,
     * keeps both parts in the cache, and muxes them into the one file the record
     * points at. The merge runs on the NewPipe worker, never on the UI thread.
     */
    private long startMuxedDownload(String pageUrl, JSONObject videoPick, String name, int sourceTabId) {
        ExecutorService executor = ytdlpExecutor;
        if (executor == null) {
            toast("The downloader is not ready yet.");
            return -1L;
        }
        String videoUrl = videoPick.optString("url", "");
        /* The container follows the video track: both tracks have to share one,
         * and the audio pick below is chosen to fit it. */
        String ext = "webm".equals(videoPick.optString("ext", "")) ? "webm" : "mp4";
        String audioUrl = NewPipeDownloader.bestAudioUrl(pageUrl, ext);
        if (audioUrl == null || audioUrl.isEmpty()) {
            return startNativeDownload(videoUrl, name + " (no audio)." + ext,
                videoPick.optString("mime", ""), "", sourceTabId);
        }
        File dir = MainActivity.downloadFolder(getContext());
        if (!dir.exists() && !dir.mkdirs()) {
            toast("Could not create the download folder.");
            return -1L;
        }
        File target = uniqueDownloadFile(dir, name + "." + ext);
        final long id = System.currentTimeMillis() * 1000L + (long) (Math.random() * 1000);
        try {
            JSONObject record = new JSONObject();
            record.put("id", id);
            record.put("filename", target.getName());
            record.put("url", pageUrl);
            record.put("mime", "webm".equals(ext) ? "video/webm" : "video/mp4");
            record.put("engine", "muxed");
            record.put("timestamp", System.currentTimeMillis());
            record.put("tabId", sourceTabId);
            record.put("custom", true);
            record.put("status", "running");
            record.put("bytes", 0);
            record.put("totalBytes", 0);
            record.put("connections", connectionsPerFile);
            record.put("uri", Uri.fromFile(target).toString());
            addDownloadRecord(record);
        } catch (Exception error) {
            toast("Could not start the download.");
            return -1L;
        }

        JSObject started = new JSObject();
        started.put("id", id);
        started.put("filename", target.getName());
        started.put("url", pageUrl);
        started.put("tabId", sourceTabId);
        notifyListeners("downloadStarted", started);

        executor.execute(() -> runMuxedDownload(id, videoUrl, audioUrl, ext, name, target));
        return id;
    }

    private void runMuxedDownload(long id, String videoUrl, String audioUrl, String ext,
                                  String name, File target) {
        File job = new File(getContext().getCacheDir(), "4k-mux-" + id);
        File videoPart = new File(job, "video." + ext);
        File audioPart = new File(job, "audio.bin");
        final AtomicLong videoBytes = new AtomicLong(0L);
        final AtomicLong videoTotal = new AtomicLong(0L);
        /* One bar for both parts: the audio bytes are added to the video's. */
        MultiThreadDownloader.Listener listener = (bytes, total) -> {
            long done = videoBytes.get() + bytes;
            long all = videoTotal.get() + Math.max(total, 0);
            updateCustomRecord(id, "running", done, all);
            notifyDownloadProgress(id, done, all, "running");
        };
        MultiThreadDownloader video = new MultiThreadDownloader(
            videoUrl, videoPart, connectionsPerFile, "", CookieManager.getInstance().getCookie(videoUrl),
            listener);
        MultiThreadDownloader audio = null;
        try {
            if (!job.isDirectory() && !job.mkdirs()) throw new IOException("No temp folder");
            video.setSpeedLimitKb(speedLimitKb);
            activeDownloaders.put(id, video);
            video.download();
            videoBytes.set(video.getDownloadedBytes());
            videoTotal.set(Math.max(video.getTotalBytes(), videoBytes.get()));
            activeDownloaders.remove(id);
            if (video.isCancelled()) return;
            audio = new MultiThreadDownloader(
                audioUrl, audioPart, connectionsPerFile, "",
                CookieManager.getInstance().getCookie(audioUrl), listener);
            audio.setSpeedLimitKb(speedLimitKb);
            activeDownloaders.put(id, audio);
            audio.download();
            if (audio.isCancelled()) return;
            muxTracks(videoPart, audioPart, target);
            long size = target.length();
            updateCustomRecord(id, "successful", size, size, target);
            notifyDownloadProgress(id, size, size, "successful");
            Log.d(TAG, "Muxed download done: record=" + name + "." + ext
                + " disk=" + target.getName() + " bytes=" + size);
            if (downloadNotifications) toast("Downloaded " + target.getName());
            JSObject data = new JSObject();
            data.put("id", id);
            data.put("filename", target.getName());
            data.put("url", videoUrl);
            runOnUi(() -> notifyListeners("downloadFinished", data));
        } catch (Exception error) {
            if (video.isCancelled() || (audio != null && audio.isCancelled())) return;
            Log.w(TAG, "Mux failed, keeping the video track: " + target.getName(), error);
            File kept = keepVideoOnly(videoPart, target, name, ext);
            if (kept == null) {
                updateCustomRecord(id, "failed", 0, 0, null,
                    error.getMessage() == null ? "Merge failed" : error.getMessage());
                notifyDownloadProgress(id, 0, 0, "failed");
                toast("Download failed: " + target.getName());
            } else {
                long size = kept.length();
                updateCustomRecord(id, "successful", size, size, kept);
                notifyDownloadProgress(id, size, size, "successful");
                Log.d(TAG, "Muxed download fallback: record=" + kept.getName()
                    + " disk=" + kept.getName() + " bytes=" + size);
                toast("Saved without audio: " + kept.getName());
            }
        } finally {
            activeDownloaders.remove(id);
            pausedDownloads.remove(id);
            deleteTree(job);
        }
    }

    /* A failed merge must not throw the download away: the video track alone is
     * still a watchable file, and its name says it has no sound. */
    private File keepVideoOnly(File videoPart, File target, String name, String ext) {
        try {
            if (target.exists() && !target.delete()) Log.d(TAG, "Stale mux file: " + target.getName());
            File kept = uniqueDownloadFile(target.getParentFile(), name + " (no audio)." + ext);
            copyFile(videoPart, kept);
            return kept;
        } catch (Exception error) {
            Log.w(TAG, "Could not keep the video-only file", error);
            return null;
        }
    }

    /**
     * Copies the video track of one file and the audio track of another into a
     * single container. MediaMuxer remuxes the samples as they are, so nothing
     * is re-encoded; a pair the container cannot hold throws and the caller
     * falls back to the video-only file.
     */
    private static void muxTracks(File videoPart, File audioPart, File target) throws IOException {
        MediaExtractor videoSource = new MediaExtractor();
        MediaExtractor audioSource = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            videoSource.setDataSource(videoPart.getAbsolutePath());
            audioSource.setDataSource(audioPart.getAbsolutePath());
            int videoTrack = firstTrack(videoSource, "video/");
            int audioTrack = firstTrack(audioSource, "audio/");
            if (videoTrack < 0 || audioTrack < 0) throw new IOException("No muxable track");
            int container = target.getName().endsWith(".webm")
                ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
            muxer = new MediaMuxer(target.getAbsolutePath(), container);
            int videoOut = muxer.addTrack(videoSource.getTrackFormat(videoTrack));
            int audioOut = muxer.addTrack(audioSource.getTrackFormat(audioTrack));
            videoSource.selectTrack(videoTrack);
            audioSource.selectTrack(audioTrack);
            muxer.start();
            ByteBuffer buffer = ByteBuffer.allocateDirect(8 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean videoDone = false;
            boolean audioDone = false;
            while (!videoDone || !audioDone) {
                long videoTime = videoDone ? Long.MAX_VALUE : videoSource.getSampleTime();
                long audioTime = audioDone ? Long.MAX_VALUE : audioSource.getSampleTime();
                if (videoTime < 0) videoTime = Long.MAX_VALUE;
                if (audioTime < 0) audioTime = Long.MAX_VALUE;
                boolean takeVideo = !videoDone && (audioDone || videoTime <= audioTime);
                MediaExtractor source = takeVideo ? videoSource : audioSource;
                buffer.clear();
                int size = source.readSampleData(buffer, 0);
                if (size < 0) {
                    if (takeVideo) videoDone = true;
                    else audioDone = true;
                    continue;
                }
                info.set(0, size, source.getSampleTime(), source.getSampleFlags());
                muxer.writeSampleData(takeVideo ? videoOut : audioOut, buffer, info);
                source.advance();
            }
            muxer.stop();
        } finally {
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
            videoSource.release();
            audioSource.release();
        }
    }

    private static int firstTrack(MediaExtractor extractor, String prefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        return -1;
    }

    private static void copyFile(File source, File destination) throws IOException {
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
    }

    /**
     * Routes a download through the native multi-threaded engine instead of
     * Android's DownloadManager, so the "Connections per file" setting (1, 4,
     * 8 or 16 ranged connections) is actually used.
     */
    /* Returns the new record's id, or -1 when nothing could be queued. */
    private long startNativeDownload(String url, String filename, String mime, String userAgent, int sourceTabId) {
        /* A watch page has no stream of its own, so the plain downloader would
         * save the HTML player as a video. yt-dlp extracts the real file. */
        if (isYtdlpPage(url)) {
            return startYtdlpDownload(url, sourceTabId, filename, "bestvideo+bestaudio/best", null);
        }
        File dir = MainActivity.downloadFolder(getContext());
        if (!dir.exists() && !dir.mkdirs()) {
            toast("Could not create the download folder.");
            return -1L;
        }
        /* A redownload of a file that is still on disk writes "name (1).ext"
         * instead of truncating the copy the old record points at. */
        File target = uniqueDownloadFile(dir, filename);
        String name = target.getName();
        String resolvedMime = mime == null ? "" : mime;
        long id = System.currentTimeMillis() * 1000L + (long) (Math.random() * 1000);
        final int threads = connectionsPerFile;

        try {
            JSONObject record = new JSONObject();
            record.put("id", id);
            record.put("filename", name);
            record.put("url", url);
            record.put("mime", resolvedMime);
            record.put("engine", "multithread");
            record.put("timestamp", System.currentTimeMillis());
            record.put("tabId", sourceTabId);
            record.put("custom", true);
            record.put("status", "pending");
            record.put("bytes", 0);
            record.put("totalBytes", 0);
            record.put("connections", threads);
            record.put("uri", Uri.fromFile(target).toString());
            addDownloadRecord(record);
        } catch (Exception error) {
            toast("Could not start the download.");
            return -1L;
        }

        JSObject started = new JSObject();
        started.put("id", id);
        started.put("filename", name);
        started.put("url", url);
        started.put("tabId", sourceTabId);
        notifyListeners("downloadStarted", started);

        String cookie = CookieManager.getInstance().getCookie(url);
        MultiThreadDownloader downloader = new MultiThreadDownloader(
            url,
            target,
            threads,
            userAgent,
            cookie,
            progressListener(id)
        );
        downloader.setSpeedLimitKb(speedLimitKb);
        downloader.bindState(id, downloadStateFile);
        scheduleNativeDownload(id, target, name, resolvedMime, url, sourceTabId, downloader);
        return id;
    }

    /** Keeps the download record and the list in step with the engine. */
    private MultiThreadDownloader.Listener progressListener(long id) {
        return (bytes, total) -> {
            String status = pausedDownloads.contains(id) ? "paused" : "running";
            updateCustomRecord(id, status, bytes, total);
            notifyDownloadProgress(id, bytes, total, status);
        };
    }

    private void scheduleNativeDownload(
        long id,
        File target,
        String name,
        String mime,
        String url,
        int sourceTabId,
        MultiThreadDownloader downloader
    ) {
        activeDownloaders.put(id, downloader);
        Runnable job = () -> runNativeDownload(id, target, name, mime, url, sourceTabId, downloader);
        if (downloadExecutor == null) {
            job.run();
            return;
        }
        if (parallelDownloads) {
            downloadExecutor.execute(job);
        } else {
            downloadExecutor.execute(() -> {
                synchronized (serialDownloadLock) {
                    job.run();
                }
            });
        }
    }

    private void runNativeDownload(
        long id,
        File target,
        String filename,
        String mime,
        String url,
        int sourceTabId,
        MultiThreadDownloader downloader
    ) {
        long bytes = 0;
        long total = 0;
        try {
            updateCustomRecord(id, "running", downloader.getDownloadedBytes(), downloader.getTotalBytes());
            downloader.download();
            bytes = downloader.getDownloadedBytes();
            total = downloader.getTotalBytes();
            if (total <= 0) total = bytes;
            /* The engine writes the name it was given, so a mismatch here means
             * the record and the disk drifted apart: rename instead of listing a
             * row that opens nothing. */
            JSONObject record = findDownloadRecord(id);
            String recordName = record == null ? "" : record.optString("filename", "");
            if (!recordName.isEmpty() && !recordName.equals(target.getName()) && target.isFile()) {
                File renamed = uniqueDownloadFile(target.getParentFile(), recordName);
                if (target.renameTo(renamed)) target = renamed;
            }
            updateCustomRecord(id, "successful", bytes, total);
            notifyDownloadProgress(id, bytes, total, "successful");
            Log.d(TAG, "Download done: record=" + (recordName.isEmpty() ? filename : recordName)
                + " disk=" + target.getName() + " bytes=" + bytes);
            if (downloadNotifications) toast("Downloaded " + filename);

            Uri fileUri = Uri.fromFile(target);
            boolean isPdf = isPdf(filename, mime);
            if (autoOpenDownload || (autoOpenPdf && isPdf)) {
                runOnUi(() -> startViewIntent(fileUri, mime));
            }
            JSObject data = new JSObject();
            data.put("id", id);
            data.put("filename", filename);
            data.put("url", url);
            data.put("tabId", sourceTabId);
            runOnUi(() -> notifyListeners("downloadFinished", data));
        } catch (Exception error) {
            bytes = downloader.getDownloadedBytes();
            total = downloader.getTotalBytes();
            if (total <= 0) total = 0;
            updateCustomRecord(id, "failed", bytes, total);
            notifyDownloadProgress(id, bytes, total, "failed");
            if (downloader.isCancelled()) {
                toast("Download cancelled: " + filename);
            } else {
                toast("Download failed: " + filename);
            }
        } finally {
            activeDownloaders.remove(id);
            pausedDownloads.remove(id);
        }
    }

    /** Picks a free file name so an existing download is never overwritten. */
    private static File uniqueDownloadFile(File dir, String filename) {
        String name = filename == null || filename.trim().isEmpty() ? "download" : filename.trim();
        name = name.replace('/', '_').replace('\\', '_');
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        File candidate = new File(dir, name);
        for (int index = 1; index < 500 && candidate.exists(); index++) {
            candidate = new File(dir, base + " (" + index + ")" + ext);
        }
        return candidate;
    }

    private Uri createTreeDocument(Uri treeUri, String filename, String mime) {
        if (treeUri == null) return null;
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            String name = filename == null || filename.isEmpty() ? "download" : filename;
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            String resolvedMime = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
            for (int attempt = 0; attempt < 20; attempt++) {
                String candidate = attempt == 0 ? name : base + " (" + attempt + ")" + ext;
                try {
                    Uri created = DocumentsContract.createDocument(
                        getContext().getContentResolver(), parent, resolvedMime, candidate
                    );
                    if (created != null) return created;
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void startCustomDownload(Uri target, String filename, String url, String userAgent, String mime, int sourceTabId) {
        final long id = System.currentTimeMillis() + (long) (Math.random() * 1000);
        JSONObject record = new JSONObject();
        try {
            record.put("id", id);
            record.put("filename", filename);
            record.put("url", url);
            record.put("mime", mime == null ? "" : mime);
            record.put("timestamp", System.currentTimeMillis());
            record.put("status", "pending");
            record.put("bytes", 0);
            record.put("totalBytes", 0);
            record.put("custom", true);
            record.put("uri", target.toString());
            record.put("tabId", sourceTabId);
            addDownloadRecord(record);
        } catch (Exception ignored) {
        }

        JSObject data = new JSObject();
        data.put("id", id);
        data.put("filename", filename);
        data.put("url", url);
        data.put("tabId", sourceTabId);
        notifyListeners("downloadStarted", data);

        downloadExecutor.execute(() -> {
            if (parallelDownloads) {
                runCustomDownload(id, target, filename, url, userAgent, mime, sourceTabId);
            } else {
                synchronized (serialDownloadLock) {
                    runCustomDownload(id, target, filename, url, userAgent, mime, sourceTabId);
                }
            }
        });
    }

    private void runCustomDownload(long id, Uri target, String filename, String url, String userAgent, String mime, int sourceTabId) {
        HttpURLConnection connection = null;
        OutputStream output = null;
        InputStream input = null;
        long bytes = 0;
        long total = -1;
        try {
            updateCustomRecord(id, "running", 0, 0);
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setInstanceFollowRedirects(true);
            if (userAgent != null && !userAgent.isEmpty()) {
                connection.setRequestProperty("User-Agent", userAgent);
            }
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && !cookie.isEmpty()) {
                connection.setRequestProperty("Cookie", cookie);
            }
            connection.connect();
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            total = connection.getContentLength();
            output = getContext().getContentResolver().openOutputStream(target, "w");
            if (output == null) throw new IOException("Cannot open destination");
            input = connection.getInputStream();
            byte[] buffer = new byte[16384];
            int read;
            long lastUpdate = 0;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                bytes += read;
                long now = System.currentTimeMillis();
                if (now - lastUpdate > 600) {
                    lastUpdate = now;
                    updateCustomRecord(id, "running", bytes, total);
                    notifyDownloadProgress(id, bytes, total, "running");
                }
            }
            output.flush();
            updateCustomRecord(id, "successful", bytes, total);
            notifyDownloadProgress(id, bytes, total, "successful");
            if (downloadNotifications) toast("Downloaded " + filename);
            boolean isPdf = isPdf(filename, mime);
            if (autoOpenDownload || (autoOpenPdf && isPdf)) {
                runOnUi(() -> startViewIntent(target, mime));
            }
            JSObject data = new JSObject();
            data.put("id", id);
            data.put("filename", filename);
            data.put("tabId", sourceTabId);
            runOnUi(() -> notifyListeners("downloadFinished", data));
        } catch (Exception error) {
            updateCustomRecord(id, "failed", bytes, total);
            notifyDownloadProgress(id, bytes, total, "failed");
            toast("Download failed: " + filename);
        } finally {
            try {
                if (input != null) input.close();
            } catch (Exception ignored) {
            }
            try {
                if (output != null) output.close();
            } catch (Exception ignored) {
            }
            if (connection != null) connection.disconnect();
        }
    }

    private void notifyDownloadProgress(long id, long bytes, long total, String status) {
        runOnUi(() -> {
            JSObject data = new JSObject();
            data.put("id", id);
            data.put("bytes", bytes);
            data.put("totalBytes", total);
            data.put("status", status);
            notifyListeners("downloadProgress", data);
        });
    }

    private void toast(String message) {
        /* Downloads finish and fail in the background too: a toast without an
         * activity must not throw on the worker thread. */
        Activity activity = getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show());
    }

    /**
     * getActivity() is null whenever the bridge outlives its activity (PiP, a
     * recreation, a worker still running), so every UI hop goes through here.
     * With a PluginCall the promise is rejected instead of hanging forever.
     */
    private boolean runOnUi(PluginCall call, Runnable action) {
        Activity activity = getActivity();
        if (activity == null) {
            if (call != null) call.reject("The app is not in the foreground.");
            return false;
        }
        activity.runOnUiThread(action);
        return true;
    }

    private boolean runOnUi(Runnable action) {
        return runOnUi(null, action);
    }

    private static String downloadStatus(int status) {
        switch (status) {
            case DownloadManager.STATUS_PENDING:
                return "pending";
            case DownloadManager.STATUS_RUNNING:
                return "running";
            case DownloadManager.STATUS_PAUSED:
                return "paused";
            case DownloadManager.STATUS_SUCCESSFUL:
                return "successful";
            case DownloadManager.STATUS_FAILED:
                return "failed";
            default:
                return "unknown";
        }
    }

    @PluginMethod
    public void readClipboard(PluginCall call) {
        JSObject result = new JSObject();
        result.put("text", clipboardText());
        call.resolve(result);
    }

    private String clipboardText() {
        try {
            ClipboardManager manager = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager == null || !manager.hasPrimaryClip()) return "";
            ClipData clip = manager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return "";
            CharSequence value = clip.getItemAt(0).coerceToText(getContext());
            return value == null ? "" : value.toString();
        } catch (Exception error) {
            return "";
        }
    }

    @PluginMethod
    public void getDownloads(PluginCall call) {
        JSArray items = new JSArray();
        DownloadManager manager = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
        JSONArray records = readDownloadRecords();
        for (int i = records.length() - 1; i >= 0; i--) {
            try {
                JSONObject record = records.getJSONObject(i);
                long id = record.optLong("id", -1);
                if (id < 0) continue;
                JSObject item = new JSObject();
                item.put("id", id);
                item.put("filename", record.optString("filename", "Download"));
                item.put("error", record.optString("error", ""));
                item.put("url", record.optString("url", ""));
                item.put("mime", record.optString("mime", ""));
                item.put("timestamp", record.optLong("timestamp", 0));
                item.put("tabId", record.optInt("tabId", -1));
                item.put("status", "unknown");
                item.put("bytes", 0);
                item.put("totalBytes", 0);
                item.put("custom", record.optBoolean("custom", false));

                if (record.optBoolean("custom", false)) {
                    String status = record.optString("status", "unknown");
                    item.put("status", status);
                    item.put("bytes", record.optLong("bytes", 0));
                    item.put("totalBytes", record.optLong("totalBytes", 0));
                    item.put("uri", record.optString("uri", ""));
                    /* A record that is still transferring owns its file: only a
                     * finished one can point at a file the user deleted. */
                    boolean active = "running".equals(status) || "pending".equals(status) || "paused".equals(status);
                    item.put("exists", active || uriExists(record.optString("uri", "")));
                } else if (manager != null) {
                    Cursor cursor = null;
                    try {
                        cursor = manager.query(new DownloadManager.Query().setFilterById(id));
                        if (cursor != null && cursor.moveToFirst()) {
                            int statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
                            int bytesIndex = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
                            int totalIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
                            if (statusIndex >= 0) item.put("status", downloadStatus(cursor.getInt(statusIndex)));
                            if (bytesIndex >= 0) item.put("bytes", cursor.getLong(bytesIndex));
                            if (totalIndex >= 0) item.put("totalBytes", cursor.getLong(totalIndex));
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (cursor != null) cursor.close();
                    }
                }
                items.put(item);
            } catch (Exception ignored) {
            }
        }
        JSObject result = new JSObject();
        result.put("items", items);
        try {
            File dataPath = Environment.getDataDirectory();
            StatFs stat = new StatFs(dataPath.getPath());
            long total = stat.getTotalBytes();
            long available = stat.getAvailableBytes();
            result.put("usedBytes", total - available);
            result.put("totalBytes", total);
        } catch (Exception ignored) {
            result.put("usedBytes", 0);
            result.put("totalBytes", 0);
        }
        call.resolve(result);
    }

    /* Picks a cookies.txt the user exported from a desktop browser. */
    @PluginMethod
    public void importCookies(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        /* Any type: some providers report a .txt file as octet-stream and a
         * narrow filter would hide the file the user came to pick. */
        intent.setType("*/*");
        runOnUi(call, () -> {
            try {
                startActivityForResult(call, intent, "cookiesPicked");
            } catch (Exception error) {
                call.reject("Could not open the file picker");
            }
        });
    }

    @ActivityCallback
    private void cookiesPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) {
            call.reject("No file selected");
            return;
        }
        try (InputStream in = getContext().getContentResolver().openInputStream(result.getData().getData())) {
            if (in == null) {
                call.reject("Could not read that file");
                return;
            }
            File target = new File(getContext().getFilesDir(), "youtube_cookies.txt");
            try (OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            }
            JSObject resultObject = new JSObject();
            resultObject.put("path", target.getAbsolutePath());
            call.resolve(resultObject);
        } catch (Exception error) {
            Log.e(TAG, "Could not import cookies", error);
            call.reject("Could not import that file");
        }
    }

    /* The same cookies without a file: paste the exported text straight from
     * the clipboard, or copy the stored file back out to move it to a PC. */
    @PluginMethod
    public void importCookiesFromClipboard(PluginCall call) {
        String text = clipboardText().trim();
        if (text.isEmpty()) {
            call.reject("The clipboard is empty");
            return;
        }
        if (!text.contains("youtube.com")) {
            call.reject("That does not look like a cookies.txt file");
            return;
        }
        try (OutputStream out = new FileOutputStream(new File(getContext().getFilesDir(), "youtube_cookies.txt"))) {
            out.write(text.getBytes("UTF-8"));
            call.resolve();
        } catch (Exception error) {
            Log.e(TAG, "Could not import cookies from the clipboard", error);
            call.reject("Could not save the cookies");
        }
    }

    /* Pasted into the settings text area: no clipboard read, no file picker and
     * no file manager, which is the one path that works on every Android. The
     * text is a cookies.txt exported elsewhere, already the Netscape format
     * yt-dlp reads, so it is written verbatim. */
    @PluginMethod
    public void saveCookiesText(PluginCall call) {
        String text = call.getString("text", "");
        if (text == null || text.trim().isEmpty()) {
            call.reject("Paste the cookies.txt content first");
            return;
        }
        if (!writeCookiesFile(text)) {
            call.reject("Could not save the cookies");
            return;
        }
        toast("Cookies saved");
        JSObject result = new JSObject();
        result.put("success", true);
        call.resolve(result);
    }

    private boolean writeCookiesFile(String text) {
        try (OutputStream out = new FileOutputStream(new File(getContext().getFilesDir(), "youtube_cookies.txt"))) {
            out.write(text.getBytes("UTF-8"));
            return true;
        } catch (Exception error) {
            Log.e(TAG, "Could not save the cookies", error);
            return false;
        }
    }

    @PluginMethod
    public void exportCookiesToClipboard(PluginCall call) {
        File file = youtubeCookiesFile();
        if (file == null) {
            call.reject("No cookies.txt saved yet");
            return;
        }
        try {
            /* minSdk 24: java.nio.file is API 26, so the file is read by hand. */
            byte[] bytes = new byte[(int) file.length()];
            int read = 0;
            try (InputStream in = new FileInputStream(file)) {
                while (read < bytes.length) {
                    int count = in.read(bytes, read, bytes.length - read);
                    if (count < 0) break;
                    read += count;
                }
            }
            String text = new String(bytes, 0, read, "UTF-8");
            ClipboardManager manager = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager == null) {
                call.reject("No clipboard available");
                return;
            }
            manager.setPrimaryClip(ClipData.newPlainText("cookies.txt", text));
            call.resolve();
        } catch (Exception error) {
            Log.e(TAG, "Could not copy the cookies", error);
            call.reject("Could not copy the cookies");
        }
    }

    /* Doze freezes the WebView and the player, so the exemption is offered from
     * Settings instead of being pushed at launch. */
    @PluginMethod
    public void requestIgnoreBatteryOptimizations(PluginCall call) {
        runOnUi(call, () -> {
            try {
                Intent intent = new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getContext().getPackageName())
                );
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(intent);
                call.resolve();
            } catch (Exception error) {
                /* Some ROMs hide the direct dialog; the settings list still works. */
                try {
                    Intent fallback = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(fallback);
                    call.resolve();
                } catch (Exception hidden) {
                    call.reject("Could not open battery settings");
                }
            }
        });
    }

    @PluginMethod
    public void chooseDownloadFolder(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        );
        runOnUi(call, () -> {
            try {
                startActivityForResult(call, intent, "folderPicked");
            } catch (Exception error) {
                call.reject("Could not open the folder picker");
            }
        });
    }

    @ActivityCallback
    private void folderPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) {
            call.reject("No folder selected");
            return;
        }
        Uri uri = result.getData().getData();
        try {
            getContext().getContentResolver().takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            );
        } catch (Exception ignored) {
        }
        downloadLocation = uri.toString();
        persistSettings();
        JSObject resultObject = new JSObject();
        resultObject.put("uri", downloadLocation);
        resultObject.put("label", folderLabel(uri));
        call.resolve(resultObject);
    }

    private static String folderLabel(Uri uri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(uri);
            int colon = docId.indexOf(':');
            if (colon >= 0) {
                String volume = docId.substring(0, colon);
                String relative = docId.substring(colon + 1);
                String root = "primary".equals(volume) ? "/storage/emulated/0" : "/storage/" + volume;
                return root + (relative.isEmpty() ? "" : "/" + relative);
            }
        } catch (Exception ignored) {
        }
        return uri.toString();
    }

    @PluginMethod
    public void openDownload(PluginCall call) {
        Long id = call.getLong("id");
        if (id == null) {
            call.reject("A download id is required.");
            return;
        }
        JSONObject record = findDownloadRecord(id);
        if (record != null && record.optBoolean("custom", false)) {
            String uriValue = record.optString("uri", "");
            String mime = record.optString("mime", "");
            if (uriValue.isEmpty()) {
                call.reject("The downloaded file could not be found.");
                return;
            }
            if (!startViewIntent(Uri.parse(uriValue), mime)) {
                call.reject("No app can open this file.");
                return;
            }
            call.resolve();
            return;
        }
        if (!openManagerDownload(id)) {
            call.reject("This download is not finished yet.");
            return;
        }
        call.resolve();
    }

    /** Stops the worker threads but keeps the partial file for later resume. */
    @PluginMethod
    public void pauseDownload(PluginCall call) {
        Long id = call.getLong("id");
        if (id == null) {
            call.reject("A download id is required.");
            return;
        }
        MultiThreadDownloader downloader = activeDownloaders.get(id);
        if (downloader == null) {
            call.reject("This download is not running.");
            return;
        }
        pausedDownloads.add(id);
        downloader.pause();
        downloader.saveState();
        long bytes = downloader.getDownloadedBytes();
        long total = downloader.getTotalBytes();
        updateCustomRecord(id, "paused", bytes, total);
        notifyDownloadProgress(id, bytes, total, "paused");
        call.resolve();
    }

    /** Restarts the paused workers from the byte offsets they stopped at. */
    @PluginMethod
    public void resumeDownload(PluginCall call) {
        Long id = call.getLong("id");
        if (id == null) {
            call.reject("A download id is required.");
            return;
        }
        MultiThreadDownloader downloader = activeDownloaders.get(id);
        if (downloader == null) {
            if (!resumeSavedDownload(id)) {
                call.reject("This download can no longer be resumed.");
                return;
            }
            call.resolve();
            return;
        }
        pausedDownloads.remove(id);
        downloader.resume();
        long bytes = downloader.getDownloadedBytes();
        long total = downloader.getTotalBytes();
        updateCustomRecord(id, "running", bytes, total);
        notifyDownloadProgress(id, bytes, total, "running");
        call.resolve();
    }

    /**
     * Continues a download that only exists as a saved record and a partial
     * file, i.e. after the app process was killed. The engine reads its chunk
     * offsets from the resume store and re-issues the Range headers from them.
     */
    private boolean resumeSavedDownload(long id) {
        JSONObject record = findDownloadRecord(id);
        if (record == null || !record.optBoolean("custom", false)) return false;
        String url = record.optString("url", "");
        String uriValue = record.optString("uri", "");
        if (!uriValue.startsWith("file:")) return false;
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false;
        File target = new File(Uri.parse(uriValue).getPath());
        if (!target.exists() || target.length() <= 0) return false;
        String name = record.optString("filename", target.getName());
        String mime = record.optString("mime", "");
        int threads = MultiThreadDownloader.normalizeConnections(
            record.optInt("connections", connectionsPerFile)
        );
        String cookie = CookieManager.getInstance().getCookie(url);
        MultiThreadDownloader downloader = new MultiThreadDownloader(
            url,
            target,
            threads,
            "",
            cookie,
            progressListener(id)
        );
        downloader.setSpeedLimitKb(speedLimitKb);
        downloader.bindState(id, downloadStateFile);
        pausedDownloads.remove(id);
        scheduleNativeDownload(id, target, name, mime, url, record.optInt("tabId", -1), downloader);
        return true;
    }

    @PluginMethod
    public void shareDownload(PluginCall call) {
        Long id = call.getLong("id");
        if (id == null) {
            call.reject("A download id is required.");
            return;
        }
        JSONObject record = findDownloadRecord(id);
        if (record == null) {
            call.reject("This download no longer exists.");
            return;
        }
        try {
            Uri uri = Uri.parse(record.optString("uri", ""));
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                uri = FileProvider.getUriForFile(
                    getContext(),
                    getContext().getPackageName() + ".fileprovider",
                    new File(uri.getPath())
                );
            }
            String mime = record.optString("mime", "");
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(mime == null || mime.isEmpty() ? "*/*" : mime);
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Activity activity = getActivity();
            if (activity == null) {
                call.reject("The app is not in the foreground.");
                return;
            }
            activity.startActivity(Intent.createChooser(intent, "Share file"));
            call.resolve();
        } catch (Exception error) {
            call.reject("No app can share this file.");
        }
    }

    /** Asks the system file browser for the download folder. */
    @PluginMethod
    public void openDownloadFolder(PluginCall call) {
        File dir = MainActivity.downloadFolder(getContext());
        boolean opened = false;
        try {
            Uri uri = FileProvider.getUriForFile(
                getContext(),
                getContext().getPackageName() + ".fileprovider",
                dir
            );
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "resource/folder");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            opened = true;
        } catch (Exception error) {
            /* Android 11+ hides Android/data from file managers, so there may
             * be no app to show the folder; the path is returned instead. */
            opened = false;
        }
        JSObject result = new JSObject();
        result.put("opened", opened);
        result.put("path", dir.getAbsolutePath());
        call.resolve(result);
    }

    /** Onboarding only: the storage and notification grants are asked after the
     * user taps Continue, never on launch. Resolves immediately; Android shows
     * its own dialogs and the app works without either grant. */
    @PluginMethod
    public void requestStartupPermissions(PluginCall call) {
        final Activity activity = getActivity();
        if (activity == null) {
            call.reject("The app is not in the foreground.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
            && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 4110);
        }
        /* The storage screen is a full activity; opening it in the same frame as
         * the notification dialog made Android drop the dialog. */
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (!Environment.isExternalStorageManager()) {
                        activity.startActivity(new Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName())
                        ));
                    }
                } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    activity.requestPermissions(
                        new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE }, 4100);
                }
            } catch (Exception error) {
                Log.w(TAG, "Could not ask for storage access", error);
            }
        }, 900);
        call.resolve();
    }

    /** Android 13+ needs a runtime grant before the app may show notifications. */
    @PluginMethod
    public void requestNotificationPermission(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33) {
            Activity activity = getActivity();
            if (activity != null
                && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 4110);
            }
        }
        call.resolve();
    }

    /** Starts the record's URL again as a fresh download. */
    @PluginMethod
    public void redownload(PluginCall call) {
        Long id = call.getLong("id");
        if (id == null) {
            call.reject("A download id is required.");
            return;
        }
        JSONObject record = findDownloadRecord(id);
        String url = record == null ? "" : record.optString("url", "");
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            call.reject("This download has no link to repeat.");
            return;
        }
        String filename = record.optString("filename", "");
        String mime = record.optString("mime", "");
        if (startNativeDownload(url, filename, mime, "", activeTabId) < 0) {
            call.reject("Could not restart this download.");
            return;
        }
        call.resolve();
    }

    @PluginMethod
    public void removeDownload(PluginCall call) {
        Long id = call.getLong("id");
        if (id == null) {
            call.reject("A download id is required.");
            return;
        }
        JSONObject record = findDownloadRecord(id);
        if (record != null && record.optBoolean("custom", false)) {
            MultiThreadDownloader active = activeDownloaders.remove(id);
            if (active != null) active.cancel();
            /* A yt-dlp row is one child process: killing it is the only cancel. */
            try {
                YoutubeDL.getInstance().destroyProcessById("4k-" + id);
            } catch (Exception ignored) {
            }
            MultiThreadDownloader.clearState(downloadStateFile, id);
            String uriValue = record.optString("uri", "");
            if (!uriValue.isEmpty()) {
                try {
                    Uri fileTarget = Uri.parse(uriValue);
                    if ("file".equalsIgnoreCase(fileTarget.getScheme())) {
                        String path = fileTarget.getPath();
                        if (path != null) {
                            File file = new File(path);
                            if (file.exists()) file.delete();
                        }
                    } else {
                        getContext().getContentResolver().delete(fileTarget, null, null);
                    }
                } catch (Exception ignored) {
                }
            }
        } else {
            try {
                DownloadManager manager = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
                if (manager != null) manager.remove(id);
            } catch (Exception ignored) {
            }
        }
        JSONArray records = readDownloadRecords();
        JSONArray kept = new JSONArray();
        for (int i = 0; i < records.length(); i++) {
            JSONObject entry = records.optJSONObject(i);
            if (entry == null) continue;
            if (entry.optLong("id", -1) != id) kept.put(entry);
        }
        writeDownloadRecords(kept);
        call.resolve();
    }

    @Override
    protected void handleOnPause() {
        /* WebView.onPause() also pauses the page's HTML5 playback, so a playing
         * page keeps its WebView running: that is what makes the sound survive
         * leaving the app while the notification keeps it controllable. */
        if (!MainActivity.webVideoPlaying) {
            for (Tab tab : tabs.values()) tab.view.onPause();
        }
        super.handleOnPause();
    }

    @Override
    protected void handleOnResume() {
        for (Tab tab : tabs.values()) tab.view.onResume();
        super.handleOnResume();
    }

    @Override
    protected void handleOnDestroy() {
        if (downloadReceiver != null) {
            try {
                getContext().unregisterReceiver(downloadReceiver);
            } catch (Exception ignored) {
            }
            downloadReceiver = null;
        }
        for (MultiThreadDownloader downloader : activeDownloaders.values()) {
            /* Paused progress is written to disk and the partial file is kept:
             * the next launch lists these rows as paused and can resume them. */
            downloader.suspend();
        }
        activeDownloaders.clear();
        if (downloadExecutor != null) {
            downloadExecutor.shutdownNow();
            downloadExecutor = null;
        }
        if (probeExecutor != null) {
            probeExecutor.shutdownNow();
            probeExecutor = null;
        }
        if (ytdlpExecutor != null) {
            ytdlpExecutor.shutdownNow();
            ytdlpExecutor = null;
        }
        for (Integer id : new ArrayList<>(tabs.keySet())) {
            destroyTab(tabs.remove(id));
        }
        activeTabId = -1;
        instance = null;
        MainActivity.webVideoPlaying = false;
        /* The page that owned the sound is gone with the activity, so the
         * notification must stop claiming it is still playing. */
        MediaPlaybackService.stopWeb(getContext());
        super.handleOnDestroy();
    }
}
