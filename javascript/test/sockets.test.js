// The real HTTP layer against contract/mock_server.py (needs MOCK_API_URL).
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { TranscriptytClient } from "../dist/index.js";

const { api_key: apiKey } = JSON.parse(readFileSync(new URL("../../contract/contract.json", import.meta.url), "utf8"));
const apiUrl = process.env.MOCK_API_URL;
const skip = apiUrl ? false : "MOCK_API_URL is not set";
const failure = (video, options = {}) =>
  new TranscriptytClient({ apiKey, apiUrl, ...options }).fetch(video).then(() => assert.fail("no error"), (e) => e);

test("sockets: transcript", { skip }, async () => {
  const result = await new TranscriptytClient({ apiKey, apiUrl }).fetch("abcDEF12345");
  assert.equal(result.snippets[1].text, "Grüße & 日本語");
});
test("sockets: a redirect is not followed", { skip }, async () => {
  const error = await failure("redirect_01");
  assert.deepEqual([error.code, error.status], ["HttpError", 307]);
  assert.equal(await (await fetch(`${apiUrl}/redirected-requests`)).text(), "0");
});
test("sockets: limit", { skip }, async () => {
  const error = await failure("limited_429");
  assert.deepEqual([error.code, error.retryAfter], ["TooManyRequests", 86400]);
});
test("sockets: timeout", { skip }, async () => {
  assert.equal((await failure("slow_answer", { timeoutMs: 500 })).code, "Timeout");
});
test("sockets: unreachable", async () => {
  assert.equal((await failure("abcDEF12345", { apiUrl: "http://127.0.0.1:1" })).code, "NetworkError");
});
