# Shared contract

`contract.json` is the single source for what every client must do. All data is made up.

- `requests`: each request a client may make. Method and URL match exactly, `json` as parsed JSON,
  `headers` as "contains".
- `responses`: what the stub answers; `network_error` is `connect` or `timeout`.
- `cases`: `op` is `fetch`, `list` (YouTube first) or `api_*` (the API client); `client` holds the
  constructor options, `env` the environment, `http` the exchanges **in order**, and `expect` a
  `result` or an `error`. `fallback_events` is how often `onFallback` must be called.
- `video_ids`, `channel_refs`, `formats`: tables of input and output.

Every runner must also check, in each case, that:

1. exactly the listed requests are made, no more and no fewer;
2. `api_*` requests carry `Authorization: Bearer <api_key>`, and the key appears nowhere else: not in
   a URL, a body or any request to YouTube;
3. the key is in no error, message or printed client object.

`mock_server.py` serves a few of the answers over real sockets on 127.0.0.1, for redirects, timeouts and
encoding. Python starts it itself; the others use `MOCK_API_URL`.
