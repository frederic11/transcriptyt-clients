// Runs ../contract/contract.json. No network: requests go to a stub fetch.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { inspect } from "node:util";
import {
  TranscriptError,
  TranscriptytClient,
  YouTubeTranscripts,
  extractChannelRef,
  extractVideoId,
  formatSnippets,
} from "../dist/index.js";

const contract = JSON.parse(readFileSync(new URL("../../contract/contract.json", import.meta.url), "utf8"));
const KEY = contract.api_key;

function stub(exchanges) {
  return async (url, init) => {
    const exchange = exchanges.shift();
    assert.ok(exchange, `unexpected request: ${init.method ?? "GET"} ${url}`);
    const expected = contract.requests[exchange.request];
    const answer = contract.responses[exchange.response];
    const headers = new Headers(init.headers);
    assert.equal(`${init.method ?? "GET"} ${url}`, `${expected.method} ${expected.url}`);
    if (expected.json) {
      assert.deepEqual(JSON.parse(init.body), expected.json);
      assert.equal(headers.get("content-type"), "application/json");
    }
    for (const [name, value] of Object.entries(expected.headers ?? {})) assert.ok(headers.get(name)?.includes(value));
    if (exchange.request.startsWith("api_")) {
      assert.equal(headers.get("authorization"), `Bearer ${KEY}`);
      assert.equal(init.redirect, "manual");
    } else {
      assert.ok(!inspect([...headers]).includes(KEY) && !headers.has("authorization"));
    }
    assert.ok(!`${url}${init.body}`.includes(KEY));
    if (answer.network_error === "timeout") throw new DOMException(KEY, "TimeoutError");
    if (answer.network_error) throw new TypeError("fetch failed", { cause: Object.assign(new Error(KEY), { code: "ECONNREFUSED" }) });
    return new Response(answer.body, { status: answer.status, headers: answer.headers });
  };
}

const snake = (value) =>
  Array.isArray(value)
    ? value.map(snake)
    : value && typeof value === "object"
      ? Object.fromEntries(Object.entries(value).map(([k, v]) => [k.replace(/[A-Z]/g, (c) => `_${c.toLowerCase()}`), snake(v)]))
      : value;

async function run({ op, args, client: c }, fetch, events) {
  const options = {
    ...("api_key" in c && { apiKey: c.api_key }),
    ...("api_url" in c && { apiUrl: c.api_url }),
  };
  if (op === "fetch" || op === "list") {
    const youtube = new YouTubeTranscripts({
      ...options, fetch, apiFetch: fetch, onFallback: (event) => void events.push(event),
      ...("fallback" in c && { fallback: c.fallback }),
    });
    assert.ok(!inspect(youtube, { depth: 9, showHidden: true }).includes(KEY));
    if (op === "list") return snake(await youtube.list(args.video));
    return snake(await youtube.fetch(args.video, {
      languages: args.languages, type: args.type, preserveFormatting: args.preserve_formatting,
    }));
  }
  const client = new TranscriptytClient({ ...options, fetch });
  assert.ok(!(inspect(client, { depth: 9, showHidden: true }) + JSON.stringify(client)).includes(KEY));
  switch (op) {
    case "api_fetch": return snake(await client.fetch(args.video));
    case "api_fetch_text": return client.fetchText(args.video, args.format);
    case "api_list": return snake(await client.list(args.video));
    case "api_metadata": return client.videoMetadata(args.video);
    case "api_channel": return client.channelMetadata(args.channel);
  }
  assert.fail(`unknown op ${op}`);
}

for (const c of contract.cases) {
  test(c.name, async () => {
    delete process.env.TRANSCRIPTYT_API_KEY;
    Object.assign(process.env, c.env);
    const exchanges = [...c.http];
    const events = [];
    try {
      if ("result" in c.expect) {
        assert.deepEqual(await run(c, stub(exchanges), events), c.expect.result);
      } else {
        const error = await run(c, stub(exchanges), events).then(() => assert.fail("no error"), (e) => e);
        if (!(error instanceof TranscriptError)) throw error;
        const { message_contains = [], message_excludes = [], cause, ...fields } = c.expect.error;
        for (const part of message_contains) assert.ok(error.message.includes(part), error.message);
        for (const part of message_excludes) assert.ok(!error.message.includes(part), error.message);
        assert.equal(error.cause?.code, cause);
        const actual = snake({ ...error, source: error.source });
        for (const [name, value] of Object.entries(fields)) assert.equal(actual[name], value, name);
        assert.ok(!inspect(error, { depth: 9, showHidden: true }).includes(KEY));
      }
      assert.deepEqual(exchanges, [], "expected requests were not made");
      assert.equal(events.length, c.fallback_events);
    } finally {
      delete process.env.TRANSCRIPTYT_API_KEY;
    }
  });
}

test("video IDs", () => {
  for (const { input, output } of contract.video_ids) assert.equal(extractVideoId(input) ?? null, output, input);
});
test("channel references", () => {
  for (const { input, output } of contract.channel_refs) assert.equal(extractChannelRef(input) ?? null, output, input);
});
test("formats", () => {
  for (const { format, snippets, output } of contract.formats) assert.equal(formatSnippets(snippets, format), output);
});
test("an onFallback that throws stops the request", async () => {
  const exchanges = [{ request: "watch", response: "watch_recaptcha" }];
  const youtube = new YouTubeTranscripts({
    fallback: true, apiKey: KEY, fetch: stub(exchanges), apiFetch: stub(exchanges),
    onFallback: () => { throw new Error("stop"); },
  });
  await assert.rejects(youtube.fetch(contract.cases[0].args.video), /stop/);
});
