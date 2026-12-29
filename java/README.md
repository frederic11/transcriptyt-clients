# transcriptyt-client (Java)

```xml
<dependency>
  <groupId>com.transcriptyt</groupId>
  <artifactId>transcriptyt-client</artifactId>
  <version>0.1.0</version>
</dependency>
```

```java
import com.transcriptyt.client.*;

YouTubeTranscripts youtube = YouTubeTranscripts.builder()
    .fallback(true) // off by default
    .onFallback(event -> System.err.println("using Transcriptyt for " + event.videoId()))
    .build();
try {
  Transcript transcript = youtube.fetch("https://youtu.be/dQw4w9WgXcQ", FetchOptions.languages("en", "de"));
  System.out.println(transcript.source()); // "youtube" or "transcriptyt"
  System.out.println(Formats.srt(transcript.snippets()));
} catch (TranscriptException e) {
  System.err.println(e.code() + ": " + e.getMessage());
}
```

`list(video)` returns the caption tracks. `new TranscriptytClient()` calls the API directly: `fetch`, `fetchText`,
`list`, `videoMetadata` and `channelMetadata`. Proxy for YouTube:
`.transport(new JdkTransport(HttpClient.newBuilder().proxy(...)))`. No dependencies.

The fallback is **off by default**. It is used only when YouTube blocks the request, it sends the video ID and
options to Transcriptyt, and it **uses your quota**. The key can also come from `TRANSCRIPTYT_API_KEY`; setting that
variable alone sends nothing. See the [main README](../README.md) for the behaviour all languages share.

Tests: `mvn verify`.
