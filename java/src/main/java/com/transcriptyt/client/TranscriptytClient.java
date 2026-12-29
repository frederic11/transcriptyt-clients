package com.transcriptyt.client;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Direct access to the Transcriptyt API. Every call uses your quota, so nothing is retried. The key
 * is sent only to the API URL; redirects are not followed.
 */
public final class TranscriptytClient {
  public static final String DEFAULT_API_URL = "https://api.transcriptyt.com";
  static final int MAX_LANGUAGES = 10;
  static final String KEY_VARIABLE = "TRANSCRIPTYT_API_KEY";
  private static final String SITE = "https://transcriptyt.com";
  private static final Pattern RETRY_AFTER = Pattern.compile("[0-9]{1,9}");

  private final String key;
  private final String url;
  private final Duration timeout;
  private final Transport transport;

  /** Uses the TRANSCRIPTYT_API_KEY environment variable. */
  public TranscriptytClient() {
    this(null, null, null, null);
  }

  public TranscriptytClient(String apiKey) {
    this(apiKey, null, null, null);
  }

  /** Every argument may be null for its default. The default key is TRANSCRIPTYT_API_KEY. */
  public TranscriptytClient(String apiKey, String apiUrl, Duration timeout, Transport transport) {
    this(apiKey, apiUrl, timeout, transport, System::getenv);
  }

  TranscriptytClient(
      String apiKey, String apiUrl, Duration timeout, Transport transport, Function<String, String> environment) {
    String given = apiKey != null ? apiKey : environment.apply(KEY_VARIABLE);
    key = given == null ? "" : given.strip();
    if (key.isEmpty()) {
      throw clientError(
          "MissingApiKey",
          "No Transcriptyt API key: pass one or set " + KEY_VARIABLE + ". Create a key at " + SITE + ".");
    }
    if (!key.matches("[\\x21-\\x7e]+")) {
      throw clientError("InvalidApiKey", "The Transcriptyt API key contains spaces or invalid characters.");
    }
    url = checkUrl((apiUrl == null ? DEFAULT_API_URL : apiUrl).strip());
    this.timeout = timeout == null ? Duration.ofSeconds(90) : timeout;
    this.transport = transport == null ? new JdkTransport() : transport;
  }

  /** A transcript, given a video ID or URL. */
  public Transcript fetch(String video, FetchOptions options) {
    return json("POST", "/api/v1/transcript", body(video, options, "json"), data ->
        new Transcript(
            text(data, "video_id"),
            text(data, "language"),
            text(data, "language_code"),
            (Boolean) data.get("is_generated"),
            items(data, "snippets").stream()
                .map(s -> new Snippet(text(s, "text"), number(s, "start"), number(s, "duration")))
                .toList(),
            "transcriptyt"));
  }

  public Transcript fetch(String video) {
    return fetch(video, FetchOptions.DEFAULT);
  }

  /** A transcript formatted by the API: "text" (with timestamps), "srt" or "webvtt". */
  public String fetchText(String video, String format, FetchOptions options) {
    return send("POST", "/api/v1/transcript", body(video, options, format)).body();
  }

  /** The transcripts that exist for a video. */
  public TranscriptList list(String video) {
    return json("GET", "/api/v1/transcript/" + requireVideoId(video) + "/list", null, data ->
        new TranscriptList(
            text(data, "video_id"),
            items(data, "transcripts").stream()
                .map(t -> new Track(
                    text(t, "language"),
                    text(t, "language_code"),
                    (Boolean) t.get("is_generated"),
                    (Boolean) t.get("is_translatable")))
                .toList(),
            "transcriptyt"));
  }

  /** The API's answer; whole numbers are Longs. */
  public Map<String, Object> videoMetadata(String video) {
    return json("GET", "/api/v1/metadata/" + requireVideoId(video), null, data -> {
      text(data, "video_id");
      return data;
    });
  }

  /** The API's answer for a UC... channel ID, an @handle or a channel URL. */
  public Map<String, Object> channelMetadata(String channel) {
    String ref = References.channel(channel).orElseThrow(() ->
        clientError("InvalidChannelRef", "Expected a UC... channel ID, an @handle or a channel URL."));
    return json("GET", "/api/v1/channel/" + ref, null, data -> {
      text(data, "channel_id");
      return data;
    });
  }

  static String requireVideoId(String video) {
    return References.videoId(video).orElseThrow(() ->
        clientError("InvalidVideoId", "Expected an 11-character YouTube video ID or a video URL."));
  }

