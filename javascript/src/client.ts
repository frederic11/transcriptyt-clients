import { TranscriptError } from "./errors.js";
import { extractChannelRef, extractVideoId } from "./refs.js";
import type {
  ChannelMetadata,
  FetchOptions,
  Transcript,
  TranscriptList,
  VideoMetadata,
} from "./types.js";

export const DEFAULT_API_URL = "https://api.transcriptyt.com";
export const MAX_LANGUAGES = 10;
const KEY_VARIABLE = "TRANSCRIPTYT_API_KEY";
const SITE = "https://transcriptyt.com";
const USER_AGENT = "transcriptyt-client-js/0.1.0";

export interface ClientOptions {
  /** Default: the TRANSCRIPTYT_API_KEY environment variable. */
  apiKey?: string;
  apiUrl?: string;
  /** Default 90 000. */
  timeoutMs?: number;
  fetch?: typeof fetch;
}

type Json = Record<string, any>;

const clientError = (code: string, message: string) => new TranscriptError(code, message, { source: "client" });

export function requireVideoId(video: string): string {
  const id = extractVideoId(video);
  if (!id) throw clientError("InvalidVideoId", "Expected an 11-character YouTube video ID or a video URL.");
  return id;
}

function checkApiUrl(value: string): string {
  let url: URL | undefined;
  try {
    url = new URL(value.trim());
  } catch {
    // reported below
  }
  const local = url?.protocol === "http:" && ["localhost", "127.0.0.1", "[::1]"].includes(url.hostname);
  if (!url || !(url.protocol === "https:" || local) || url.username || url.password || url.search || url.hash) {
    throw clientError(
      "InvalidApiUrl",
      "The API URL must be an https:// URL without credentials or a query (http:// is allowed for localhost only).",
    );
  }
  return url.href.replace(/\/+$/, "");
}

/** The kind of network failure; its text is left out because it can hold proxy credentials. */
export function networkFailure(error: unknown, who: string, source: "youtube" | "transcriptyt"): TranscriptError {
  const name = error instanceof Error ? error.name : "";
  if (name === "TimeoutError" || name === "AbortError") {
    return new TranscriptError("Timeout", `${who} did not answer in time.`, { source });
  }
  const code = (error as { cause?: { code?: unknown } } | undefined)?.cause?.code;
  const detail = typeof code === "string" && /^[A-Z0-9_]+$/.test(code) ? ` (${code})` : "";
  return new TranscriptError("NetworkError", `Could not reach ${who}${detail}.`, { source });
}

/**
 * Direct access to the Transcriptyt API. Every call uses your quota, so nothing is
 * retried. The key is sent only to `apiUrl`; redirects are not followed.
 */
export class TranscriptytClient {
  readonly #key: string;
  readonly #url: string;
  readonly #timeoutMs: number;
  readonly #fetch: typeof fetch;

  constructor(options: ClientOptions = {}) {
    const key = (options.apiKey ?? globalThis.process?.env?.[KEY_VARIABLE] ?? "").trim();
    if (!key) {
      throw clientError(
        "MissingApiKey",
        `No Transcriptyt API key: pass apiKey or set ${KEY_VARIABLE}. Create a key at ${SITE}.`,
      );
    }
    if (!/^[\x21-\x7e]+$/.test(key)) {
      throw clientError("InvalidApiKey", "The Transcriptyt API key contains spaces or invalid characters.");
    }
    this.#key = key;
    this.#url = checkApiUrl(options.apiUrl ?? DEFAULT_API_URL);
    this.#timeoutMs = options.timeoutMs ?? 90_000;
    this.#fetch = options.fetch ?? globalThis.fetch;
  }

  async fetch(video: string, options: FetchOptions = {}): Promise<Transcript> {
    const { data, response } = await this.#json("POST", "/api/v1/transcript", requestBody(video, options, "json"));
    if (!Array.isArray(data.snippets) || typeof data.language_code !== "string") throw unreadable(response);
    return {
      videoId: data.video_id,
      language: data.language,
      languageCode: data.language_code,
      isGenerated: data.is_generated,
      snippets: data.snippets.map((s: Json) => ({ text: s.text, start: s.start, duration: s.duration })),
      source: "transcriptyt",
    };
  }

