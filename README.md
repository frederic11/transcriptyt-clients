# Transcriptyt clients

YouTube transcripts fetched from your own machine, free, in seven languages. If YouTube blocks
you, each library can continue through the paid [Transcriptyt](https://transcriptyt.com) API,
but only if you turn that on.

> Python, JavaScript and Go are released. The others work from source and aren't on their package
> sites yet. None of them is related to the `transcriptyt` packages on npm and PyPI, which belong to another company.

| Directory | Package | Needs |
|---|---|---|
| [`python`](python) | `transcriptyt-client` (PyPI) | Python 3.9+ |
| [`javascript`](javascript) | `transcriptyt-client` (npm) | Node 20+ |
| [`ruby`](ruby) | `transcriptyt-client` (RubyGems) | Ruby 2.6+ |
| [`java`](java) | `com.transcriptyt:transcriptyt-client` (Maven) | Java 17+ |
| [`csharp`](csharp) | `Transcriptyt.Client` (NuGet) | .NET 8+ |
| [`go`](go) | `github.com/frederic11/transcriptyt-clients/go` | Go 1.22+ |
| [`php`](php) | `transcriptyt/client` (Packagist) | PHP 8.2+, ext-curl |

## The same behaviour everywhere

- **Direct first.** Captions come straight from YouTube. The method is that of
  [youtube-transcript-api](https://github.com/jdepoix/youtube-transcript-api) (MIT); the Python
  package uses that library itself.
- **The fallback is opt-in and costs quota.** With `fallback` on, a request that YouTube *blocks* (a
  429, a captcha, the "not a bot" check or an empty caption download) is repeated through
  Transcriptyt. That sends the video ID, languages and options there and uses your plan's quota.
  With `fallback` off, which is the default, nothing is ever sent, even if a key is set.
- **You can see it.** Results have a `source` ("youtube" or "transcriptyt"), and `onFallback` is
  called before each paid request; raise an error there to stop it.
- **Only blocks count.** Missing captions, private or age-restricted videos and network errors do
  not use the fallback.
- **The key** comes from an option or from `TRANSCRIPTYT_API_KEY`. It goes only to the configured API
  URL, which must be https (or localhost). API redirects are not followed, and error messages never
  contain the key.
- **Nothing is retried**, because a retry would use quota. Errors carry `retry_after`.
- **Errors** have a `code`, such as `IpBlocked`, `TranscriptsDisabled` or `TooManyRequests`. If the
  fallback fails too, the original block is the error's cause.

The first ten requested languages are sent to the API, its limit. Translation is in the Python package
only (from YouTube, without fallback). The API's own translation is not in these clients yet.

## Tests

[`contract/contract.json`](contract/README.md) holds the requests, answers and expected results that
every language's tests run. The answers are made up: they check this code, not YouTube's behaviour today.

```bash
./run_all_tests.sh              # all seven, in parallel; needs Docker for Ruby, Java, Go and PHP
./run_all_tests.sh python go    # some of them
```

`PYTHON` must point to a Python with `pip install -e 'python[test]'` done.

## License

MIT. YouTube is a trademark of Google LLC; this project is not affiliated with it.
