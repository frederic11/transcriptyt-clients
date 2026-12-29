# transcriptyt-client (Python)

YouTube transcripts fetched from your own machine, free, with an **opt-in** fallback to the
paid [Transcriptyt](https://transcriptyt.com) API for when YouTube blocks you.

```bash
pip install transcriptyt-client
```

> Made by [transcriptyt.com](https://transcriptyt.com). Not related to the `transcriptyt` package,
> which belongs to another company.

`YouTubeTranscriptApi` is a subclass of the one in
[youtube-transcript-api](https://github.com/jdepoix/youtube-transcript-api) (MIT), which is
installed as a dependency and does the direct fetching. Existing code keeps working, including
its exceptions, proxies and formatters.

```python
from transcriptyt_client import YouTubeTranscriptApi

transcript = YouTubeTranscriptApi().fetch("dQw4w9WgXcQ", languages=["en"])
```

## Fallback

```python
api = YouTubeTranscriptApi(
    fallback=True,                       # off by default
    # api_key="...",                     # or set TRANSCRIPTYT_API_KEY
    on_fallback=lambda event: print("using Transcriptyt for", event.video_id, event.reason),
)
transcript = api.fetch("dQw4w9WgXcQ")
print(transcript.source)                 # "youtube" or "transcriptyt"
```

- **It uses your quota.** Each fallback request sends the video ID, languages and options to
  Transcriptyt and counts against your plan. `list()` followed by a track's `fetch()` can be two requests.
- **It is off unless you pass `fallback=True`.** Setting `TRANSCRIPTYT_API_KEY` alone sends nothing.
- It is used only when YouTube *blocks* the request (`RequestBlocked`, `IpBlocked`, or an empty
  caption download). Missing captions, private videos and network errors are raised as usual.
- Raise an exception in `on_fallback` to stop a request before it is sent.
- The key goes only to `api_url`, over https; redirects are not followed; nothing is retried.
- The first ten languages are sent, the API's limit. Translated tracks have no fallback.

If the fallback fails too you get a `FallbackError` (a `TranscriptytError` with `code`, `status`,
`retry_after`, `upgrade_url`, `request_id`), whose `__cause__` is the original block. It is also a
`RequestBlocked`, or for example a `TranscriptsDisabled` when that is what Transcriptyt answered.

## The API directly

```python
from transcriptyt_client import TranscriptytClient

client = TranscriptytClient()            # every call uses quota
client.fetch("https://youtu.be/dQw4w9WgXcQ")
client.fetch_text("dQw4w9WgXcQ", format="srt")
client.list("dQw4w9WgXcQ")
client.video_metadata("dQw4w9WgXcQ")
client.channel_metadata("@handle")
```

## Tests

```bash
pip install -e '.[test]' && pytest
./run_upstream_tests.sh   # the original library's own suite, unchanged, against this class
```
