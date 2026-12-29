# transcriptyt-client (Ruby)

```bash
gem install transcriptyt-client
```

```ruby
require "transcriptyt-client"

youtube = Transcriptyt::YouTubeTranscripts.new(
  fallback: true, # off by default
  on_fallback: ->(event) { warn "using Transcriptyt for #{event.video_id}: #{event.reason}" }
)
begin
  transcript = youtube.fetch("https://youtu.be/dQw4w9WgXcQ", languages: %w[en de])
  puts transcript.source # "youtube" or "transcriptyt"
  puts Transcriptyt.format(transcript.snippets, :srt)
rescue Transcriptyt::Error => e
  warn "#{e.code}: #{e.message}"
end
```

`list(video)` returns the caption tracks. `Transcriptyt::Client.new` calls the API directly: `fetch`, `fetch_text`,
`list`, `video_metadata` and `channel_metadata`. Proxy for YouTube:
`transport: Transcriptyt::Http.new(proxy: "http://user:password@host:port")`. No dependencies.

The fallback is **off by default**. It is used only when YouTube blocks the request, it sends the video ID and
options to Transcriptyt, and it **uses your quota**. The key can also come from `TRANSCRIPTYT_API_KEY`; setting that
variable alone sends nothing. See the [main README](https://github.com/frederic11/transcriptyt-clients#readme) for the behaviour all languages share.

Tests: `ruby test/contract_test.rb`.
