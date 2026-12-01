package com.swiss9.fourkeeper;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Hosts-file ad blocking: downloads the lists the user enabled, keeps the union
 * in memory and caches it in {@code adblock_hosts.txt}.
 *
 * <p>Network and disk work only happens in {@link #updateLists(List)}, which
 * blocks and therefore belongs on a background thread. {@link #isBlocked} is
 * called from the WebView IO thread and only touches the in-memory set.</p>
 */
public class AdBlockManager {

    private static final String FILE_NAME = "adblock_hosts.txt";
    /** Shipped in the APK, so the first launch blocks without any download. */
    private static final String BUNDLED_LIST = "blocklist.txt";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 14) 4Keeper/1.0";

    /** Plain-domain or hosts lists only; EasyList-style rules are reduced to domains. */
    public static final List<String> DEFAULT_LIST_URLS = Collections.unmodifiableList(Arrays.asList(
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
        "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext",
        "https://raw.githubusercontent.com/AdguardTeam/cname-trackers/master/data/combined_disguised_ads_justdomains.txt"
    ));

    /* Ad paths that live on an otherwise innocent domain. A hosts list cannot
     * see them, so the URL itself is checked: /ads/, /banners/, /popunder/ and
     * /sponsored/ are blocked wherever they appear, including the /ads.js and
     * /banner.gif forms that carry no trailing slash. A slash before the name
     * keeps /downloads/ and /banner-upload/ out of the match. */
    private static final Pattern AD_PATH = Pattern.compile(
        "/(?:ads?|banners?|popunder|sponsored)(?:/|\\.|$)"
            /* Also matched anywhere in the URL, so the big ad networks stay
             * blocked before the lists finish downloading on a fresh install. */
            + "|doubleclick|googleads|googlesyndication|adservice",
        Pattern.CASE_INSENSITIVE
    );

    /** True when the URL carries one of the common ad paths, whatever the host. */
    public static boolean isBlockedPath(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            return AD_PATH.matcher(url).find();
        } catch (Exception error) {
            return false;
        }
    }

    private final Context context;
    private final File hostsFile;
    /* Swapped wholesale, never mutated in place: the WebView IO thread reads it
     * on every request without a lock, so a list update can never stall a page
     * load halfway through 80k hosts. */
    private volatile Set<String> blockedHosts = Collections.emptySet();
    private final List<String> enabledListUrls = new ArrayList<>();
    private final List<String> failedListUrls = new ArrayList<>();
    private boolean loaded = false;

    public AdBlockManager(Context context, File directory) {
        this.context = context.getApplicationContext();
        this.hostsFile = new File(directory, FILE_NAME);
    }

    /**
     * Reads the cached hosts once; safe on every app boot. The bundled list is
     * only used when no cache exists: unioning it over the cache made every
     * filter-list toggle look ignored, because the shipped domains stayed
     * blocked whatever the user enabled.
     */
    public synchronized void loadListsFromDisk() {
        if (loaded) return;
        loaded = true;
        HashSet<String> hosts = new HashSet<>();
        String source = "cache";
        if (hostsFile.exists()) {
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(hostsFile), "UTF-8"))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String host = normalize(line);
                    if (host != null) hosts.add(host);
                }
            } catch (Exception ignored) {
            }
        }
        if (hosts.isEmpty()) {
            hosts = bundledList();
            source = "assets/" + BUNDLED_LIST;
        }
        blockedHosts = hosts;
        Log.d("AdBlock", "Parsed " + blockedHosts.size() + " hosts");
        Log.d("AdBlock", "Source: " + source);
        if (blockedHosts.isEmpty()) {
            /* An empty list blocks nothing and looks like a broken AdBlock
             * switch, so the reason has to reach the screen. */
            Log.e("AdBlock", "AdBlock list failed to load (0 hosts)");
            new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(context, "AdBlock list failed to load!", Toast.LENGTH_LONG).show());
        }
    }

    /* The cached hosts file only exists after the first successful update, so
     * the bundled list is what makes blocking work offline on a fresh install. */
    private HashSet<String> bundledList() {
        HashSet<String> hosts = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(context.getAssets().open(BUNDLED_LIST), "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String host = normalize(line);
                if (host != null) hosts.add(host);
            }
        } catch (Exception error) {
            Log.e("AdBlock", "Could not read " + BUNDLED_LIST, error);
        }
        return hosts;
    }

    public int size() {
        return blockedHosts.size();
    }

    public synchronized List<String> getEnabledListUrls() {
        return new ArrayList<>(enabledListUrls);
    }

    /** Lists that failed to download or produced no domains during the last update. */
    public synchronized List<String> getFailedListUrls() {
        return new ArrayList<>(failedListUrls);
    }

    /** True for the host and any parent domain listed in a hosts file. */
    public boolean isBlocked(String host) {
        if (host == null) return false;
        final Set<String> hosts = blockedHosts;
        if (hosts.isEmpty()) return false;
        /* ads.doubleclick.net is blocked by an entry for doubleclick.net: walk
         * the labels from the left so every parent is tested. www. is dropped
         * first, because a list may carry the bare domain only. */
        String lower = host.toLowerCase(Locale.US);
        if (lower.startsWith("www.")) lower = lower.substring(4);
        int start = 0;
        while (start < lower.length()) {
            if (hosts.contains(lower.substring(start))) return true;
            int dot = lower.indexOf('.', start);
            if (dot < 0) break;
            start = dot + 1;
        }
        return false;
    }

    /**
     * Downloads every list, replaces the cached hosts with their union and
     * writes the cache to disk. Blocks; call from a background thread. Returns
     * the number of hosts now active, or 0 when no list could be fetched.
     */
    public int updateLists(List<String> urls) {
        List<String> targets = new ArrayList<>();
        if (urls != null) {
            for (String url : urls) {
                if (url != null && !url.trim().isEmpty()) targets.add(url.trim());
            }
        }
        if (targets.isEmpty()) {
            /* No list enabled: keep the list shipped in the APK rather than
             * downloading lists the user did not select. */
            synchronized (this) {
                enabledListUrls.clear();
                failedListUrls.clear();
            }
            blockedHosts = bundledList();
            /* No cache, so the next boot takes the bundled branch too. */
            hostsFile.delete();
            return size();
        }
        synchronized (this) {
            enabledListUrls.clear();
            enabledListUrls.addAll(targets);
        }
        HashSet<String> fresh = new HashSet<>();
        List<String> failed = new ArrayList<>();
        for (String url : targets) {
            try {
                HashSet<String> fromList = download(url);
                if (fromList.isEmpty()) failed.add(url);
                else fresh.addAll(fromList);
            } catch (Exception error) {
                failed.add(url);
            }
        }
        synchronized (this) {
            failedListUrls.clear();
            failedListUrls.addAll(failed);
        }
        if (fresh.isEmpty()) return size();
        blockedHosts = fresh;
        save(fresh);
        return fresh.size();
    }

    private HashSet<String> download(String url) throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            HashSet<String> hosts = new HashSet<>();
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(connection.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String host = normalize(line);
                    if (host != null) hosts.add(host);
                }
            }
            return hosts;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /* Accepts hosts syntax ("0.0.0.0 ads.example.com"), plain domain lists and
     * AdBlock domain rules ("||ads.example.com^"), and rejects comments, cosmetic
     * rules, exception rules, IPs and local-only names. */
    private static String normalize(String line) {
        if (line == null) return null;
        String text = line.trim();
        if (text.isEmpty() || text.startsWith("#") || text.startsWith("!")) return null;
        /* Cosmetic (##, #@#) and exception (@@) rules are not domains; drop the
         * whole line before the '#' comment strip below eats their domain. */
        if (text.contains("##") || text.contains("#@#") || text.contains("@@")) return null;
        if (text.startsWith("||")) {
            text = text.substring(2);
            int caret = text.indexOf('^');
            if (caret >= 0) text = text.substring(0, caret);
        }
        int comment = text.indexOf('#');
        if (comment >= 0) text = text.substring(0, comment).trim();
        String[] parts = text.split("\\s+");
        if (parts.length == 0) return null;
        String host;
        if (parts.length >= 2) {
            String address = parts[0];
            boolean sinkhole = "0.0.0.0".equals(address) || "127.0.0.1".equals(address)
                || "::1".equals(address) || "::".equals(address);
            if (!sinkhole) return null;
            host = parts[1];
        } else {
            host = parts[0];
        }
        host = host.toLowerCase(Locale.US);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || host.indexOf('.') < 0) return null;
        if (host.contains("/") || host.contains(":") || host.contains("*")
            || host.contains("^") || host.contains("$")) return null;
        if (host.equals("localhost") || host.endsWith(".local") || host.endsWith(".localhost")) return null;
        if (host.matches("[0-9.]+")) return null;
        return host;
    }

    /* Written to a temporary file first, so a failed update can never leave a
     * half-written cache behind. */
    private void save(HashSet<String> hosts) {
        File temp = new File(hostsFile.getParentFile(), FILE_NAME + ".tmp");
        try (BufferedWriter writer = new BufferedWriter(
            new OutputStreamWriter(new FileOutputStream(temp), "UTF-8"))) {
            for (String host : hosts) {
                writer.write(host);
                writer.newLine();
            }
        } catch (Exception error) {
            temp.delete();
            return;
        }
        if (!temp.renameTo(hostsFile)) {
            hostsFile.delete();
            temp.renameTo(hostsFile);
        }
    }
}
