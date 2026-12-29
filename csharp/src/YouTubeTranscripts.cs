using System.Globalization;
using System.Net;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Transcriptyt.Client;

public sealed record YouTubeOptions
{
    /// <summary>
    /// When YouTube blocks a request, repeat it through the Transcriptyt API. That sends the video
    /// ID and options there and uses your quota. When false (the default), nothing is ever sent to
    /// Transcriptyt, even if an API key is set.
    /// </summary>
    public bool Fallback { get; init; }

    /// <summary>Called before each fallback request. Throw to stop it.</summary>
    public Action<FallbackEvent>? OnFallback { get; init; }

    /// <summary>Settings for the fallback.</summary>
    public ClientOptions Api { get; init; } = new();

    /// <summary>Time limit per YouTube request.</summary>
    public TimeSpan Timeout { get; init; } = TimeSpan.FromSeconds(30);

    /// <summary>Your own handler for YouTube, for example with a proxy. It is not disposed.</summary>
    public HttpMessageHandler? Handler { get; init; }
}

/// <summary>
/// Fetches captions straight from YouTube, the way youtube-transcript-api for Python does (MIT,
/// https://github.com/jdepoix/youtube-transcript-api).
/// </summary>
public sealed partial class YouTubeTranscripts : IDisposable
{
    private const string YouTube = "https://www.youtube.com";
    private const string ConsentForm = "action=\"https://consent.youtube.com/s\"";
    private const string Blocked =
        "YouTube is blocking requests from this IP address. Set Handler to one that uses a proxy, or continue through the "
        + "paid Transcriptyt API with Fallback = true and TRANSCRIPTYT_API_KEY (https://transcriptyt.com).";

    private readonly HttpClient _http;
    private readonly TranscriptytClient? _client;
    private readonly Action<FallbackEvent>? _onFallback;

    private sealed record DirectTrack(Track Track, string Url);

    [GeneratedRegex(@"""INNERTUBE_API_KEY"":\s*""([a-zA-Z0-9_-]+)""")]
    private static partial Regex InnertubeKey();

    [GeneratedRegex(@"name=""v"" value=""([\x21\x23-\x3a\x3c-\x7e]+)""")]
    private static partial Regex ConsentValue();

    [GeneratedRegex(@"<transcript[\s/>]")]
    private static partial Regex TranscriptElement();

    [GeneratedRegex(@"<text\b([^>]*?)(?:/>|>(.*?)</text>)", RegexOptions.Singleline)]
    private static partial Regex Cue();

    [GeneratedRegex(@"\bstart=""([^""]*)""")]
    private static partial Regex StartAttribute();

    [GeneratedRegex(@"\bdur=""([^""]*)""")]
    private static partial Regex DurationAttribute();

    [GeneratedRegex("<[^>]*>")]
    private static partial Regex AnyTag();

    [GeneratedRegex(@"</?(?!/?(?:strong|em|b|i|mark|small|del|ins|sub|sup)\b).*?\b>", RegexOptions.IgnoreCase)]
    private static partial Regex OtherTag();

    public YouTubeTranscripts(YouTubeOptions? options = null)
    {
        options ??= new YouTubeOptions();
        if (options.Fallback) _client = new TranscriptytClient(options.Api);
        _onFallback = options.OnFallback;
        _http = options.Handler is null
            ? new HttpClient(new SocketsHttpHandler { UseCookies = false })
            : new HttpClient(options.Handler, disposeHandler: false);
        _http.Timeout = options.Timeout;
    }

    /// <summary>The transcript of a video, given its ID or URL.</summary>
    public async Task<Transcript> FetchAsync(string video, FetchOptions? options = null, CancellationToken cancellation = default)
    {
        options ??= new FetchOptions();
        var id = TranscriptytClient.RequireVideoId(video);
        return await WithFallbackAsync(
            id,
            "fetch",
            () => FetchDirectAsync(id, options, cancellation),
            client => client.FetchAsync(
                id,
                options with { Languages = options.Languages.Distinct().Take(TranscriptytClient.MaxLanguages).ToList() },
                cancellation)).ConfigureAwait(false);
    }

    /// <summary>The caption tracks of a video, given its ID or URL.</summary>
    public async Task<TranscriptList> ListAsync(string video, CancellationToken cancellation = default)
    {
        var id = TranscriptytClient.RequireVideoId(video);
        return await WithFallbackAsync(
            id,
            "list",
            async () =>
            {
                var (tracks, _) = await TracksAsync(id, cancellation).ConfigureAwait(false);
                return new TranscriptList(id, tracks.Select(t => t.Track).ToList(), "youtube");
            },
            client => client.ListAsync(id, cancellation)).ConfigureAwait(false);
    }

