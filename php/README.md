# transcriptyt/client (PHP)

> Not on Packagist yet. Until then, use the source from this repository.

```php
use Transcriptyt\Client\{Snippet, TranscriptException, YouTubeTranscripts};

$youtube = new YouTubeTranscripts(
    fallback: true, // off by default
    onFallback: fn ($event) => error_log("using Transcriptyt for $event->videoId: $event->reason"),
);
try {
    $transcript = $youtube->fetch('https://youtu.be/dQw4w9WgXcQ', ['en', 'de']);
    echo $transcript->source, "\n"; // "youtube" or "transcriptyt"
    echo Snippet::format($transcript->snippets, 'srt');
} catch (TranscriptException $e) {
    error_log("$e->errorCode: {$e->getMessage()}");
}
```

`list($video)` returns the caption tracks. `new TranscriptytClient()` calls the API directly: `fetch`, `fetchText`,
`list`, `videoMetadata` and `channelMetadata`. Proxy for YouTube:
`transport: new CurlTransport('http://user:password@host:port')`.

The fallback is **off by default**. It is used only when YouTube blocks the request, it sends the video ID and
options to Transcriptyt, and it **uses your quota**. The key can also come from `TRANSCRIPTYT_API_KEY`; setting that
variable alone sends nothing. See the [main README](../README.md) for the behaviour all languages share.

Tests: `php tests/run.php`.
