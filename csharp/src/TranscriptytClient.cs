using System.Globalization;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Transcriptyt.Client;

public sealed record ClientOptions
{
    /// <summary>Default: the TRANSCRIPTYT_API_KEY environment variable.</summary>
    public string? ApiKey { get; init; }

    public string ApiUrl { get; init; } = TranscriptytClient.DefaultApiUrl;

    public TimeSpan Timeout { get; init; } = TimeSpan.FromSeconds(90);

    /// <summary>
    /// Your own handler, for example with a proxy. Set AllowAutoRedirect to false on it, as the
    /// default one does. It is not disposed.
    /// </summary>
    public HttpMessageHandler? Handler { get; init; }

    /// <summary>Without the key (records print every property by default).</summary>
    public override string ToString() => $"ClientOptions {{ ApiUrl = {ApiUrl} }}";
}

/// <summary>
/// Direct access to the Transcriptyt API. Every call uses your quota, so nothing is retried. The
/// key is sent only to the API URL; redirects are not followed.
/// </summary>
public sealed partial class TranscriptytClient : IDisposable
{
    public const string DefaultApiUrl = "https://api.transcriptyt.com";
    internal const int MaxLanguages = 10;
    private const string KeyVariable = "TRANSCRIPTYT_API_KEY";
    private const string Site = "https://transcriptyt.com";

    private readonly string _key;
    private readonly string _url;
    private readonly HttpClient _http;

    [GeneratedRegex(@"^[\x21-\x7e]+\z")]
    private static partial Regex KeyPattern();

    [GeneratedRegex(@"^[0-9]{1,9}\z")]
    private static partial Regex RetryAfterPattern();