  private static TranscriptException clientError(String code, String message) {
    return new TranscriptException(code, message, "client");
  }

  private static String checkUrl(String value) {
    try {
      URI uri = new URI(value);
      String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
      boolean local = scheme.equals("http")
          && uri.getHost() != null
          && List.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
      if (uri.getHost() != null && (scheme.equals("https") || local) && uri.getRawUserInfo() == null
          && uri.getRawQuery() == null && uri.getRawFragment() == null) {
        return value.replaceFirst("/+$", "");
      }
    } catch (URISyntaxException e) {
      // reported below, without the text of the URL
    }
    throw clientError(
        "InvalidApiUrl",
        "The API URL must be an https:// URL without credentials or a query (http:// is allowed for localhost only).");
  }

  private static Map<String, Object> body(String video, FetchOptions options, String format) {
    return Map.of(
        "video_id", requireVideoId(video),
        "languages", options.languages(),
        "transcript_type", options.type(),
        "preserve_formatting", options.preserveFormatting(),
        "format", format);
  }

  // These throw ClassCastException or NullPointerException when the answer has another shape.
  private static String text(Map<String, Object> data, String name) {
    return java.util.Objects.requireNonNull((String) data.get(name));
  }

  private static double number(Map<String, Object> data, String name) {
    return ((Number) data.get(name)).doubleValue();
  }

  private static List<Map<String, Object>> items(Map<String, Object> data, String name) {
    return ((List<?>) data.get(name)).stream().map(Json::object).toList();
  }

  private <T> T json(String method, String path, Map<String, Object> body, Function<Map<String, Object>, T> read) {
    Transport.Response response = send(method, path, body);
    try {
      return read.apply(Json.parseObject(response.body()));
    } catch (ClassCastException | NullPointerException e) {
      throw new TranscriptException(
          "InvalidResponse", "Transcriptyt sent an answer this client cannot read.", "transcriptyt",
          response.status(), null, null, response.headers().get("x-request-id"), null);
    }
  }

  private Transport.Response send(String method, String path, Map<String, Object> body) {
    Map<String, String> headers = new java.util.HashMap<>(Map.of(
        "Authorization", "Bearer " + key,
        "Accept", "application/json, text/*;q=0.9",
        "User-Agent", "transcriptyt-client-java/0.1.0"));
    if (body != null) headers.put("Content-Type", "application/json");
    Transport.Response response =
        exchange(transport, method, url + path, headers, body, timeout, "Transcriptyt", "transcriptyt");
    if (response.status() < 200 || response.status() > 299) throw httpError(response);
    return response;
  }

  /** The text of network errors is left out: it can hold proxy credentials. */
  static Transport.Response exchange(
      Transport transport, String method, String url, Map<String, String> headers, Map<String, Object> body,
      Duration timeout, String who, String source) {
    try {
      return transport.send(
          method, url, headers, body == null ? null : Json.write(body), timeout, source.equals("youtube"));
    } catch (HttpTimeoutException e) {
      throw new TranscriptException("Timeout", who + " did not answer in time.", source);
    } catch (IOException e) {
      throw new TranscriptException(
          "NetworkError", "Could not reach " + who + " (" + e.getClass().getSimpleName() + ").", source);
    }
  }

  private TranscriptException httpError(Transport.Response response) {
    Map<String, Object> data = Json.parseObject(response.body());
    int status = response.status();
    String code = field(data, "error", "HttpError");
    String upgradeUrl = field(data, "upgrade_url", null);
    String header = response.headers().getOrDefault("retry-after", "").strip();
    Integer retryAfter = RETRY_AFTER.matcher(header).matches() ? Integer.valueOf(header) : null;
    String message =
        "Transcriptyt answered " + status + " " + code + ": " + field(data, "message", "no details given.");
    if (status == 401) message += " Check " + KEY_VARIABLE + ", or create a new key at " + SITE + ".";
    if (retryAfter != null) message += " Retry after " + retryAfter + " seconds.";
    if (status == 429 && !code.equals("TooManyFailedAuthentications")) {
      message += " Higher limits: " + (upgradeUrl == null ? SITE + "/pricing" : upgradeUrl);
    }
    return new TranscriptException(
        code, message, "transcriptyt", status, retryAfter, upgradeUrl, response.headers().get("x-request-id"), null);
  }

  private String field(Map<String, Object> data, String name, String otherwise) {
    if (data == null || !(data.get(name) instanceof String value)) return otherwise;
    String clean = value.replace(key, "[redacted]");
    return clean.length() <= 500 ? clean : clean.substring(0, 500);
  }
}