  /** A transcript formatted by the API: "text" (with timestamps), "srt" or "webvtt". */
  async fetchText(video: string, format: "text" | "srt" | "webvtt", options: FetchOptions = {}): Promise<string> {
    return (await this.#send("POST", "/api/v1/transcript", requestBody(video, options, format))).text;
  }

  async list(video: string): Promise<TranscriptList> {
    const { data, response } = await this.#json("GET", `/api/v1/transcript/${requireVideoId(video)}/list`);
    if (!Array.isArray(data.transcripts)) throw unreadable(response);
    return {
      videoId: data.video_id,
      transcripts: data.transcripts.map((t: Json) => ({
        language: t.language,
        languageCode: t.language_code,
        isGenerated: t.is_generated,
        isTranslatable: t.is_translatable,
      })),
      source: "transcriptyt",
    };
  }

  async videoMetadata(video: string): Promise<VideoMetadata> {
    const { data, response } = await this.#json("GET", `/api/v1/metadata/${requireVideoId(video)}`);
    if (typeof data.video_id !== "string") throw unreadable(response);
    return data as VideoMetadata;
  }

  /** Metadata for a UC... channel ID, an @handle or a channel URL. */
  async channelMetadata(channel: string): Promise<ChannelMetadata> {
    const ref = extractChannelRef(channel);
    if (!ref) {
      throw clientError("InvalidChannelRef", "Expected a UC... channel ID, an @handle or a channel URL.");
    }
    const { data, response } = await this.#json("GET", `/api/v1/channel/${ref}`);
    if (typeof data.channel_id !== "string") throw unreadable(response);
    return data as ChannelMetadata;
  }

  async #json(method: string, path: string, body?: Json): Promise<{ data: Json; response: Response }> {
    const { text, response } = await this.#send(method, path, body);
    const data = parseObject(text);
    if (!data) throw unreadable(response);
    return { data, response };
  }

  async #send(method: string, path: string, body?: Json): Promise<{ text: string; response: Response }> {
    const headers: Record<string, string> = {
      Authorization: `Bearer ${this.#key}`,
      Accept: "application/json, text/*;q=0.9",
      "User-Agent": USER_AGENT,
    };
    if (body) headers["Content-Type"] = "application/json";
    const send = this.#fetch;
    let response: Response;
    let text: string;
    try {
      response = await send(this.#url + path, {
        method,
        headers,
        redirect: "manual",
        signal: AbortSignal.timeout(this.#timeoutMs),
        ...(body && { body: JSON.stringify(body) }),
      });
      text = await response.text();
    } catch (error) {
      throw networkFailure(error, "Transcriptyt", "transcriptyt");
    }
    if (!response.ok) throw this.#httpError(response, text);
    return { text, response };
  }

  #httpError(response: Response, body: string): TranscriptError {
    const data = parseObject(body) ?? {};
    const field = (name: string): string | undefined =>
      typeof data[name] === "string" ? data[name].replaceAll(this.#key, "[redacted]").slice(0, 500) : undefined;
    const status = response.status;
    const code = field("error") ?? "HttpError";
    const upgradeUrl = field("upgrade_url");
    const header = response.headers.get("retry-after")?.trim() ?? "";
    const retryAfter = /^\d{1,9}$/.test(header) ? Number(header) : undefined;
    let message = `Transcriptyt answered ${status} ${code}: ${field("message") ?? "no details given."}`;
    if (status === 401) message += ` Check ${KEY_VARIABLE}, or create a new key at ${SITE}.`;
    if (retryAfter !== undefined) message += ` Retry after ${retryAfter} seconds.`;
    if (status === 429 && code !== "TooManyFailedAuthentications") {
      message += ` Higher limits: ${upgradeUrl ?? `${SITE}/pricing`}`;
    }
    return new TranscriptError(code, message, {
      source: "transcriptyt",
      status,
      retryAfter,
      upgradeUrl,
      requestId: response.headers.get("x-request-id") ?? undefined,
    });
  }
}

function requestBody(video: string, options: FetchOptions, format: string): Json {
  return {
    video_id: requireVideoId(video),
    languages: options.languages ?? ["en"],
    transcript_type: options.type ?? "any",
    preserve_formatting: options.preserveFormatting ?? false,
    format,
  };
}

export function parseObject(text: string): Json | undefined {
  try {
    const data: unknown = JSON.parse(text);
    return data && typeof data === "object" && !Array.isArray(data) ? data : undefined;
  } catch {
    return undefined;
  }
}

function unreadable(response: Response): TranscriptError {
  return new TranscriptError("InvalidResponse", "Transcriptyt sent an answer this client cannot read.", {
    source: "transcriptyt",
    status: response.status,
    requestId: response.headers.get("x-request-id") ?? undefined,
  });
}
