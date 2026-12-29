# transcriptyt (Go)

```bash
go get github.com/frederic11/transcriptyt-clients/go
```

```go
// import transcriptyt "github.com/frederic11/transcriptyt-clients/go"
youtube, err := transcriptyt.NewYouTubeTranscripts(transcriptyt.YouTubeOptions{
	Fallback: true, // off by default
	OnFallback: func(e transcriptyt.FallbackEvent) error {
		log.Printf("using Transcriptyt for %s: %s", e.VideoID, e.Reason)
		return nil // an error stops the request
	},
})
if err != nil {
	log.Fatal(err) // for example MissingApiKey
}
transcript, err := youtube.Fetch(ctx, "https://youtu.be/dQw4w9WgXcQ", &transcriptyt.FetchOptions{Languages: []string{"en", "de"}})
var failure *transcriptyt.Error
if errors.As(err, &failure) {
	log.Fatal(failure.Code, ": ", failure.Message)
}
fmt.Println(transcript.Source) // "youtube" or "transcriptyt"
```

`List` returns the caption tracks and `Format` makes text, SRT or WebVTT. `NewClient` calls the API directly: `Fetch`,
`FetchText`, `List`, `VideoMetadata` and `ChannelMetadata`. Proxy for YouTube: set `HTTPClient`. No dependencies.

The fallback is **off by default**. It is used only when YouTube blocks the request, it sends the video ID and
options to Transcriptyt, and it **uses your quota**. The key can also come from `TRANSCRIPTYT_API_KEY`; setting that
variable alone sends nothing. See the [main README](../README.md) for the behaviour all languages share.

Tests: `go test ./...`.
