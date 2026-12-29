# transcriptyt-client (JavaScript and TypeScript)

YouTube transcripts fetched from your own machine, free, with an **opt-in** fallback to the paid
[Transcriptyt](https://transcriptyt.com) API for when YouTube blocks you.

```bash
npm install transcriptyt-client
```

> Made by [transcriptyt.com](https://transcriptyt.com). Not related to the `transcriptyt` package,
> which belongs to another company.

```ts
import { YouTubeTranscripts, TranscriptError, formatSnippets } from "transcriptyt-client";

const youtube = new YouTubeTranscripts({
  fallback: true, // off by default
  apiKey: "...",  // or TRANSCRIPTYT_API_KEY
  onFallback: (event) => console.log("using Transcriptyt for", event.videoId, event.reason),
});

try {
  const transcript = await youtube.fetch("https://youtu.be/dQw4w9WgXcQ", { languages: ["en", "de"] });
  console.log(transcript.source); // "youtube" or "transcriptyt"
  console.log(formatSnippets(transcript.snippets, "srt"));
} catch (error) {
  if (error instanceof TranscriptError) console.error(error.code, error.message);
}
```

`youtube.list(video)` returns the caption tracks. `new TranscriptytClient()` calls the API directly: `fetch`,
`fetchText`, `list`, `videoMetadata` and `channelMetadata`. To use a proxy for YouTube, pass your own `fetch`. A custom
`apiFetch` must respect `redirect: "manual"`. ES module only, no dependencies.

The fallback is **off by default**. It is used only when YouTube blocks the request, it sends the video ID and
options to Transcriptyt, and it **uses your quota**. The key can also come from `TRANSCRIPTYT_API_KEY`; setting that
variable alone sends nothing.
Missing captions, private videos and network errors don't use the fallback, and nothing is retried.

Tests: `npm install && npm test`.
