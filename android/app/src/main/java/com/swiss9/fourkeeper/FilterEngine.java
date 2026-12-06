package com.swiss9.fourkeeper;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * EasyList-style ad filter: network rules, element-hiding (cosmetic) rules and
 * the weekly list refresh.
 *
 * <p>Both lists are compiled once on a background executor into one immutable
 * {@link Snapshot}; every lookup afterwards is a keyword hash map hit plus a
 * few short pattern matches. {@link #isBlockedNetworkUrl} runs on WebView IO
 * threads, so nothing here blocks, and no pattern is compiled per request.</p>
 */
public final class FilterEngine {

    private static final String TAG = "4KeeperFilter";

    /** The official generated lists; the GitHub repo only holds their fragments. */
    private static final String[] LIST_URLS = {
        "https://easylist.to/easylist/easylist.txt",
        "https://easylist.to/easylist/easyprivacy.txt"
    };
    /** Shipped in the APK, so the first launch filters without any download. */
    private static final String[] LIST_ASSETS = {"easylist.txt", "easyprivacy.txt"};
    private static final String[] LIST_CACHE = {"filter_easylist.txt", "filter_easyprivacy.txt"};
    /** Site-scoped extras that ship with the APK and are never downloaded. */
    private static final String EXTRA_LIST = "4k-cosmetics.txt";
    /** A download smaller than this is an error page, not a list. */
    private static final long[] LIST_MIN_BYTES = {800_000L, 400_000L};
    /** A parse that yields fewer rules than this is treated as a broken list. */
    private static final int MIN_NETWORK_RULES = 20000;

    private static final long UPDATE_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000;
    private static final String PREFS = "filter_engine";
    private static final String PREF_LAST_UPDATE = "lastUpdate";

    /** Adblock Plus separator: everything that is not a letter, digit or _-.% */
    static final char SEP = '\u0001';

    private static final int T_SCRIPT = 1;
    private static final int T_IMAGE = 2;
    private static final int T_STYLESHEET = 4;
    private static final int T_XHR = 8;
    private static final int T_SUBDOCUMENT = 16;
    private static final int T_MEDIA = 32;
    private static final int T_FONT = 64;
    private static final int T_OTHER = 128;

    private static final int PARTY_ANY = 0;
    private static final int PARTY_THIRD = 1;
    private static final int PARTY_FIRST = 2;

    /** Longest URL that is worth matching; data: blobs are not ad requests. */
    private static final int MAX_URL_LENGTH = 4096;
    private static final int COSMETIC_CACHE_SIZE = 32;

    private static volatile FilterEngine instance;

    public static FilterEngine get(Context context) {
        FilterEngine local = instance;
        if (local != null) return local;
        synchronized (FilterEngine.class) {
            if (instance == null) instance = new FilterEngine(context.getApplicationContext());
            return instance;
        }
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final OkHttpClient http;
    private final AtomicBoolean loading = new AtomicBoolean(false);
    /** Swapped whole on every rebuild; readers never see a half-built engine. */
    private volatile Snapshot snapshot;
    /** Last load failure, shown by the in-app diagnostics readout. */
    private volatile String lastLoadError;
    /** Runs on the load thread after every snapshot swap; see {@link #load}. */
    private volatile Runnable onReady;
    private final Map<String, String> cosmeticCache =
        new LinkedHashMap<String, String>(8, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > COSMETIC_CACHE_SIZE;
            }
        };

    private FilterEngine(Context context) {
        this.context = context;
        this.prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.http = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();
    }

    /**
     * Parses the lists on {@code executor} and schedules the weekly refresh.
     * Called once from the plugin's initialize(), never from the UI thread.
     * {@code readyListener} runs on that same background thread after each
     * snapshot swap, so the caller can drop caches filled while rules were
     * still parsing.
     */
    public void load(Executor executor, Runnable readyListener) {
        if (!loading.compareAndSet(false, true)) return;
        onReady = readyListener;
        executor.execute(this::loadAndUpdate);
    }

    public boolean isReady() {
        return snapshot != null;
    }

    /* Read-only counters for the diagnostics readout: plain field reads. */
    public int networkRuleCount() {
        Snapshot snap = snapshot;
        return snap == null ? 0 : snap.networkCount;
    }

    public int cosmeticRuleCount() {
        Snapshot snap = snapshot;
        return snap == null ? 0 : snap.cosmeticCount;
    }

    public int exceptionRuleCount() {
        Snapshot snap = snapshot;
        return snap == null ? 0 : snap.exceptionCount;
    }

    public int genericRuleCount() {
        Snapshot snap = snapshot;
        return snap == null ? 0 : snap.generic.length;
    }

    /** Null when the last load finished cleanly. */
    public String lastLoadError() {
        return lastLoadError;
    }

    /* ------------------------------------------------------------------ */
    /* Network filtering                                                    */
    /* ------------------------------------------------------------------ */

    /** No rule matched: the request is none of the filter's business. */
    public static final int DECISION_NONE = 0;
    /** An {@code @@} exception matched: nothing may block this request. */
    public static final int DECISION_ALLOW = 1;
    public static final int DECISION_BLOCK = 2;

    /** Block test without a document host, so $domain/$third-party rules stay off. */
    public boolean isBlockedNetworkUrl(String url, String host, String resourceType) {
        return isBlockedNetworkUrl(url, host, resourceType, null);
    }

    /**
     * True when the request must be answered with 403. {@code documentHost} is
     * the page the request belongs to and is what {@code $domain=} and
     * {@code $third-party} are resolved against.
     */
    public boolean isBlockedNetworkUrl(String url, String host, String resourceType,
                                       String documentHost) {
        return decide(url, host, resourceType, documentHost, false) == DECISION_BLOCK;
    }

    /**
     * One ordered decision for a request: exceptions are checked before the
     * host list, the host list before the filter rules. {@code hostListed}
     * carries the caller's hosts-file verdict, which keeps that layer in
     * second place without a second pass over the rules.
     */
    public int networkDecision(String url, String host, String documentHost, boolean hostListed) {
        return decide(url, host, null, documentHost, hostListed);
    }

    private int decide(String url, String host, String resourceType, String documentHost,
                       boolean hostListed) {
        Snapshot snap = snapshot;
        if (snap == null || url == null || url.isEmpty()) {
            return hostListed ? DECISION_BLOCK : DECISION_NONE;
        }
        try {
            String raw = url.length() > MAX_URL_LENGTH ? url.substring(0, MAX_URL_LENGTH) : url;
            char[] norm = normalize(raw);
            int hostStart = hostStart(norm);
            int hostEnd = hostEnd(norm, hostStart);
            int type = inferredType(norm);
            if (type == 0 && resourceType != null) type = optionType(resourceType);
            String lowerHost = host == null ? "" : host.toLowerCase(Locale.ROOT);
            String docHost = documentHost == null ? "" : documentHost.toLowerCase(Locale.ROOT);

            ArrayList<Rule> candidates = new ArrayList<>(16);
            collect(snap, norm, candidates);
            for (int i = 0, n = snap.generic.length; i < n; i++) {
                Rule rule = snap.generic[i];
                if (rule.exception && rule.matches(norm, type, hostStart, hostEnd, lowerHost, docHost)) {
                    return DECISION_ALLOW;
                }
            }
            for (int i = 0, n = candidates.size(); i < n; i++) {
                Rule rule = candidates.get(i);
                if (rule.exception && rule.matches(norm, type, hostStart, hostEnd, lowerHost, docHost)) {
                    return DECISION_ALLOW;
                }
            }
            if (hostListed) return DECISION_BLOCK;
            for (int i = 0, n = candidates.size(); i < n; i++) {
                Rule rule = candidates.get(i);
                if (!rule.exception && rule.matches(norm, type, hostStart, hostEnd, lowerHost, docHost)) {
                    return DECISION_BLOCK;
                }
            }
            for (int i = 0, n = snap.generic.length; i < n; i++) {
                Rule rule = snap.generic[i];
                if (!rule.exception && rule.matches(norm, type, hostStart, hostEnd, lowerHost, docHost)) {
                    return DECISION_BLOCK;
                }
            }
            return DECISION_NONE;
        } catch (RuntimeException error) {
            /* Never let a malformed rule take down the WebView's IO thread. */
            Log.w(TAG, "Filter match failed for " + url, error);
            return hostListed ? DECISION_BLOCK : DECISION_NONE;
        }
    }

    /**
     * Keyword lookup: a rule's keyword is a literal substring of its pattern,
     * and a rule only enters the map when that keyword is a whole word of the
     * matching URL, so one hash lookup per URL word covers every filed rule.
     * The two percent of rules whose keyword can sit inside a word (after a
     * wildcard or at an open pattern edge) live in the small linear list.
     */
    private static void collect(Snapshot snap, char[] url, ArrayList<Rule> out) {
        int n = url.length;
        int i = 0;
        while (i < n) {
            if (!isAlnum(url[i])) {
                i++;
                continue;
            }
            int start = i;
            while (i < n && isAlnum(url[i])) i++;
            List<Rule> bucket = snap.network.get(new String(url, start, i - start));
            if (bucket != null) out.addAll(bucket);
        }
    }

    /* ------------------------------------------------------------------ */
    /* Cosmetic filtering                                                   */
    /* ------------------------------------------------------------------ */

    /**
     * The element-hiding CSS for a page host: generic selectors plus every
     * selector filed for the host or one of its parent domains, minus the
     * {@code #@#} exceptions that apply. Empty when nothing applies.
     */
    public String cosmeticCss(String domain) {
        Snapshot snap = snapshot;
        if (snap == null) return "";
        String host = domain == null ? "" : domain.toLowerCase(Locale.ROOT);
        synchronized (cosmeticCache) {
            String cached = cosmeticCache.get(host);
            if (cached != null) return cached;
        }
        List<String> chain = domainChain(host);
        Set<String> exceptions = null;
        for (String level : chain) {
            Set<String> found = snap.domainExceptions.get(level);
            if (found == null || found.isEmpty()) continue;
            if (exceptions == null) exceptions = new HashSet<>(found);
            else exceptions.addAll(found);
        }
        StringBuilder css = new StringBuilder(1 << 15);
        int inRule = 0;
        for (String selector : snap.genericCosmetic) {
            if (snap.genericExceptions.contains(selector)) continue;
            if (exceptions != null && exceptions.contains(selector)) continue;
            inRule = appendSelector(css, selector, inRule);
        }
        for (String level : chain) {
            List<String> selectors = snap.domainCosmetic.get(level);
            if (selectors == null) continue;
            for (int i = 0, n = selectors.size(); i < n; i++) {
                String selector = selectors.get(i);
                if (snap.genericExceptions.contains(selector)) continue;
                if (exceptions != null && exceptions.contains(selector)) continue;
                inRule = appendSelector(css, selector, inRule);
            }
        }
        if (inRule > 0) css.append("{display:none!important}");
        String result = css.toString();
        synchronized (cosmeticCache) {
            cosmeticCache.put(host, result);
        }
        return result;
    }

    /* Blink silently refuses to APPLY a style rule whose selector list is longer
     * than 8191 (the rule still shows up in cssRules, so nothing looks broken).
     * One rule for all ~13.7k EasyList selectors meant element hiding did nothing
     * on every large site. The chunks stay well under that limit. */
    private static final int SELECTORS_PER_RULE = 4000;

    /** Appends one selector, closing the current rule before it gets too long. */
    private static int appendSelector(StringBuilder css, String selector, int inRule) {
        if (inRule == SELECTORS_PER_RULE) {
            css.append("{display:none!important}");
            inRule = 0;
        }
        if (inRule > 0) css.append(',');
        css.append(selector);
        return inRule + 1;
    }

    /** "a.b.example.com" -> [a.b.example.com, b.example.com, example.com, com] */
    private static List<String> domainChain(String host) {
        ArrayList<String> chain = new ArrayList<>(4);
        String current = host == null ? "" : host;
        while (!current.isEmpty()) {
            chain.add(current);
            int dot = current.indexOf('.');
            if (dot < 0 || dot + 1 >= current.length()) break;
            current = current.substring(dot + 1);
        }
        return chain;
    }

    /* ------------------------------------------------------------------ */
    /* Loading and updating                                                 */
    /* ------------------------------------------------------------------ */

    /** A listener crash must never break list loading: log and carry on. */
    private void fireReady() {
        Runnable listener = onReady;
        if (listener == null) return;
        try {
            listener.run();
        } catch (RuntimeException error) {
            Log.w(TAG, "Filter engine ready listener failed", error);
        }
    }

    private void loadAndUpdate() {
        try {
            long started = System.currentTimeMillis();
            Snapshot built = parseAll(cachedOrBundled());
            lastLoadError = null;
            snapshot = built;
            fireReady();
            long elapsed = System.currentTimeMillis() - started;
            Log.i(TAG, "Filter engine: " + built.networkCount + " network rules, "
                + built.cosmeticCount + " cosmetic rules, " + built.exceptionCount
                + " exceptions, loaded in " + elapsed + " ms");
            if (elapsed > 1500) {
                Log.w(TAG, "Filter list parsing is slow on this device: " + elapsed + " ms");
            }
            if (System.currentTimeMillis() - prefs.getLong(PREF_LAST_UPDATE, 0) < UPDATE_INTERVAL_MS) {
                return;
            }
            if (!downloadLists()) {
                /* Offline or blocked: the current lists stay and the timestamp
                 * is untouched, so the next start tries again. */
                Log.i(TAG, "Filter list update skipped, keeping current lists");
                return;
            }
            long updateStarted = System.currentTimeMillis();
            Snapshot fresh = parseAll(cachedOrBundled());
            if (fresh.networkCount < MIN_NETWORK_RULES) {
                Log.w(TAG, "Downloaded lists look truncated (" + fresh.networkCount
                    + " rules), ignored");
                for (String name : LIST_CACHE) new File(context.getFilesDir(), name).delete();
                return;
            }
            snapshot = fresh;
            fireReady();
            prefs.edit().putLong(PREF_LAST_UPDATE, System.currentTimeMillis()).apply();
            Log.i(TAG, "Filter lists updated: " + fresh.networkCount + " network rules in "
                + (System.currentTimeMillis() - updateStarted) + " ms");
        } catch (Exception error) {
            lastLoadError = error.getClass().getSimpleName() + ": " + error.getMessage();
            Log.w(TAG, "Filter list load failed", error);
        } finally {
            loading.set(false);
        }
    }

    private List<InputStream> cachedOrBundled() {
        ArrayList<InputStream> sources = new ArrayList<>(3);
        for (int i = 0; i < LIST_ASSETS.length; i++) {
            sources.add(openSource(i));
        }
        try {
            sources.add(context.getAssets().open(EXTRA_LIST));
        } catch (IOException error) {
            Log.w(TAG, "Bundled extras missing: " + EXTRA_LIST);
        }
        return sources;
    }

    private InputStream openSource(int index) {
        File cached = new File(context.getFilesDir(), LIST_CACHE[index]);
        if (cached.isFile() && cached.length() >= LIST_MIN_BYTES[index]) {
            try {
                return new FileInputStream(cached);
            } catch (IOException ignored) {
                /* Fall through to the bundled copy. */
            }
        }
        try {
            return context.getAssets().open(LIST_ASSETS[index]);
        } catch (IOException error) {
            Log.e(TAG, "Bundled list missing: " + LIST_ASSETS[index], error);
            return null;
        }
    }

    /** Both files or nothing: a half-updated pair would drop a whole list. */
    private boolean downloadLists() {
        File[] targets = new File[LIST_URLS.length];
        File[] temps = new File[LIST_URLS.length];
        for (int i = 0; i < LIST_URLS.length; i++) {
            targets[i] = new File(context.getFilesDir(), LIST_CACHE[i]);
            temps[i] = new File(context.getFilesDir(), LIST_CACHE[i] + ".tmp");
        }
        try {
            for (int i = 0; i < LIST_URLS.length; i++) {
                long written = 0;
                Request request = new Request.Builder().url(LIST_URLS[i])
                    .header("User-Agent", "4Keeper/1.0 (Android)")
                    .build();
                try (Response response = http.newCall(request).execute()) {
                    if (!response.isSuccessful()) return false;
                    ResponseBody body = response.body();
                    if (body == null) return false;
                    try (InputStream in = body.byteStream();
                         OutputStream out = new FileOutputStream(temps[i])) {
                        byte[] buffer = new byte[16384];
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            out.write(buffer, 0, read);
                            written += read;
                        }
                    }
                }
                if (written < LIST_MIN_BYTES[i]) return false;
            }
            for (int i = 0; i < targets.length; i++) {
                if (!temps[i].renameTo(targets[i])) {
                    targets[i].delete();
                    if (!temps[i].renameTo(targets[i])) return false;
                }
            }
            return true;
        } catch (Exception error) {
            Log.w(TAG, "Filter list download failed: " + error.getMessage());
            return false;
        } finally {
            for (File temp : temps) {
                if (temp != null && temp.isFile()) temp.delete();
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Parsing                                                              */
    /* ------------------------------------------------------------------ */

    private Snapshot parseAll(List<InputStream> sources) {
        Builder builder = new Builder();
        for (InputStream in : sources) {
            if (in == null) continue;
            try (BufferedReader reader =
                     new BufferedReader(new InputStreamReader(in, "UTF-8"), 1 << 16)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty() || line.charAt(0) == '!' || line.charAt(0) == '[') continue;
                    builder.add(line);
                }
            } catch (IOException error) {
                Log.e(TAG, "Filter list read failed", error);
            }
        }
        return builder.build();
    }

    private static final class Builder {
        final HashMap<String, List<Rule>> network = new HashMap<>(1 << 17);
        final ArrayList<Rule> generic = new ArrayList<>();
        final Rule.Options options = new Rule.Options();
        final LinkedHashSet<String> genericCosmetic = new LinkedHashSet<>();
        final LinkedHashSet<String> genericExceptions = new LinkedHashSet<>();
        final HashMap<String, LinkedHashSet<String>> domainCosmetic = new HashMap<>();
        final HashMap<String, LinkedHashSet<String>> domainExceptions = new HashMap<>();
        int networkCount;
        int cosmeticCount;
        int exceptionCount;

        void add(String line) {
            int exception = line.indexOf("#@#");
            if (exception >= 0) {
                cosmetic(line.substring(0, exception), line.substring(exception + 3), true);
                return;
            }
            int hide = line.indexOf("##");
            if (hide >= 0) {
                String selector = line.substring(hide + 2);
                /* Snippet (+js(...)), procedural and platform-only rules are
                 * not plain CSS selectors, so they are dropped. */
                if (selector.isEmpty() || selector.charAt(0) == '+'
                    || selector.contains(":style(") || selector.contains(":has-text(")
                    || selector.contains(":matches-css") || selector.contains(":xpath(")
                    || selector.contains("##")) return;
                cosmetic(line.substring(0, hide), selector, false);
                return;
            }
            if (line.indexOf("#?#") >= 0 || line.indexOf("#$#") >= 0) return;
            Rule rule = Rule.parseNetwork(line, options);
            if (rule == null) return;
            if (rule.exception) exceptionCount++;
            else networkCount++;
            index(rule);
        }

        private void cosmetic(String domains, String selector, boolean exception) {
            if (selector.isEmpty() || selector.indexOf('{') >= 0 || selector.indexOf('}') >= 0) return;
            if (domains.isEmpty()) {
                if (exception) genericExceptions.add(selector);
                else genericCosmetic.add(selector);
                cosmeticCount++;
                return;
            }
            for (String entry : domains.split(",")) {
                String domain = entry.trim().toLowerCase(Locale.ROOT);
                /* "everywhere except x" would need a second pass; the rule is
                 * skipped rather than hiding elements where it must not. */
                if (domain.isEmpty() || domain.charAt(0) == '~' || domain.indexOf('.') < 0) continue;
                HashMap<String, LinkedHashSet<String>> target =
                    exception ? domainExceptions : domainCosmetic;
                LinkedHashSet<String> set = target.get(domain);
                if (set == null) {
                    set = new LinkedHashSet<>(4);
                    target.put(domain, set);
                }
                set.add(selector);
                cosmeticCount++;
            }
        }

        /** Routes the rule to the index that can find it again in one lookup. */
        private void index(Rule rule) {
            if (rule.keyword == null || !rule.indexed) {
                generic.add(rule);
                return;
            }
            List<Rule> bucket = network.get(rule.keyword);
            if (bucket == null) {
                bucket = new ArrayList<>(2);
                network.put(rule.keyword, bucket);
            }
            bucket.add(rule);
        }

        Snapshot build() {
            HashMap<String, List<String>> cosmetic = new HashMap<>(domainCosmetic.size());
            for (Map.Entry<String, LinkedHashSet<String>> entry : domainCosmetic.entrySet()) {
                cosmetic.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            HashMap<String, Set<String>> exceptions = new HashMap<>(domainExceptions.size());
            for (Map.Entry<String, LinkedHashSet<String>> entry : domainExceptions.entrySet()) {
                exceptions.put(entry.getKey(), entry.getValue());
            }
            return new Snapshot(network, generic.toArray(new Rule[0]),
                genericCosmetic.toArray(new String[0]), genericExceptions,
                cosmetic, exceptions, networkCount, cosmeticCount, exceptionCount);
        }
    }

    /* ------------------------------------------------------------------ */
    /* Data                                                                 */
    /* ------------------------------------------------------------------ */

    private static final class Snapshot {
        final Map<String, List<Rule>> network;
        final Rule[] generic;
        final String[] genericCosmetic;
        final Set<String> genericExceptions;
        final Map<String, List<String>> domainCosmetic;
        final Map<String, Set<String>> domainExceptions;
        final int networkCount;
        final int cosmeticCount;
        final int exceptionCount;

        Snapshot(Map<String, List<Rule>> network, Rule[] generic,
                 String[] genericCosmetic, Set<String> genericExceptions,
                 Map<String, List<String>> domainCosmetic, Map<String, Set<String>> domainExceptions,
                 int networkCount, int cosmeticCount, int exceptionCount) {
            this.network = network;
            this.generic = generic;
            this.genericCosmetic = genericCosmetic;
            this.genericExceptions = genericExceptions;
            this.domainCosmetic = domainCosmetic;
            this.domainExceptions = domainExceptions;
            this.networkCount = networkCount;
            this.cosmeticCount = cosmeticCount;
            this.exceptionCount = exceptionCount;
        }
    }

    private static final class Rule {
        final char[] pattern;
        final String keyword;
        /** Keyword is a whole word of any matching URL, so one lookup finds it. */
        final boolean indexed;
        final boolean domainAnchor;
        final boolean startAnchor;
        final boolean endAnchor;
        final boolean exception;
        final boolean plain;
        final int typeMask;
        /** Request kinds this rule explicitly excludes ($~script and friends). */
        final int notTypeMask;
        /** Pattern is nothing but wildcards, so its type is all it says. */
        final boolean wildcardOnly;
        /** $popup/$document/... only: never a sub-resource block. */
        final boolean nonNetwork;
        final int party;
        final String[] domains;
        final String[] notDomains;

        private Rule(char[] pattern, boolean exception, String keyword, boolean indexed,
                     boolean domainAnchor, boolean startAnchor, boolean endAnchor, boolean plain,
                     int typeMask, int notTypeMask, boolean wildcardOnly, boolean nonNetwork,
                     int party, String[] domains, String[] notDomains) {
            this.pattern = pattern;
            this.exception = exception;
            this.keyword = keyword;
            this.indexed = indexed;
            this.domainAnchor = domainAnchor;
            this.startAnchor = startAnchor;
            this.endAnchor = endAnchor;
            this.plain = plain;
            this.typeMask = typeMask;
            this.notTypeMask = notTypeMask;
            this.wildcardOnly = wildcardOnly;
            this.nonNetwork = nonNetwork;
            this.party = party;
            this.domains = domains;
            this.notDomains = notDomains;
        }

        /**
         * Parses one line in place. Only the keyword and a rule's $domain=
         * entries become strings, so 110k rules cost one char[] each.
         */
        static Rule parseNetwork(String line, Options scratch) {
            int from = 0;
            int to = line.length();
            while (from < to && line.charAt(from) <= ' ') from++;
            while (to > from && line.charAt(to - 1) <= ' ') to--;
            if (from >= to) return null;
            boolean exception = to - from > 2
                && line.charAt(from) == '@' && line.charAt(from + 1) == '@';
            if (exception) from += 2;
            if (from < to && line.charAt(from) == '/' && line.charAt(to - 1) == '/') {
                return null; /* /regex/ rules: too expensive per request. */
            }
            int optionsAt = -1;
            for (int i = from; i < to; i++) {
                if (line.charAt(i) == '$') {
                    optionsAt = i;
                    break;
                }
            }
            int bodyEnd = optionsAt < 0 ? to : optionsAt;
            if (bodyEnd <= from) return null;
            boolean domainAnchor = bodyEnd - from >= 2
                && line.charAt(from) == '|' && line.charAt(from + 1) == '|';
            boolean startAnchor = !domainAnchor && line.charAt(from) == '|';
            boolean endAnchor = line.charAt(bodyEnd - 1) == '|';
            int patternFrom = from + (domainAnchor ? 2 : (startAnchor ? 1 : 0));
            int patternTo = endAnchor ? bodyEnd - 1 : bodyEnd;
            if (patternTo <= patternFrom) return null;

            /* The keyword has to be a whole word of every URL the rule can
             * match, so only runs with a real delimiter on both sides qualify
             * (a pattern edge counts only when it is anchored). Choosing the
             * longest one keeps a rule out of buckets keyed by "app", "js" or
             * "com", which is what makes the lookup cheap. */
            int keywordAt = -1;
            int keywordLength = 0;
            for (int i = patternFrom; i < patternTo; ) {
                if (!isAlnum(line.charAt(i))) {
                    i++;
                    continue;
                }
                int runStart = i;
                while (i < patternTo && isAlnum(line.charAt(i))) i++;
                int runLength = i - runStart;
                if (runLength < 3 || runLength <= keywordLength) continue;
                boolean left = runStart == patternFrom
                    ? (domainAnchor || startAnchor)
                    : line.charAt(runStart - 1) != '*' && !isAlnum(line.charAt(runStart - 1));
                if (!left) continue;
                boolean right = runStart + runLength >= patternTo
                    ? endAnchor
                    : line.charAt(runStart + runLength) != '*'
                        && !isAlnum(line.charAt(runStart + runLength));
                if (!right) continue;
                keywordAt = runStart;
                keywordLength = runLength;
            }
            String keyword = null;
            boolean indexed = false;
            if (keywordAt >= 0) {
                keyword = line.substring(keywordAt, keywordAt + keywordLength);
                if (!isLowerCase(keyword)) keyword = keyword.toLowerCase(Locale.ROOT);
                indexed = true;
            }

            char[] pattern = new char[patternTo - patternFrom];
            boolean plain = true;
            boolean wildcardOnly = true;
            for (int i = patternFrom; i < patternTo; i++) {
                char c = line.charAt(i);
                if (c == '*') {
                    plain = false;
                    pattern[i - patternFrom] = '*';
                } else if (c == '^') {
                    plain = false;
                    pattern[i - patternFrom] = SEP;
                } else {
                    if (c >= 'A' && c <= 'Z') c += 32;
                    if (isAlnum(c)) wildcardOnly = false;
                    pattern[i - patternFrom] = isSeparator(c) ? SEP : c;
                }
            }
            if (optionsAt >= 0) scratch.read(line, optionsAt + 1, to);
            else scratch.reset();
            return new Rule(pattern, exception, keyword, indexed, domainAnchor, startAnchor,
                endAnchor, plain, scratch.typeMask, scratch.notTypeMask, wildcardOnly,
                scratch.nonNetwork, scratch.party, scratch.domains, scratch.notDomains);
        }

        private static boolean isLowerCase(String text) {
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c >= 'A' && c <= 'Z') return false;
            }
            return true;
        }

        boolean matches(char[] url, int type, int hostStart, int hostEnd,
                        String host, String documentHost) {
            /* `.com./$popup,domain=pornhub.com` is an EasyList popunder rule,
             * but matching it against sub-resources blocked every third-party
             * stylesheet, script and image on pornhub. A rule that names only
             * popup, document, websocket or a cosmetic option says nothing
             * about the requests the WebView hands us. */
            if (nonNetwork && typeMask == 0 && notTypeMask == 0) return false;
            /* The request kind is usually unknown: the WebView reports no type
             * and most URLs carry no extension. A typed rule still applies to
             * such a request, except when its pattern is only wildcards —
             * `*$ping,third-party` would otherwise block every extension-less
             * third-party request, videoplayback and API calls included. */
            if (typeMask != 0) {
                if (type != 0) {
                    if ((typeMask & type) == 0) return false;
                } else if (wildcardOnly) {
                    return false;
                }
            }
            /* $~media and friends: an unknown kind cannot prove the request is
             * what the rule excludes, so the rule applies. */
            if (notTypeMask != 0 && type != 0 && (notTypeMask & type) != 0) return false;
            if (party != PARTY_ANY) {
                boolean thirdParty = isThirdParty(host, documentHost);
                if (party == PARTY_THIRD && !thirdParty) return false;
                if (party == PARTY_FIRST && thirdParty) return false;
            }
            if (domains != null && !matchesDomain(domains, documentHost)) return false;
            if (notDomains != null && matchesDomain(notDomains, documentHost)) return false;

            int n = url.length;
            if (domainAnchor) {
                for (int i = hostStart; i < hostEnd; i++) {
                    if (i != hostStart && url[i - 1] != '.') continue;
                    if (matchAt(url, i, pattern, endAnchor)) return true;
                }
                return false;
            }
            if (startAnchor) return matchAt(url, 0, pattern, endAnchor);
            if (plain) {
                int from = 0;
                while (from <= n) {
                    int at = indexOf(url, pattern, from);
                    if (at < 0) return false;
                    if (!endAnchor || at + pattern.length == n) return true;
                    from = at + 1;
                }
                return false;
            }
            char first = pattern[0];
            for (int i = 0; i < n; i++) {
                if (first != '*' && first != SEP && url[i] != first) continue;
                if (matchAt(url, i, pattern, endAnchor)) return true;
            }
            return false;
        }

        /** The {@code $} options of one rule, read without splitting the line. */
        private static final class Options {
            int typeMask;
            int notTypeMask;
            boolean nonNetwork;
            int party = PARTY_ANY;
            String[] domains;
            String[] notDomains;

            void reset() {
                typeMask = 0;
                notTypeMask = 0;
                nonNetwork = false;
                party = PARTY_ANY;
                domains = null;
                notDomains = null;
            }

            /** $script adds a kind, $~script excludes it. */
            void type(int bit, boolean negated) {
                if (negated) notTypeMask |= bit;
                else typeMask |= bit;
            }

            void read(String line, int from, int to) {
                reset();
                int at = from;
                while (at < to) {
                    int comma = at;
                    while (comma < to && line.charAt(comma) != ',') comma++;
                    add(line, at, comma);
                    at = comma + 1;
                }
            }

            private void add(String line, int from, int to) {
                if (from >= to) return;
                boolean negated = line.charAt(from) == '~';
                if (negated) from++;
                int equals = -1;
                for (int i = from; i < to; i++) {
                    if (line.charAt(i) == '=') {
                        equals = i;
                        break;
                    }
                }
                int nameEnd = equals < 0 ? to : equals;
                if (is(line, from, nameEnd, "third-party")) {
                    party = negated ? PARTY_FIRST : PARTY_THIRD;
                } else if (is(line, from, nameEnd, "domain")) {
                    domains(line, equals + 1, to);
                } else if (is(line, from, nameEnd, "script")) {
                    type(T_SCRIPT, negated);
                } else if (is(line, from, nameEnd, "image")) {
                    type(T_IMAGE, negated);
                } else if (is(line, from, nameEnd, "stylesheet")) {
                    type(T_STYLESHEET, negated);
                } else if (is(line, from, nameEnd, "xmlhttprequest")) {
                    type(T_XHR, negated);
                } else if (is(line, from, nameEnd, "subdocument")) {
                    type(T_SUBDOCUMENT, negated);
                } else if (is(line, from, nameEnd, "media")) {
                    type(T_MEDIA, negated);
                } else if (is(line, from, nameEnd, "font")) {
                    type(T_FONT, negated);
                } else if (is(line, from, nameEnd, "object") || is(line, from, nameEnd, "other")
                    || is(line, from, nameEnd, "ping")) {
                    type(T_OTHER, negated);
                } else if (is(line, from, nameEnd, "popup")
                    || is(line, from, nameEnd, "document")
                    || is(line, from, nameEnd, "websocket")
                    || is(line, from, nameEnd, "elemhide")
                    || is(line, from, nameEnd, "generichide")
                    || is(line, from, nameEnd, "specifichide")
                    || is(line, from, nameEnd, "csp")) {
                    nonNetwork = true;
                }
            }

            private void domains(String line, int from, int to) {
                ArrayList<String> yes = new ArrayList<>(2);
                ArrayList<String> no = new ArrayList<>(2);
                int at = from;
                while (at <= to) {
                    int bar = at;
                    while (bar < to && line.charAt(bar) != '|') bar++;
                    if (bar > at) {
                        boolean negated = line.charAt(at) == '~';
                        String domain = line.substring(negated ? at + 1 : at, bar).trim()
                            .toLowerCase(Locale.ROOT);
                        if (!domain.isEmpty()) {
                            if (negated) no.add(domain);
                            else yes.add(domain);
                        }
                    }
                    at = bar + 1;
                }
                if (!yes.isEmpty()) domains = yes.toArray(new String[0]);
                if (!no.isEmpty()) notDomains = no.toArray(new String[0]);
            }

            private static boolean is(String line, int from, int to, String name) {
                if (to - from != name.length()) return false;
                for (int i = 0; i < name.length(); i++) {
                    if (line.charAt(from + i) != name.charAt(i)) return false;
                }
                return true;
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Matching helpers                                                     */
    /* ------------------------------------------------------------------ */

    /** Glob match with '*' wildcards and SEP standing for ABP's '^'. */
    private static boolean matchAt(char[] url, int start, char[] pattern, boolean requireEnd) {
        int p = 0;
        int u = start;
        int star = -1;
        int mark = 0;
        final int pn = pattern.length;
        final int un = url.length;
        while (true) {
            if (p == pn) {
                if (!requireEnd || u == un) return true;
            } else {
                char pc = pattern[p];
                if (pc == '*') {
                    star = p++;
                    mark = u;
                    continue;
                }
                if (u < un) {
                    if (pc == url[u]) {
                        p++;
                        u++;
                        continue;
                    }
                } else if (pc == SEP && p == pn - 1) {
                    /* A trailing '^' also matches the end of the URL. */
                    return true;
                }
            }
            if (star >= 0 && mark < un) {
                p = star + 1;
                u = ++mark;
                continue;
            }
            return false;
        }
    }

    private static int indexOf(char[] url, char[] pattern, int from) {
        int last = url.length - pattern.length;
        for (int i = Math.max(0, from); i <= last; i++) {
            int j = 0;
            while (j < pattern.length && url[i + j] == pattern[j]) j++;
            if (j == pattern.length) return i;
        }
        return -1;
    }

    private static char[] normalize(String url) {
        char[] out = new char[url.length()];
        for (int i = 0; i < out.length; i++) {
            char c = Character.toLowerCase(url.charAt(i));
            out[i] = isSeparator(c) ? SEP : c;
        }
        return out;
    }

    /** Where the host starts: after "scheme://", whose separators are all SEP. */
    private static int hostStart(char[] url) {
        for (int i = 0; i + 2 < url.length; i++) {
            if (url[i] == SEP && url[i + 1] == SEP && url[i + 2] == SEP) return i + 3;
        }
        return 0;
    }

    private static int hostEnd(char[] url, int from) {
        for (int i = from; i < url.length; i++) {
            if (url[i] == SEP) return i;
        }
        return url.length;
    }

    private static boolean isSeparator(char c) {
        return !((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
            || c == '_' || c == '-' || c == '.' || c == '%');
    }

    private static boolean isAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    /** What a URL's extension says about the resource; 0 when it says nothing. */
    private static int inferredType(char[] url) {
        int dot = -1;
        for (int i = url.length - 1; i > 0; i--) {
            if (url[i] == '.') {
                dot = i;
                break;
            }
        }
        if (dot < 0) return 0;
        int end = dot + 1;
        while (end < url.length && url[end] != SEP) end++;
        if (extIs(url, dot + 1, end, "js")) return T_SCRIPT;
        if (extIs(url, dot + 1, end, "css")) return T_STYLESHEET;
        if (extIs(url, dot + 1, end, "png") || extIs(url, dot + 1, end, "jpg")
            || extIs(url, dot + 1, end, "jpeg") || extIs(url, dot + 1, end, "gif")
            || extIs(url, dot + 1, end, "webp") || extIs(url, dot + 1, end, "svg")
            || extIs(url, dot + 1, end, "ico") || extIs(url, dot + 1, end, "bmp")) return T_IMAGE;
        if (extIs(url, dot + 1, end, "m3u8") || extIs(url, dot + 1, end, "mp4")
            || extIs(url, dot + 1, end, "webm") || extIs(url, dot + 1, end, "mp3")) return T_MEDIA;
        if (extIs(url, dot + 1, end, "woff") || extIs(url, dot + 1, end, "woff2")
            || extIs(url, dot + 1, end, "ttf")) return T_FONT;
        return 0;
    }

    private static boolean extIs(char[] url, int from, int to, String extension) {
        if (to - from != extension.length()) return false;
        for (int i = 0; i < extension.length(); i++) {
            if (url[from + i] != extension.charAt(i)) return false;
        }
        return true;
    }

    private static int optionType(String resourceType) {
        switch (resourceType) {
            case "script": return T_SCRIPT;
            case "image": return T_IMAGE;
            case "stylesheet": return T_STYLESHEET;
            case "xmlhttprequest": return T_XHR;
            case "subdocument": return T_SUBDOCUMENT;
            case "media": return T_MEDIA;
            case "font": return T_FONT;
            default: return 0;
        }
    }

    private static boolean isThirdParty(String host, String documentHost) {
        if (host == null || documentHost == null || host.isEmpty() || documentHost.isEmpty()) return false;
        return !baseDomain(host).equals(baseDomain(documentHost));
    }

    private static String baseDomain(String host) {
        int last = host.lastIndexOf('.');
        if (last <= 0) return host;
        int previous = host.lastIndexOf('.', last - 1);
        if (previous < 0) return host;
        return host.substring(previous + 1);
    }

    private static boolean matchesDomain(String[] domains, String documentHost) {
        if (documentHost == null || documentHost.isEmpty()) return false;
        for (String domain : domains) {
            if (documentHost.equals(domain) || documentHost.endsWith("." + domain)) return true;
        }
        return false;
    }
}
