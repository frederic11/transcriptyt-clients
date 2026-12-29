package com.transcriptyt.client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Fetches captions straight from YouTube, the way youtube-transcript-api for Python does (MIT, <a
 * href="https://github.com/jdepoix/youtube-transcript-api">jdepoix/youtube-transcript-api</a>).
 *
 * <p>With {@link Builder#fallback}, a request YouTube blocks is repeated through the Transcriptyt
 * API. That sends the video ID and options there and uses your quota. Without it, nothing is ever
 * sent to Transcriptyt, even if an API key is set.
 */
public final class YouTubeTranscripts {
  private static final String YOUTUBE = "https://www.youtube.com";
  private static final Map<String, Object> CONTEXT =
      Map.of("client", Map.of("clientName", "ANDROID", "clientVersion", "20.10.38"));
  private static final String CONSENT_FORM = "action=\"https://consent.youtube.com/s\"";
  private static final Pattern CONSENT_VALUE =
      Pattern.compile("name=\"v\" value=\"([\\x21\\x23-\\x3a\\x3c-\\x7e]+)\"");
  private static final Pattern INNERTUBE_KEY = Pattern.compile("\"INNERTUBE_API_KEY\":\\s*\"([a-zA-Z0-9_-]+)\"");
  private static final Pattern ANY_TAG = Pattern.compile("<[^>]*>");
  private static final Pattern OTHER_TAG =
      Pattern.compile("</?(?!/?(?:strong|em|b|i|mark|small|del|ins|sub|sup)\\b).*?\\b>", Pattern.CASE_INSENSITIVE);
  private static final Pattern CUE = Pattern.compile("<text\\b([^>]*?)(?:/>|>(.*?)</text>)", Pattern.DOTALL);
  private static final Pattern START = Pattern.compile("\\bstart=\"([^\"]*)\"");
  private static final Pattern DURATION = Pattern.compile("\\bdur=\"([^\"]*)\"");
  private static final Pattern ENTITY = Pattern.compile("&(?:#(\\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|([a-z]+));");
  private static final Map<String, String> ENTITIES =
      Map.of("amp", "&", "lt", "<", "gt", ">", "quot", "\"", "apos", "'", "nbsp", "\u00a0");
  private static final String BLOCKED =
      "YouTube is blocking requests from this IP address. Pass a JdkTransport with a proxy, or continue through the "
          + "paid Transcriptyt API with fallback(true) and TRANSCRIPTYT_API_KEY (https://transcriptyt.com).";

  private final Transport transport;
  private final Duration timeout;
  private final Consumer<FallbackEvent> onFallback;
  private final TranscriptytClient client;

  /** Fetches from YouTube only. */
  public YouTubeTranscripts() {
    this(new Builder());
  }

  private YouTubeTranscripts(Builder builder) {
    transport = builder.transport == null ? new JdkTransport() : builder.transport;
    timeout = builder.timeout;
    onFallback = builder.onFallback;
    client = builder.fallback
        ? new TranscriptytClient(
            builder.apiKey, builder.apiUrl, builder.apiTimeout, builder.apiTransport, builder.environment)
        : null;
  }

  public static Builder builder() {
    return new Builder();
  }

  public static final class Builder {
    private boolean fallback;
    private Consumer<FallbackEvent> onFallback = event -> {};
    private String apiKey;
    private String apiUrl;
    private Duration apiTimeout;
    private Transport apiTransport;
    private Transport transport;
    private Duration timeout = Duration.ofSeconds(30);
    private Function<String, String> environment = System::getenv;

    private Builder() {}

    /** Continue through the Transcriptyt API when YouTube blocks a request. Uses your quota. Default false. */
    public Builder fallback(boolean value) {
      fallback = value;
      return this;
    }

    /** Called before each fallback request. Throw to stop it. */
    public Builder onFallback(Consumer<FallbackEvent> value) {
      onFallback = value;
      return this;
    }

    /** Key for the fallback. Default: the TRANSCRIPTYT_API_KEY environment variable. */
    public Builder apiKey(String value) {
      apiKey = value;
      return this;
    }

    public Builder apiUrl(String value) {
      apiUrl = value;
      return this;
    }

    public Builder apiTimeout(Duration value) {
      apiTimeout = value;
      return this;
    }

    /** Sends the requests to Transcriptyt. */
    public Builder apiTransport(Transport value) {
      apiTransport = value;
      return this;
    }

    /** Sends the requests to YouTube, for example through a proxy. */
    public Builder transport(Transport value) {
      transport = value;
      return this;
    }

    /** Time limit per YouTube request. Default 30 s. */
    public Builder timeout(Duration value) {
      timeout = value;
      return this;
    }

    Builder environment(Function<String, String> value) {
      environment = value;
      return this;
    }

    public YouTubeTranscripts build() {
      return new YouTubeTranscripts(this);
    }
  }

  private record DirectTrack(Track track, String url) {}

  /** The transcript of a video, given its ID or URL. */
  public Transcript fetch(String video, FetchOptions options) {
    String id = TranscriptytClient.requireVideoId(video);
    return withFallback(id, "fetch", () -> fetchDirect(id, options), () -> {
      List<String> languages =
          options.languages().stream().distinct().limit(TranscriptytClient.MAX_LANGUAGES).toList();
      return client.fetch(id, new FetchOptions(languages, options.type(), options.preserveFormatting()));
    });
  }

  public Transcript fetch(String video) {
    return fetch(video, FetchOptions.DEFAULT);
  }

  /** The caption tracks of a video, given its ID or URL. */
  public TranscriptList list(String video) {
    String id = TranscriptytClient.requireVideoId(video);
    return withFallback(
        id,
        "list",
        () -> new TranscriptList(
            id, tracks(id, new HashMap<>()).stream().map(DirectTrack::track).toList(), "youtube"),
        () -> client.list(id));
  }

  private <T> T withFallback(String id, String operation, Supplier<T> direct, Supplier<T> paid) {
    TranscriptException block;
    try {
      return direct.get();
    } catch (TranscriptException e) {
      if (client == null || !(e.code().equals("IpBlocked") || e.code().equals("RequestBlocked"))) throw e;
      block = e;
    }
    onFallback.accept(new FallbackEvent(id, operation, block.code()));
    try {
      return paid.get();
    } catch (TranscriptException e) {
      throw new TranscriptException(
          e.code(),
          "YouTube blocked the direct request, and the Transcriptyt fallback failed. " + e.getMessage(),
          e.source(), e.status(), e.retryAfter(), e.upgradeUrl(), e.requestId(), block);
    }
  }

  private Transcript fetchDirect(String id, FetchOptions options) {
    Map<String, String> headers = new HashMap<>();
    List<DirectTrack> tracks = tracks(id, headers);
    String type = options.type();
    DirectTrack found = options.languages().stream()
        .flatMap(code -> tracks.stream() // manual ones come first
            .filter(t -> t.track().languageCode().equals(code))
            .filter(t -> type.equals("any") || t.track().isGenerated() == type.equals("generated")))
        .findFirst()
        .orElseThrow(() -> error(
            "NoTranscriptFound",
            "No " + (type.equals("any") ? "" : type + " ") + "transcript in: " + String.join(", ", options.languages())
                + ". Available: " + tracks.stream()
                    .map(t -> t.track().languageCode() + (t.track().isGenerated() ? " (auto-generated)" : ""))
                    .collect(Collectors.joining(", ")) + "."));
    if (found.url().contains("&exp=xpe")) {
      throw error("PoTokenRequired", "YouTube requires a PO token for this video's captions.");
    }
    String body = request("GET", found.url(), headers, null);
    if (body.isBlank()) throw error("RequestBlocked", BLOCKED); // how YouTube answers a soft-blocked download
    Track track = found.track();
    return new Transcript(
        id, track.language(), track.languageCode(), track.isGenerated(),
        parseCaptions(body, options.preserveFormatting()), "youtube");
  }

  /** Manual tracks first. {@code headers} receives the consent cookie, if there is one. */
  private List<DirectTrack> tracks(String id, Map<String, String> headers) {
    String html = watchPage(id, headers);
    Matcher key = INNERTUBE_KEY.matcher(html);
    if (!key.find()) {
      throw html.contains("class=\"g-recaptcha\"") ? error("IpBlocked", BLOCKED) : unparsable();
    }
    Map<String, Object> player = Json.parseObject(request(
        "POST", YOUTUBE + "/youtubei/v1/player?key=" + key.group(1), headers,
        Map.of("context", CONTEXT, "videoId", id)));
    if (player == null) throw unparsable();
    assertPlayable(player.get("playabilityStatus"));
    Object found = Json.get(player, "captions", "playerCaptionsTracklistRenderer", "captionTracks");
    if (found == null) throw error("TranscriptsDisabled", "Captions are disabled for this video.");
    if (!(found instanceof List<?> list)) throw unparsable();
    List<DirectTrack> manual = new ArrayList<>();
    List<DirectTrack> generated = new ArrayList<>();
    for (Object data : list) {
      if (!(Json.get(data, "languageCode") instanceof String code) || !(Json.get(data, "baseUrl") instanceof String url)) {
        throw unparsable();
      }
      Object language = Json.get(data, "name", "runs", 0, "text");
      if (language == null) language = Json.get(data, "name", "simpleText");
      boolean isGenerated = "asr".equals(Json.get(data, "kind"));
      Track track = new Track(
          language == null ? code : language.toString(), code, isGenerated,
          Boolean.TRUE.equals(Json.get(data, "isTranslatable")));
      (isGenerated ? generated : manual).add(new DirectTrack(track, url.replace("&fmt=srv3", "")));
    }
    manual.addAll(generated);
    return manual;
  }

  private String watchPage(String id, Map<String, String> headers) {
    String url = YOUTUBE + "/watch?v=" + id;
    String html = request("GET", url, headers, null);
    if (!html.contains(CONSENT_FORM)) return html;
    Matcher value = CONSENT_VALUE.matcher(html);
    if (value.find()) {
      headers.put("Cookie", "CONSENT=YES+" + value.group(1));
      html = request("GET", url, headers, null);
      if (!html.contains(CONSENT_FORM)) return html;
    }
    throw error("ConsentCookieFailed", "YouTube's cookie consent page could not be passed.");
  }

  private static void assertPlayable(Object playability) {
    Object status = Json.get(playability, "status");
    if (status == null || status.equals("OK")) return;
    String reason = Json.get(playability, "reason") instanceof String text ? text.replace('\u2019', '\'') : "";
    if (status.equals("LOGIN_REQUIRED")) {
      if (reason.startsWith("Sign in to confirm you're not a bot")) throw error("RequestBlocked", BLOCKED);
      if (reason.startsWith("Sign in to confirm your age")
          || reason.equals("This video may be inappropriate for some users.")) {
        throw error("AgeRestricted", "This video is age-restricted.");
      }
    }
    if (status.equals("ERROR") && reason.equals("This video is unavailable")) {
      throw error("VideoUnavailable", "This video is no longer available.");
    }
    String details = "";
    if (Json.get(playability, "errorScreen", "playerErrorMessageRenderer", "subreason", "runs")
        instanceof List<?> runs) {
      details = runs.stream().map(run -> String.valueOf(Json.get(run, "text"))).collect(Collectors.joining());
    }
    throw error(
        "VideoUnplayable",
        "The video is unplayable: " + (reason.isEmpty() ? "no reason given" : reason)
            + (details.isEmpty() ? "" : " (" + details + ")"));
  }

  private String request(String method, String url, Map<String, String> headers, Map<String, Object> body) {
    Map<String, String> all = new HashMap<>(headers);
    all.put("Accept-Language", "en-US");
    if (body != null) all.put("Content-Type", "application/json");
    Transport.Response response =
        TranscriptytClient.exchange(transport, method, url, all, body, timeout, "YouTube", "youtube");
    int status = response.status();
    if (status >= 200 && status < 300) return response.body();
    boolean blocked = status == 429;
    throw new TranscriptException(
        blocked ? "IpBlocked" : "YouTubeRequestFailed",
        blocked ? BLOCKED : "YouTube answered with HTTP " + status + ".",
        "youtube", status, null, null, null, null);
  }

  private static List<Snippet> parseCaptions(String xml, boolean preserveFormatting) {
    if (!Pattern.compile("<transcript[\\s/>]").matcher(xml).find()) throw unparsable();
    List<Snippet> snippets = new ArrayList<>();
    Matcher cue = CUE.matcher(xml);
    while (cue.find()) {
      if (cue.group(2) == null || cue.group(2).isEmpty()) continue;
      Matcher start = START.matcher(cue.group(1));
      Matcher duration = DURATION.matcher(cue.group(1));
      // Escaped twice: once as XML, once as the HTML inside it.
      String text = unescape(unescape(cue.group(2)));
      try {
        snippets.add(new Snippet(
            (preserveFormatting ? OTHER_TAG : ANY_TAG).matcher(text).replaceAll(""),
            Double.parseDouble(start.find() ? start.group(1) : ""),
            Double.parseDouble(duration.find() ? duration.group(1) : "0")));
      } catch (NumberFormatException e) {
        throw unparsable();
      }
    }
    return List.copyOf(snippets);
  }

  private static String unescape(String text) {
    return ENTITY.matcher(text).replaceAll(match -> {
      String result = match.group();
      if (match.group(3) != null) {
        result = ENTITIES.getOrDefault(match.group(3), result);
      } else {
        int code = match.group(1) != null ? Integer.parseInt(match.group(1)) : Integer.parseInt(match.group(2), 16);
        if (code > 0 && Character.isValidCodePoint(code)) result = Character.toString(code);
      }
      return Matcher.quoteReplacement(result);
    });
  }

  private static TranscriptException unparsable() {
    return error("YouTubeDataUnparsable", "YouTube's answer could not be read. It may have changed its format.");
  }

  private static TranscriptException error(String code, String message) {
    return new TranscriptException(code, message, "youtube");
  }
}
