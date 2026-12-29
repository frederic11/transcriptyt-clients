# Transcriptyt.Client (C#)

> Not on NuGet yet. Until then, use the source from this repository.

```csharp
using Transcriptyt.Client;

using var youtube = new YouTubeTranscripts(new YouTubeOptions
{
    Fallback = true, // off by default
    OnFallback = e => Console.Error.WriteLine($"using Transcriptyt for {e.VideoId}: {e.Reason}"),
});
try
{
    var transcript = await youtube.FetchAsync("https://youtu.be/dQw4w9WgXcQ", new FetchOptions { Languages = ["en", "de"] });
    Console.WriteLine(transcript.Source); // "youtube" or "transcriptyt"
    Console.WriteLine(Formats.Srt(transcript.Snippets));
}
catch (TranscriptException e)
{
    Console.Error.WriteLine($"{e.Code}: {e.Message}");
}
```

`ListAsync(video)` returns the caption tracks. `new TranscriptytClient()` calls the API directly: `FetchAsync`,
`FetchTextAsync`, `ListAsync`, `VideoMetadataAsync` and `ChannelMetadataAsync`. Proxy for YouTube: set `Handler`. No
dependencies.

The fallback is **off by default**. It is used only when YouTube blocks the request, it sends the video ID and
options to Transcriptyt, and it **uses your quota**. The key can also come from `TRANSCRIPTYT_API_KEY`; setting that
variable alone sends nothing. 

Tests: `dotnet test tests/Transcriptyt.Client.Tests.csproj`.
