package com.swiss9.fourkeeper;

import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.RequestBody;

/**
 * The extractor for the sites yt-dlp can no longer open on its own: YouTube,
 * SoundCloud, PeerTube, Bandcamp and MediaCCC. NewPipeExtractor talks to those
 * services' own APIs and hands back direct stream URLs, which is exactly what
 * both the picker and the player need.
 *
 * <p>Formats are shaped like the yt-dlp ones (id, ext, resolution, size, video,
 * audio, abr) so a single sheet can list both sources; the direct URL and mime
 * ride along and are kept in {@link #PICKS} for the download that follows.
 * Everything here is synchronous: the plugin calls it from its download
 * executor, never from the UI thread.</p>
 */
public final class NewPipeDownloader {

    /** The extractor compiled into this APK; compared by "Check for Updates". */
    public static final String VERSION = "v0.27.1";

    private static final String TAG = "NewPipe";
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Pixel 7) "
        + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private static final OkHttpClient HTTP = new OkHttpClient();
    /* Size probes are one HEAD per row and must not add to the sheet's wait:
     * four seconds is enough for a stream server, then the row shows no size. */
    private static final OkHttpClient SIZE_HTTP = HTTP.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build();

    /** format id -> the pick that produced it (direct URL, mime, ext). */
    private static final Map<String, JSONObject> PICKS = new ConcurrentHashMap<>();
    /** page URL -> the best stream to save, muxed first. */
    private static final Map<String, JSONObject> BEST = new ConcurrentHashMap<>();
    /** page URL -> a muxed stream ExoPlayer can play with sound. */
    private static final Map<String, String> PLAYABLE = new ConcurrentHashMap<>();
    /** page URL -> its highest-abr audio stream, to pair with a video-only pick. */
    private static final Map<String, JSONObject> AUDIO = new ConcurrentHashMap<>();
    /** page URL -> every audio stream, so a container can pick a fitting one. */
    private static final Map<String, JSONArray> AUDIOS = new ConcurrentHashMap<>();
    /** stream URL -> the size its server reported; never probed twice. */
    private static final Map<String, Long> SIZES = new ConcurrentHashMap<>();

    private static volatile boolean ready;

    private NewPipeDownloader() {
    }

    /* NewPipe fetches every page through a Downloader of its own, so it needs
     * one before anything else works. */
    private static synchronized void init() {
        if (ready) return;
        NewPipe.init(new OkHttpDownloader(), Localization.DEFAULT);
        ready = true;
    }

    /** The only sites routed to NewPipe. Everything else goes straight to
     * yt-dlp: the extractor lookup is cheap, but a site it has no service for
     * only ever costs a miss before the fallback runs. */
    private static final String[] SITES = {
        "youtube.com", "youtu.be", "soundcloud.com", "bandcamp.com", "media.ccc.de"
    };

    /**
     * True when this URL is one of the services NewPipeExtractor speaks to.
     * Checked by host first, so a random site never pays for an extractor init.
     */
    public static boolean isSupported(String url) {
        if (url == null || !url.startsWith("http")) return false;
        String host = Uri.parse(url).getHost();
        if (host == null || !listed(host.toLowerCase(Locale.US))) return false;
        try {
            init();
            return NewPipe.getServiceByUrl(url) != null;
        } catch (Exception unsupported) {
            return false;
        }
    }

    private static boolean listed(String host) {
        for (String site : SITES) {
            if (host.equals(site) || host.endsWith("." + site)) return true;
        }
        /* PeerTube has no single domain: every instance runs on its own. */
        return host.contains("peertube");
    }

    /**
     * Every stream of the page as picker formats. Throws when the site answers
     * with nothing usable (age gate, region block, broken extractor), which is
     * the caller's signal to fall back to yt-dlp.
     */
    public static JSONArray extractStreams(String url) throws Exception {
        init();
        StreamInfo info = StreamInfo.getInfo(url);
        JSONArray formats = new JSONArray();

        int index = 0;
        JSONObject bestMuxed = null;
        JSONObject bestAny = null;
        int bestHeight = -1;

        List<VideoStream> videos = new ArrayList<>(info.getVideoStreams());
        videos.addAll(info.getVideoOnlyStreams());
        for (VideoStream stream : videos) {
            JSONObject pick = describe("np" + index++, stream.getUrl(), stream.getContent(),
                stream.getResolution(), true, !stream.isVideoOnly(),
                stream.getFormat() == null ? "video" : stream.getFormat().name(), 0);
            if (pick == null) continue;
            formats.put(pick);
            int height = heightOf(pick);
            if (bestAny == null) bestAny = pick;
            /* A muxed stream is the only one that plays with sound, so it wins
             * the "best" slot over a higher video-only one. */
            if (!stream.isVideoOnly() && height > bestHeight) {
                bestHeight = height;
                bestMuxed = pick;
            }
        }
        JSONObject bestAudio = null;
        int bestAbr = -1;
        JSONArray audios = new JSONArray();
        for (AudioStream stream : info.getAudioStreams()) {
            JSONObject pick = describe("np" + index++, stream.getUrl(), stream.getContent(),
                "audio only", false, true,
                stream.getFormat() == null ? "audio" : stream.getFormat().name(),
                stream.getAverageBitrate());
            if (pick == null) continue;
            formats.put(pick);
            audios.put(pick);
            if (stream.getAverageBitrate() > bestAbr) {
                bestAbr = stream.getAverageBitrate();
                bestAudio = pick;
            }
        }
        if (bestAudio != null) {
            AUDIO.put(url, bestAudio);
            AUDIOS.put(url, audios);
        }

        JSONObject best = bestMuxed != null ? bestMuxed : bestAny;
        if (best != null) BEST.put(url, best);
        if (bestMuxed != null) PLAYABLE.put(url, bestMuxed.optString("url", ""));
        Log.d(TAG, "extracted " + formats.length() + " streams for " + url
            + (bestMuxed == null ? " (no muxed stream)" : ""));
        return formats;
    }

    /**
     * The pick behind a format id, or the page's best stream when the sheet sent
     * "best"/nothing. Null means this id is not NewPipe's and yt-dlp owns it.
     */
    public static JSONObject pick(String pageUrl, String formatId) {
        if (formatId != null && PICKS.containsKey(formatId)) return PICKS.get(formatId);
        if (formatId == null || formatId.isEmpty() || "best".equals(formatId)) {
            return BEST.get(pageUrl);
        }
        return null;
    }

    /** A direct URL the player can open with sound, or null. */
    public static String playUrl(String pageUrl) {
        String url = PLAYABLE.get(pageUrl);
        return url == null || url.isEmpty() ? null : url;
    }

    /**
     * The highest-abr audio stream of the page, or null when it has none. A
     * video-only pick has to be paired with this before it is saved, otherwise
     * the file lands silent.
     */
    public static String bestAudioUrl(String pageUrl) {
        JSONObject audio = pageUrl == null ? null : AUDIO.get(pageUrl);
        return audio == null ? null : audio.optString("url", "");
    }

    /**
     * The audio that fits {@code container} best ("mp4" or "webm"), highest abr
     * first, falling back to the overall best. Two streams can only be muxed
     * into one file when they share a container, so the caller asks for the
     * container its video track needs.
     */
    public static String bestAudioUrl(String pageUrl, String container) {
        JSONArray audios = pageUrl == null ? null : AUDIOS.get(pageUrl);
        JSONObject chosen = null;
        if (audios != null && container != null) {
            for (int i = 0; i < audios.length(); i++) {
                JSONObject audio = audios.optJSONObject(i);
                if (audio == null || !fitsContainer(container, audio.optString("ext"))) continue;
                if (chosen == null || audio.optInt("abr") > chosen.optInt("abr")) chosen = audio;
            }
        }
        if (chosen == null) chosen = pageUrl == null ? null : AUDIO.get(pageUrl);
        return chosen == null ? null : chosen.optString("url", "");
    }

    /* AAC rides in an MP4 container as .m4a, Opus in a WebM one as .webm/.ogg. */
    private static boolean fitsContainer(String container, String audioExt) {
        if ("mp4".equals(container)) return "m4a".equals(audioExt) || "mp4".equals(audioExt);
        return "webm".equals(audioExt) || "ogg".equals(audioExt);
    }

    /* One format row, with the direct URL kept aside for the download that
     * follows the picker. */
    private static JSONObject describe(String id, String url, String mime, String resolution,
                                       boolean video, boolean audio, String codec, int abr) {
        if (url == null || url.isEmpty()) return null;
        String type = mime == null || mime.isEmpty()
            ? (video ? "video/mp4" : "audio/mp4") : mime;
        String name = codec == null ? "" : codec.toLowerCase(Locale.US);
        JSONObject format = new JSONObject();
        try {
            format.put("id", id);
            format.put("ext", extOf(type));
            format.put("resolution", resolution == null ? "" : resolution);
            format.put("size", sizeOf(url));
            format.put("video", video);
            format.put("audio", audio);
            format.put("vcodec", video ? name : "none");
            format.put("acodec", audio ? name : "none");
            format.put("abr", abr);
            format.put("url", url);
            format.put("mime", type);
            format.put("source", "newpipe");
            PICKS.put(id, format);
        } catch (JSONException error) {
            Log.w(TAG, "Could not describe a stream", error);
            return null;
        }
        return format;
    }

    /* "1080p" and "720p60" both start with the height. */
    private static int heightOf(JSONObject format) {
        String resolution = format.optString("resolution", "");
        int end = 0;
        while (end < resolution.length() && Character.isDigit(resolution.charAt(end))) end++;
        try {
            return end == 0 ? 0 : Integer.parseInt(resolution.substring(0, end));
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    /**
     * The size the sheet shows for a row. Cached per stream URL so a reopened
     * picker costs no request; runs on the extractor's worker thread only.
     */
    private static long sizeOf(String url) {
        Long cached = SIZES.get(url);
        if (cached != null) return cached;
        long size = probeSize(url);
        if (size > 0) SIZES.put(url, size);
        return size < 0 ? 0 : size;
    }

    /* HEAD first; stream servers that refuse it (403/404) still answer a one
     * byte ranged GET, whose Content-Range carries the total. */
    private static long probeSize(String url) {
        okhttp3.Request head = new okhttp3.Request.Builder().url(url)
            .head().header("User-Agent", USER_AGENT).build();
        try (okhttp3.Response response = SIZE_HTTP.newCall(head).execute()) {
            if (response.isSuccessful()) {
                long size = parseLong(response.header("Content-Length"));
                if (size > 0) return size;
            }
        } catch (Exception ignored) {
        }
        okhttp3.Request ranged = new okhttp3.Request.Builder().url(url)
            .header("Range", "bytes=0-0").header("User-Agent", USER_AGENT).build();
        try (okhttp3.Response response = SIZE_HTTP.newCall(ranged).execute()) {
            String range = response.header("Content-Range");
            int slash = range == null ? -1 : range.indexOf('/');
            /* "bytes 0-0/1234" — "*" means the server kept the size to itself. */
            return slash < 0 ? -1L : parseLong(range.substring(slash + 1));
        } catch (Exception noSize) {
            return -1L;
        }
    }

    private static long parseLong(String value) {
        if (value == null) return -1L;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException error) {
            return -1L;
        }
    }

    private static String extOf(String mime) {
        String type = mime == null ? "" : mime.toLowerCase(Locale.US);
        if (type.contains("webm")) return "webm";
        if (type.contains("mpeg") || type.contains("mp3")) return "mp3";
        if (type.contains("ogg") || type.contains("opus")) return "ogg";
        if (type.contains("flac")) return "flac";
        if (type.contains("m4a") || type.startsWith("audio/")) return "m4a";
        return "mp4";
    }

    /** NewPipe's HTTP layer: the extractor only knows how to ask, this answers. */
    private static final class OkHttpDownloader extends Downloader {
        @Override
        public Response execute(Request request) throws IOException {
            okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url(request.url());
            byte[] data = request.dataToSend();
            String method = request.httpMethod() == null ? "GET" : request.httpMethod();
            if ("POST".equalsIgnoreCase(method)) {
                String type = "application/json";
                for (Map.Entry<String, List<String>> header : request.headers().entrySet()) {
                    if ("content-type".equalsIgnoreCase(header.getKey()) && !header.getValue().isEmpty()) {
                        type = header.getValue().get(0);
                    }
                }
                builder.post(RequestBody.create(
                    MediaType.parse(type), data == null ? new byte[0] : data));
            } else if ("HEAD".equalsIgnoreCase(method)) {
                builder.head();
            }
            for (Map.Entry<String, List<String>> header : request.headers().entrySet()) {
                for (String value : header.getValue()) {
                    try {
                        builder.addHeader(header.getKey(), value);
                    } catch (IllegalArgumentException invalidHeader) {
                        Log.d(TAG, "Skipped header " + header.getKey());
                    }
                }
            }
            /* Sites serve the mobile player to a phone user agent and refuse the
             * extractor's default one. */
            builder.header("User-Agent", USER_AGENT);
            try (okhttp3.Response response = HTTP.newCall(builder.build()).execute()) {
                Map<String, List<String>> headers = new LinkedHashMap<>(response.headers().toMultimap());
                String body = response.body() == null ? "" : response.body().string();
                return new Response(response.code(), response.message(), headers, body,
                    response.request().url().toString());
            }
        }
    }
}
