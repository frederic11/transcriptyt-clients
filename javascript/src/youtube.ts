/**
 * Fetches captions straight from YouTube, the way youtube-transcript-api for Python
 * does (MIT, https://github.com/jdepoix/youtube-transcript-api).
 */
import { DEFAULT_API_URL, MAX_LANGUAGES, TranscriptytClient, networkFailure, parseObject, requireVideoId } from "./client.js";
import { TranscriptError } from "./errors.js";
import type { FetchOptions, Snippet, Transcript, TranscriptList, TranscriptTrack } from "./types.js";

const YOUTUBE = "https://www.youtube.com";
const INNERTUBE_CONTEXT = { client: { clientName: "ANDROID", clientVersion: "20.10.38" } };
const CONSENT_FORM = 'action="https://consent.youtube.com/s"';
const FORMATTING_TAGS = "strong|em|b|i|mark|small|del|ins|sub|sup";

/** Passed to onFallback just before a request that uses Transcriptyt quota. */
export interface FallbackEvent {
  videoId: string;
  operation: "fetch" | "list";
  /** The block: "IpBlocked" or "RequestBlocked". */
  reason: string;
}

export interface YouTubeTranscriptsOptions {
  /**
   * When YouTube blocks a request, repeat it through the Transcriptyt API. That sends
   * the video ID and options there and uses your quota. Default false: nothing is ever
   * sent to Transcriptyt, even if an API key is set.
   */
  fallback?: boolean;
  /** Called before each fallback request. Throw to stop it. */
  onFallback?: (event: FallbackEvent) => void | Promise<void>;
  /** Key for the fallback. Default: the TRANSCRIPTYT_API_KEY environment variable. */
  apiKey?: string;
  apiUrl?: string;
  apiTimeoutMs?: number;
  /** Time limit per YouTube request. Default 30 000. */
  timeoutMs?: number;
  /** Your own fetch for YouTube, for example one that goes through a proxy. */
  fetch?: typeof fetch;
  /** Your own fetch for Transcriptyt. */
  apiFetch?: typeof fetch;
}

interface Track extends TranscriptTrack {
  url: string;
}

const BLOCKED =
  "YouTube is blocking requests from this IP address. Pass a fetch that uses a proxy, or continue through the " +
  "paid Transcriptyt API with { fallback: true } and TRANSCRIPTYT_API_KEY (https://transcriptyt.com).";

const youtubeError = (code: string, message: string, status?: number) =>
  new TranscriptError(code, message, { source: "youtube", status });
const ipBlocked = (status?: number) => youtubeError("IpBlocked", BLOCKED, status);
const requestBlocked = () => youtubeError("RequestBlocked", BLOCKED);
const unparsable = () =>
  youtubeError("YouTubeDataUnparsable", "YouTube's answer could not be read. It may have changed its format.");

export class YouTubeTranscripts {
  readonly #client: TranscriptytClient | undefined;
  readonly #onFallback: YouTubeTranscriptsOptions["onFallback"];
  readonly #fetch: typeof fetch;
  readonly #timeoutMs: number;