    public TranscriptytClient(ClientOptions? options = null)
    {
        options ??= new ClientOptions();
        _key = (options.ApiKey ?? Environment.GetEnvironmentVariable(KeyVariable) ?? "").Trim();
        if (_key == "")
        {
            throw ClientError(
                "MissingApiKey", $"No Transcriptyt API key: set ApiKey or {KeyVariable}. Create a key at {Site}.");
        }
        if (!KeyPattern().IsMatch(_key))
        {
            throw ClientError("InvalidApiKey", "The Transcriptyt API key contains spaces or invalid characters.");
        }
        var url = options.ApiUrl.Trim();
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) || uri.Host == "" || uri.UserInfo != ""
            || url.Contains('?') || url.Contains('#')
            || !(uri.Scheme == "https" || (uri.Scheme == "http" && uri.Host is "localhost" or "127.0.0.1" or "[::1]")))
        {
            throw ClientError(
                "InvalidApiUrl",
                "The API URL must be an https:// URL without credentials or a query (http:// is allowed for localhost only).");
        }
        _url = url.TrimEnd('/');
        _http = options.Handler is null
            ? new HttpClient(new SocketsHttpHandler { AllowAutoRedirect = false, UseCookies = false })
            : new HttpClient(options.Handler, disposeHandler: false);
        _http.Timeout = options.Timeout;
    }

    /// <summary>A transcript, given a video ID or URL.</summary>
    public Task<Transcript> FetchAsync(string video, FetchOptions? options = null, CancellationToken cancellation = default) =>
        JsonAsync(HttpMethod.Post, "/api/v1/transcript", Body(video, options, "json"), data => new Transcript(
            Text(data["video_id"]), Text(data["language"]), Text(data["language_code"]), data["is_generated"]!.GetValue<bool>(),
            data["snippets"]!.AsArray()
                .Select(s => new Snippet(Text(s!["text"]), s["start"]!.GetValue<double>(), s["duration"]!.GetValue<double>()))
                .ToList(),
            "transcriptyt"), cancellation);

    /// <summary>A transcript formatted by the API: "text" (with timestamps), "srt" or "webvtt".</summary>
    public async Task<string> FetchTextAsync(
        string video, string format, FetchOptions? options = null, CancellationToken cancellation = default) =>
        (await SendAsync(HttpMethod.Post, "/api/v1/transcript", Body(video, options, format), cancellation).ConfigureAwait(false)).Body;

    /// <summary>The transcripts that exist for a video.</summary>
    public Task<TranscriptList> ListAsync(string video, CancellationToken cancellation = default) =>
        JsonAsync(HttpMethod.Get, $"/api/v1/transcript/{RequireVideoId(video)}/list", null, data => new TranscriptList(
            Text(data["video_id"]),
            data["transcripts"]!.AsArray()
                .Select(t => new Track(
                    Text(t!["language"]), Text(t["language_code"]),
                    t["is_generated"]!.GetValue<bool>(), t["is_translatable"]!.GetValue<bool>()))
                .ToList(),
            "transcriptyt"), cancellation);

    /// <summary>The API's answer.</summary>
    public Task<JsonObject> VideoMetadataAsync(string video, CancellationToken cancellation = default) =>
        JsonAsync(HttpMethod.Get, $"/api/v1/metadata/{RequireVideoId(video)}", null, data => Having(data, "video_id"), cancellation);

    /// <summary>The API's answer for a UC... channel ID, an @handle or a channel URL.</summary>
    public Task<JsonObject> ChannelMetadataAsync(string channel, CancellationToken cancellation = default)
    {
        var reference = References.Channel(channel)
            ?? throw ClientError("InvalidChannelRef", "Expected a UC... channel ID, an @handle or a channel URL.");
        return JsonAsync(HttpMethod.Get, $"/api/v1/channel/{reference}", null, data => Having(data, "channel_id"), cancellation);
    }

    public void Dispose() => _http.Dispose();

    internal static string RequireVideoId(string video) =>
        References.VideoId(video)
        ?? throw ClientError("InvalidVideoId", "Expected an 11-character YouTube video ID or a video URL.");

    private static TranscriptException ClientError(string code, string message) => new(code, message, "client");

    private static JsonObject Body(string video, FetchOptions? options, string format)
    {
        options ??= new FetchOptions();
        return new JsonObject
        {
            ["video_id"] = RequireVideoId(video),
            ["languages"] = new JsonArray(options.Languages.Select(code => (JsonNode?)JsonValue.Create(code)).ToArray()),
            ["transcript_type"] = options.Type,
            ["preserve_formatting"] = options.PreserveFormatting,
            ["format"] = format,
        };
    }

    // These throw NullReferenceException or InvalidOperationException when the answer has another shape.
    private static string Text(JsonNode? node) => node!.GetValue<string>();

    private static JsonObject Having(JsonObject data, string field)
    {
        _ = Text(data[field]);
        return data;
    }

    private async Task<T> JsonAsync<T>(
        HttpMethod method, string path, JsonObject? body, Func<JsonObject, T> read, CancellationToken cancellation)
    {
        var (response, text) = await SendAsync(method, path, body, cancellation).ConfigureAwait(false);
        try
        {
            return read(ParseObject(text)!);
        }
        catch (Exception e) when (e is NullReferenceException or InvalidOperationException or FormatException)
        {
            throw new TranscriptException("InvalidResponse", "Transcriptyt sent an answer this client cannot read.", "transcriptyt")
            {
                Status = (int)response.StatusCode,
                RequestId = Header(response, "X-Request-ID"),
            };
        }
    }

    private async Task<(HttpResponseMessage Response, string Body)> SendAsync(
        HttpMethod method, string path, JsonObject? body, CancellationToken cancellation)
    {
        using var request = new HttpRequestMessage(method, _url + path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", _key);
        request.Headers.TryAddWithoutValidation("Accept", "application/json, text/*;q=0.9");
        request.Headers.TryAddWithoutValidation("User-Agent", "transcriptyt-client-dotnet/0.1.0");
        if (body is not null) request.Content = JsonContent(body);
        var (response, text) = await ExchangeAsync(_http, request, "Transcriptyt", "transcriptyt", cancellation).ConfigureAwait(false);
        return response.IsSuccessStatusCode ? (response, text) : throw HttpError(response, text);
    }

    internal static HttpContent JsonContent(JsonObject body)
    {
        var content = new ByteArrayContent(Encoding.UTF8.GetBytes(body.ToJsonString()));
        content.Headers.ContentType = new MediaTypeHeaderValue("application/json");
        return content;
    }

    /// <summary>The text of network errors is left out: it can hold proxy credentials.</summary>
    internal static async Task<(HttpResponseMessage Response, string Body)> ExchangeAsync(
        HttpClient http, HttpRequestMessage request, string who, string origin, CancellationToken cancellation)
    {
        try
        {
            using var response = await http.SendAsync(request, cancellation).ConfigureAwait(false);
            var bytes = await response.Content.ReadAsByteArrayAsync(cancellation).ConfigureAwait(false);
            return (response, Encoding.UTF8.GetString(bytes));
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested)
        {
            throw new TranscriptException("Timeout", $"{who} did not answer in time.", origin);
        }
        catch (Exception e) when (e is HttpRequestException or IOException)
        {
            var kind = (e as HttpRequestException)?.HttpRequestError.ToString() ?? e.GetType().Name;
            throw new TranscriptException("NetworkError", $"Could not reach {who} ({kind}).", origin);
        }
    }

    internal static JsonObject? ParseObject(string text)
    {
        try
        {
            return JsonNode.Parse(text) as JsonObject;
        }
        catch (JsonException)
        {
            return null;
        }
    }

    private static string? Header(HttpResponseMessage response, string name) =>
        response.Headers.TryGetValues(name, out var values) ? values.First().Trim() : null;

    private TranscriptException HttpError(HttpResponseMessage response, string text)
    {
        var data = ParseObject(text);
        string? Field(string name)
        {
            if (data?[name] is not JsonValue value || !value.TryGetValue<string>(out var found)) return null;
            found = found.Replace(_key, "[redacted]", StringComparison.Ordinal);
            return found.Length <= 500 ? found : found[..500];
        }
        var status = (int)response.StatusCode;
        var code = Field("error") ?? "HttpError";
        var upgradeUrl = Field("upgrade_url");
        var header = Header(response, "Retry-After") ?? "";
        int? retryAfter = RetryAfterPattern().IsMatch(header) ? int.Parse(header, CultureInfo.InvariantCulture) : null;
        var message = $"Transcriptyt answered {status} {code}: {Field("message") ?? "no details given."}";
        if (status == 401) message += $" Check {KeyVariable}, or create a new key at {Site}.";
        if (retryAfter is not null) message += $" Retry after {retryAfter} seconds.";
        if (status == 429 && code != "TooManyFailedAuthentications") message += $" Higher limits: {upgradeUrl ?? Site + "/pricing"}";
        return new TranscriptException(code, message, "transcriptyt")
        {
            Status = status,
            RetryAfter = retryAfter,
            UpgradeUrl = upgradeUrl,
            RequestId = Header(response, "X-Request-ID"),
        };
    }
}