    public void Dispose()
    {
        _http.Dispose();
        _client?.Dispose();
    }

    private async Task<T> WithFallbackAsync<T>(
        string id, string operation, Func<Task<T>> direct, Func<TranscriptytClient, Task<T>> paid)
    {
        TranscriptException block;
        try
        {
            return await direct().ConfigureAwait(false);
        }
        catch (TranscriptException e) when (_client is not null && e.Code is "IpBlocked" or "RequestBlocked")
        {
            block = e;
        }
        _onFallback?.Invoke(new FallbackEvent(id, operation, block.Code));
        try
        {
            return await paid(_client!).ConfigureAwait(false);
        }
        catch (TranscriptException e)
        {
            throw new TranscriptException(
                e.Code,
                $"YouTube blocked the direct request, and the Transcriptyt fallback failed. {e.Message}",
                e.Origin,
                block)
            {
                Status = e.Status,
                RetryAfter = e.RetryAfter,
                UpgradeUrl = e.UpgradeUrl,
                RequestId = e.RequestId,
            };
        }
    }

    private async Task<Transcript> FetchDirectAsync(string id, FetchOptions options, CancellationToken cancellation)
    {
        var (tracks, cookie) = await TracksAsync(id, cancellation).ConfigureAwait(false);
        var found = options.Languages
            .SelectMany(code => tracks.Where(t => t.Track.LanguageCode == code)) // manual ones come first
            .FirstOrDefault(t => options.Type == "any" || t.Track.IsGenerated == (options.Type == "generated"));
        if (found is null)
        {
            var type = options.Type == "any" ? "" : options.Type + " ";
            var available = tracks.Select(t => t.Track.LanguageCode + (t.Track.IsGenerated ? " (auto-generated)" : ""));
            throw Error(
                "NoTranscriptFound",
                $"No {type}transcript in: {string.Join(", ", options.Languages)}. Available: {string.Join(", ", available)}.");
        }
        if (found.Url.Contains("&exp=xpe"))
        {
            throw Error("PoTokenRequired", "YouTube requires a PO token for this video's captions.");
        }
        var body = await RequestAsync(HttpMethod.Get, found.Url, cookie, null, cancellation).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(body)) throw Error("RequestBlocked", Blocked); // how YouTube answers a soft-blocked download
        return new Transcript(
            id, found.Track.Language, found.Track.LanguageCode, found.Track.IsGenerated,
            ParseCaptions(body, options.PreserveFormatting), "youtube");
    }

    /// <summary>The tracks, manual ones first, and the consent cookie, if there is one.</summary>
    private async Task<(List<DirectTrack> Tracks, string? Cookie)> TracksAsync(string id, CancellationToken cancellation)
    {
        var (html, cookie) = await WatchPageAsync(id, cancellation).ConfigureAwait(false);
        var key = InnertubeKey().Match(html);
        if (!key.Success) throw html.Contains("class=\"g-recaptcha\"") ? Error("IpBlocked", Blocked) : Unparsable();
        var body = new JsonObject
        {
            ["context"] = new JsonObject
            {
                ["client"] = new JsonObject { ["clientName"] = "ANDROID", ["clientVersion"] = "20.10.38" },
            },
            ["videoId"] = id,
        };
        var player = TranscriptytClient.ParseObject(await RequestAsync(
            HttpMethod.Post, $"{YouTube}/youtubei/v1/player?key={key.Groups[1].Value}", cookie, body, cancellation).ConfigureAwait(false))
            ?? throw Unparsable();
        AssertPlayable(player["playabilityStatus"]);
        var captions = Get(player, "captions", "playerCaptionsTracklistRenderer", "captionTracks")
            ?? throw Error("TranscriptsDisabled", "Captions are disabled for this video.");
        var tracks = (captions as JsonArray ?? throw Unparsable()).Select(data =>
        {
            var code = Text(Get(data, "languageCode")) ?? throw Unparsable();
            var url = Text(Get(data, "baseUrl")) ?? throw Unparsable();
            var name = Get(data, "name");
            var language = Text(Get((Get(name, "runs") as JsonArray)?.FirstOrDefault(), "text")) ?? Text(Get(name, "simpleText"));
            var track = new Track(
                language ?? code, code, Text(Get(data, "kind")) == "asr",
                Get(data, "isTranslatable") is JsonValue flag && flag.TryGetValue<bool>(out var yes) && yes);
            return new DirectTrack(track, url.Replace("&fmt=srv3", ""));
        });
        return (tracks.OrderBy(t => t.Track.IsGenerated).ToList(), cookie); // OrderBy is stable
    }

    private async Task<(string Html, string? Cookie)> WatchPageAsync(string id, CancellationToken cancellation)
    {
        var url = $"{YouTube}/watch?v={id}";
        var html = await RequestAsync(HttpMethod.Get, url, null, null, cancellation).ConfigureAwait(false);
        if (!html.Contains(ConsentForm)) return (html, null);
        var value = ConsentValue().Match(html);
        if (value.Success)
        {
            var cookie = "CONSENT=YES+" + value.Groups[1].Value;
            html = await RequestAsync(HttpMethod.Get, url, cookie, null, cancellation).ConfigureAwait(false);
            if (!html.Contains(ConsentForm)) return (html, cookie);
        }
        throw Error("ConsentCookieFailed", "YouTube's cookie consent page could not be passed.");
    }

    private static void AssertPlayable(JsonNode? playability)
    {
        var status = Text(Get(playability, "status"));
        if (status is null or "OK") return;
        var reason = (Text(Get(playability, "reason")) ?? "").Replace('\u2019', '\'');
        if (status == "LOGIN_REQUIRED")
        {
            if (reason.StartsWith("Sign in to confirm you're not a bot", StringComparison.Ordinal)) throw Error("RequestBlocked", Blocked);
            if (reason.StartsWith("Sign in to confirm your age", StringComparison.Ordinal)
                || reason == "This video may be inappropriate for some users.")
            {
                throw Error("AgeRestricted", "This video is age-restricted.");
            }
        }
        if (status == "ERROR" && reason == "This video is unavailable")
        {
            throw Error("VideoUnavailable", "This video is no longer available.");
        }
        var runs = Get(playability, "errorScreen", "playerErrorMessageRenderer", "subreason", "runs") as JsonArray;
        var details = string.Concat((runs ?? []).Select(run => Text(Get(run, "text"))));
        throw Error(
            "VideoUnplayable",
            $"The video is unplayable: {(reason == "" ? "no reason given" : reason)}{(details == "" ? "" : $" ({details})")}");
    }

    private async Task<string> RequestAsync(
        HttpMethod method, string url, string? cookie, JsonObject? body, CancellationToken cancellation)
    {
        using var request = new HttpRequestMessage(method, url);
        request.Headers.TryAddWithoutValidation("Accept-Language", "en-US");
        if (cookie is not null) request.Headers.TryAddWithoutValidation("Cookie", cookie);
        if (body is not null) request.Content = TranscriptytClient.JsonContent(body);
        var (response, text) = await TranscriptytClient.ExchangeAsync(_http, request, "YouTube", "youtube", cancellation).ConfigureAwait(false);
        if (response.IsSuccessStatusCode) return text;
        var status = (int)response.StatusCode;
        throw response.StatusCode == HttpStatusCode.TooManyRequests
            ? new TranscriptException("IpBlocked", Blocked, "youtube") { Status = status }
            : new TranscriptException("YouTubeRequestFailed", $"YouTube answered with HTTP {status}.", "youtube") { Status = status };
    }

    private static List<Snippet> ParseCaptions(string xml, bool preserveFormatting)
    {
        if (!TranscriptElement().IsMatch(xml)) throw Unparsable();
        var snippets = new List<Snippet>();
        foreach (Match cue in Cue().Matches(xml))
        {
            var content = cue.Groups[2].Value;
            if (content == "") continue;
            var duration = DurationAttribute().Match(cue.Groups[1].Value);
            // Escaped twice: once as XML, once as the HTML inside it.
            var text = WebUtility.HtmlDecode(WebUtility.HtmlDecode(content));
            snippets.Add(new Snippet(
                (preserveFormatting ? OtherTag() : AnyTag()).Replace(text, ""),
                Number(StartAttribute().Match(cue.Groups[1].Value).Groups[1].Value),
                duration.Success ? Number(duration.Groups[1].Value) : 0));
        }
        return snippets;
    }

    private static double Number(string text) =>
        double.TryParse(text, NumberStyles.Float, CultureInfo.InvariantCulture, out var number) && double.IsFinite(number)
            ? number
            : throw Unparsable();

    private static JsonNode? Get(JsonNode? node, params string[] path)
    {
        foreach (var name in path) node = (node as JsonObject)?[name];
        return node;
    }

    private static string? Text(JsonNode? node) =>
        node is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;

    private static TranscriptException Unparsable() =>
        Error("YouTubeDataUnparsable", "YouTube's answer could not be read. It may have changed its format.");

    private static TranscriptException Error(string code, string message) => new(code, message, "youtube");
}