  constructor(options: YouTubeTranscriptsOptions = {}) {
    this.#fetch = options.fetch ?? globalThis.fetch;
    this.#timeoutMs = options.timeoutMs ?? 30_000;
    this.#onFallback = options.onFallback;
    if (options.fallback === true) {
      this.#client = new TranscriptytClient({
        apiUrl: options.apiUrl ?? DEFAULT_API_URL,
        ...(options.apiKey !== undefined && { apiKey: options.apiKey }),
        ...(options.apiTimeoutMs !== undefined && { timeoutMs: options.apiTimeoutMs }),
        ...(options.apiFetch && { fetch: options.apiFetch }),
      });
    }
  }

  /** The transcript of a video, given its ID or URL. */
  async fetch(video: string, options: FetchOptions = {}): Promise<Transcript> {
    const videoId = requireVideoId(video);
    return this.#withFallback(
      videoId,
      "fetch",
      () => this.#fetchDirect(videoId, options),
      (client) =>
        client.fetch(videoId, {
          ...options,
          languages: [...new Set(options.languages ?? ["en"])].slice(0, MAX_LANGUAGES),
        }),
    );
  }

  /** The caption tracks of a video, given its ID or URL. */
  async list(video: string): Promise<TranscriptList> {
    const videoId = requireVideoId(video);
    return this.#withFallback(
      videoId,
      "list",
      async () => ({
        videoId,
        transcripts: (await this.#tracks(videoId, {})).map(({ url: _url, ...track }) => track),
        source: "youtube",
      }),
      (client) => client.list(videoId),
    );
  }

  async #withFallback<T>(
    videoId: string,
    operation: FallbackEvent["operation"],
    direct: () => Promise<T>,
    paid: (client: TranscriptytClient) => Promise<T>,
  ): Promise<T> {
    let block: TranscriptError;
    try {
      return await direct();
    } catch (error) {
      const blocked =
        error instanceof TranscriptError && (error.code === "IpBlocked" || error.code === "RequestBlocked");
      if (!blocked || !this.#client) throw error;
      block = error;
    }
    await this.#onFallback?.({ videoId, operation, reason: block.code });
    try {
      return await paid(this.#client);
    } catch (error) {
      if (!(error instanceof TranscriptError)) throw error;
      throw new TranscriptError(
        error.code,
        `YouTube blocked the direct request, and the Transcriptyt fallback failed. ${error.message}`,
        { ...error, source: error.source, cause: block },
      );
    }
  }

  async #fetchDirect(videoId: string, options: FetchOptions): Promise<Transcript> {
    const languages = options.languages ?? ["en"];
    const type = options.type ?? "any";
    const headers: Record<string, string> = {};
    const tracks = await this.#tracks(videoId, headers);
    const wanted = tracks.filter((t) => type === "any" || t.isGenerated === (type === "generated"));
    let track: Track | undefined;
    for (const code of languages) {
      const matches = wanted.filter((t) => t.languageCode === code);
      track = matches.find((t) => !t.isGenerated) ?? matches[0];
      if (track) break;
    }
    if (!track) {
      const available = tracks.map((t) => t.languageCode + (t.isGenerated ? " (auto-generated)" : "")).join(", ");
      throw youtubeError(
        "NoTranscriptFound",
        `No ${type === "any" ? "" : `${type} `}transcript in: ${languages.join(", ")}. Available: ${available || "none"}.`,
      );
    }
    if (track.url.includes("&exp=xpe")) {
      throw youtubeError("PoTokenRequired", "YouTube requires a PO token for this video's captions.");
    }
    const body = await this.#request(track.url, { headers });
    if (!body.trim()) throw requestBlocked(); // how YouTube answers a soft-blocked download
    return {
      videoId,
      language: track.language,
      languageCode: track.languageCode,
      isGenerated: track.isGenerated,
      snippets: parseCaptions(body, options.preserveFormatting ?? false),
      source: "youtube",
    };
  }

  /** `headers` receives the consent cookie, when there is one, for the caller's next request. */
  async #tracks(videoId: string, headers: Record<string, string>): Promise<Track[]> {
    const watchUrl = `${YOUTUBE}/watch?v=${videoId}`;
    let html = await this.#request(watchUrl, { headers });
    if (html.includes(CONSENT_FORM)) {
      const value = /name="v" value="([^"]*)"/.exec(html)?.[1];
      if (value && /^[\x21-\x7e]+$/.test(value) && !value.includes(";")) {
        headers.Cookie = `CONSENT=YES+${value}`;
        html = await this.#request(watchUrl, { headers });
      }
      if (html.includes(CONSENT_FORM)) {
        throw youtubeError("ConsentCookieFailed", "YouTube's cookie consent page could not be passed.");
      }
    }
    const key = /"INNERTUBE_API_KEY":\s*"([a-zA-Z0-9_-]+)"/.exec(html)?.[1];
    if (!key) throw html.includes('class="g-recaptcha"') ? ipBlocked() : unparsable();

    const player = parseObject(
      await this.#request(`${YOUTUBE}/youtubei/v1/player?key=${key}`, {
        method: "POST",
        headers: { ...headers, "Content-Type": "application/json" },
        body: JSON.stringify({ context: INNERTUBE_CONTEXT, videoId }),
      }),
    );
    if (!player) throw unparsable();
    assertPlayable(player.playabilityStatus);
    const tracks = player.captions?.playerCaptionsTracklistRenderer?.captionTracks;
    if (!tracks) throw youtubeError("TranscriptsDisabled", "Captions are disabled for this video.");
    if (!Array.isArray(tracks)) throw unparsable();
    const parsed = tracks.map((track): Track => {
      if (typeof track?.baseUrl !== "string" || typeof track.languageCode !== "string") throw unparsable();
      return {
        url: track.baseUrl.replace("&fmt=srv3", ""),
        language: track.name?.runs?.[0]?.text ?? track.name?.simpleText ?? track.languageCode,
        languageCode: track.languageCode,
        isGenerated: track.kind === "asr",
        isTranslatable: track.isTranslatable === true,
      };
    });
    return [...parsed.filter((t) => !t.isGenerated), ...parsed.filter((t) => t.isGenerated)];
  }

  async #request(url: string, init: RequestInit & { headers: Record<string, string> }): Promise<string> {
    const send = this.#fetch;
    let response: Response;
    let text: string;
    try {
      response = await send(url, {
        ...init,
        headers: { "Accept-Language": "en-US", ...init.headers },
        signal: AbortSignal.timeout(this.#timeoutMs),
      });
      text = await response.text();
    } catch (error) {
      throw networkFailure(error, "YouTube", "youtube");
    }
    if (response.status === 429) throw ipBlocked(429);
    if (!response.ok) {
      throw youtubeError("YouTubeRequestFailed", `YouTube answered with HTTP ${response.status}.`, response.status);
    }
    return text;
  }
}

