using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Transcriptyt.Client;
using Xunit;

// Runs ../contract/contract.json. No network: requests go to a stub handler. The socket
// test runs when MOCK_API_URL points to contract/mock_server.py.
public class ContractTests
{
    private static readonly JsonNode Contract = JsonNode.Parse(File.ReadAllText(Find()))!;
    private static readonly string Key = (string)Contract["api_key"]!;

    private static string Find()
    {
        for (var directory = new DirectoryInfo(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
        {
            var path = Path.Combine(directory.FullName, "contract", "contract.json");
            if (File.Exists(path)) return path;
        }
        throw new FileNotFoundException("contract/contract.json");
    }

    public static TheoryData<string> CaseNames()
    {
        var names = new TheoryData<string>();
        foreach (var test in Contract["cases"]!.AsArray()) names.Add((string)test!["name"]!);
        return names;
    }

    private sealed class Stub(IEnumerable<JsonNode?> exchanges) : HttpMessageHandler
    {
        public Queue<JsonNode?> Exchanges { get; } = new(exchanges);

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellation)
        {
            var url = request.RequestUri!.AbsoluteUri;
            Assert.True(Exchanges.TryDequeue(out var exchange), $"unexpected request: {request.Method} {url}");
            var name = (string)exchange!["request"]!;
            var expected = Contract["requests"]![name]!;
            var answer = Contract["responses"]![(string)exchange["response"]!]!;
            Assert.Equal($"{expected["method"]} {expected["url"]}", $"{request.Method} {url}");
            var body = request.Content is null ? "" : await request.Content.ReadAsStringAsync(cancellation);
            if (expected["json"] is { } json)
            {
                Assert.True(JsonNode.DeepEquals(json, JsonNode.Parse(body)), body);
                Assert.Equal("application/json", request.Content!.Headers.ContentType!.ToString());
            }
            foreach (var (header, value) in expected["headers"]?.AsObject() ?? [])
            {
                Assert.Contains((string)value!, string.Join(";", request.Headers.GetValues(header)));
            }
            Assert.Equal(name.StartsWith("api_") ? $"Bearer {Key}" : null, request.Headers.Authorization?.ToString());
            request.Headers.Authorization = null;
            Assert.DoesNotContain(Key, url + body + request.Headers);
            if ((string?)answer["network_error"] is { } failure)
            {
                throw failure == "timeout" ? new TaskCanceledException(Key) : new HttpRequestException(HttpRequestError.ConnectionError, Key);
            }
            var response = new HttpResponseMessage((HttpStatusCode)(int)answer["status"]!)
            {
                Content = new ByteArrayContent(Encoding.UTF8.GetBytes((string)answer["body"]!)),
            };
            foreach (var (header, value) in answer["headers"]!.AsObject())
            {
                if (!response.Headers.TryAddWithoutValidation(header, (string)value!))
                {
                    response.Content.Headers.TryAddWithoutValidation(header, (string)value!);
                }
            }
            return response;
        }
    }

    private static readonly JsonSerializerOptions SnakeCase = new() { PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower };

    private static JsonNode? Plain<T>(T value) => JsonSerializer.SerializeToNode(value, SnakeCase);

    private static async Task<JsonNode?> Run(JsonNode test, Stub stub, List<FallbackEvent> events)
    {
        var (args, client) = (test["args"]!, test["client"]!);
        var video = (string?)args["video"] ?? "";
        var api = new ClientOptions { ApiKey = (string?)client["api_key"], Handler = stub };
        if ((string?)client["api_url"] is { } url) api = api with { ApiUrl = url };
        Assert.DoesNotContain(Key, api.ToString());
        var op = (string)test["op"]!;
        if (op is "fetch" or "list")
        {
            var settings = new YouTubeOptions
            {
                Fallback = (bool?)client["fallback"] ?? false, Api = api, Handler = stub, OnFallback = events.Add,
            };
            Assert.DoesNotContain(Key, settings.ToString());
            using var youtube = new YouTubeTranscripts(settings);
            if (op == "list") return Plain(await youtube.ListAsync(video));
            return Plain(await youtube.FetchAsync(video, new FetchOptions
            {
                Languages = args["languages"]?.AsArray().Select(code => (string)code!).ToList() ?? ["en"],
                Type = (string?)args["type"] ?? "any",
                PreserveFormatting = (bool?)args["preserve_formatting"] ?? false,
            }));
        }
        using var direct = new TranscriptytClient(api);
        return op switch
        {
            "api_fetch" => Plain(await direct.FetchAsync(video)),
            "api_fetch_text" => await direct.FetchTextAsync(video, (string)args["format"]!),
            "api_list" => Plain(await direct.ListAsync(video)),
            "api_metadata" => await direct.VideoMetadataAsync(video),
            "api_channel" => await direct.ChannelMetadataAsync((string)args["channel"]!),
            _ => throw new InvalidOperationException(op),
        };
    }

    // One class, so xUnit runs these one after another and they can set the variable.
    [Theory]
    [MemberData(nameof(CaseNames))]
    public async Task Case(string name)
    {
        var test = Contract["cases"]!.AsArray().Single(c => (string)c!["name"]! == name)!;
        Environment.SetEnvironmentVariable("TRANSCRIPTYT_API_KEY", (string?)test["env"]!["TRANSCRIPTYT_API_KEY"]);
        var stub = new Stub(test["http"]!.AsArray());
        var events = new List<FallbackEvent>();
        if (test["expect"]!["error"] is not { } expected)
        {
            var result = await Run(test, stub, events);
            Assert.True(Same(test["expect"]!["result"], result), result?.ToJsonString());
        }
        else
        {
            var error = await Assert.ThrowsAsync<TranscriptException>(() => Run(test, stub, events));
            var actual = new JsonObject
            {
                ["code"] = error.Code, ["source"] = error.Origin, ["status"] = error.Status, ["retry_after"] = error.RetryAfter,
                ["upgrade_url"] = error.UpgradeUrl, ["request_id"] = error.RequestId,
                ["cause"] = (error.InnerException as TranscriptException)?.Code,
            };
            Assert.Equal((string?)expected["cause"], (string?)actual["cause"]);
            foreach (var (field, value) in expected.AsObject())
            {
                if (field == "message_contains") Assert.All(value!.AsArray(), part => Assert.Contains((string)part!, error.Message));
                else if (field == "message_excludes") Assert.All(value!.AsArray(), part => Assert.DoesNotContain((string)part!, error.Message));
                else Assert.True(Same(value, actual[field]), $"{field}: {actual[field]}");
            }
            Assert.DoesNotContain(Key, error.ToString());
        }
        Assert.Empty(stub.Exchanges);
        Assert.Equal((int)test["fallback_events"]!, events.Count);
    }

    /// <summary>DeepEquals, with numbers compared by value.</summary>
    private static bool Same(JsonNode? a, JsonNode? b) => (a, b) switch
    {
        (null, null) => true,
        (JsonObject x, JsonObject y) => x.Count == y.Count && x.All(p => y.ContainsKey(p.Key) && Same(p.Value, y[p.Key])),
        (JsonArray x, JsonArray y) => x.Count == y.Count && x.Zip(y).All(p => Same(p.First, p.Second)),
        (JsonValue x, JsonValue y) when x.GetValueKind() == JsonValueKind.Number && y.GetValueKind() == JsonValueKind.Number =>
            double.Parse(x.ToJsonString()) == double.Parse(y.ToJsonString()),
        (not null, not null) => JsonNode.DeepEquals(a, b),
        _ => false,
    };

    [Fact]
    public void ReferenceTables()
    {
        foreach (var row in Contract["video_ids"]!.AsArray())
        {
            Assert.Equal((string?)row!["output"], References.VideoId((string)row["input"]!));
        }
        foreach (var row in Contract["channel_refs"]!.AsArray())
        {
            Assert.Equal((string?)row!["output"], References.Channel((string)row["input"]!));
        }
    }

    [Fact]
    public void FormatTable()
    {
        foreach (var row in Contract["formats"]!.AsArray())
        {
            var snippets = row!["snippets"]!.AsArray()
                .Select(s => new Snippet((string)s!["text"]!, (double)s["start"]!, (double)s["duration"]!)).ToList();
            Assert.Equal((string)row["output"]!, (string)row["format"]! switch
            {
                "text" => Formats.Text(snippets),
                "srt" => Formats.Srt(snippets),
                _ => Formats.WebVtt(snippets),
            });
        }
    }

    [Fact]
    public async Task Sockets()
    {
        if (Environment.GetEnvironmentVariable("MOCK_API_URL") is not { Length: > 0 } url)
        {
            Console.WriteLine("Sockets: MOCK_API_URL is not set, nothing was tested");
            return;
        }
        async Task<TranscriptException> Failure(string video, string apiUrl, double seconds = 10)
        {
            using var client = new TranscriptytClient(new ClientOptions { ApiKey = Key, ApiUrl = apiUrl, Timeout = TimeSpan.FromSeconds(seconds) });
            return await Assert.ThrowsAsync<TranscriptException>(() => client.FetchAsync(video));
        }
        using var working = new TranscriptytClient(new ClientOptions { ApiKey = Key, ApiUrl = url });
        Assert.Equal("Grüße & 日本語", (await working.FetchAsync("abcDEF12345")).Snippets[1].Text);
        Assert.Equal(307, (await Failure("redirect_01", url)).Status);
        using var http = new HttpClient();
        Assert.Equal("0", await http.GetStringAsync(url + "/redirected-requests"));
        Assert.Equal(86400, (await Failure("limited_429", url)).RetryAfter);
        Assert.Equal("Timeout", (await Failure("slow_answer", url, 0.5)).Code);
        Assert.Equal("NetworkError", (await Failure("abcDEF12345", "http://127.0.0.1:1")).Code);
    }
}