function assertPlayable(playability: any): void {
  const status = playability?.status;
  if (status === undefined || status === null || status === "OK") return;
  const reason = typeof playability.reason === "string" ? playability.reason.replaceAll("\u2019", "'") : "";
  if (status === "LOGIN_REQUIRED") {
    if (reason.startsWith("Sign in to confirm you're not a bot")) throw requestBlocked();
    if (
      reason.startsWith("Sign in to confirm your age") ||
      reason === "This video may be inappropriate for some users."
    ) {
      throw youtubeError("AgeRestricted", "This video is age-restricted.");
    }
  }
  if (status === "ERROR" && reason === "This video is unavailable") {
    throw youtubeError("VideoUnavailable", "This video is no longer available.");
  }
  const runs = playability.errorScreen?.playerErrorMessageRenderer?.subreason?.runs;
  const details = Array.isArray(runs) ? runs.map((run) => run?.text ?? "").join("") : "";
  throw youtubeError(
    "VideoUnplayable",
    `The video is unplayable: ${reason || "no reason given"}${details ? ` (${details})` : ""}`,
  );
}

const ENTITIES: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: "\u00a0" };

function unescapeEntities(text: string): string {
  return text.replace(/&(?:#(\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|([a-z]+));/g, (match, dec, hex, name) => {
    if (name) return ENTITIES[name] ?? match;
    const code = dec ? Number(dec) : parseInt(hex, 16);
    return code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : match;
  });
}

function parseCaptions(xml: string, preserveFormatting: boolean): Snippet[] {
  if (!/<transcript[\s/>]/.test(xml)) throw unparsable();
  const tags = preserveFormatting
    ? new RegExp(`<\\/?(?!\\/?(?:${FORMATTING_TAGS})\\b).*?\\b>`, "gi")
    : /<[^>]*>/g;
  const snippets: Snippet[] = [];
  for (const [, attributes = "", content] of xml.matchAll(/<text\b([^>]*?)(?:\/>|>([\s\S]*?)<\/text>)/g)) {
    if (!content) continue;
    const start = Number(/\bstart="([^"]*)"/.exec(attributes)?.[1] ?? NaN);
    const duration = Number(/\bdur="([^"]*)"/.exec(attributes)?.[1] ?? 0);
    if (!Number.isFinite(start) || !Number.isFinite(duration)) throw unparsable();
    // Escaped twice: once as XML, once as the HTML inside it.
    snippets.push({ text: unescapeEntities(unescapeEntities(content)).replace(tags, ""), start, duration });
  }
  return snippets;
}
