export type ErrorSource = "youtube" | "transcriptyt" | "client";

export interface ErrorDetails {
  source: ErrorSource;
  status?: number;
  retryAfter?: number;
  upgradeUrl?: string;
  requestId?: string;
  cause?: unknown;
}

/**
 * Every failure of this library. `code` says what happened ("IpBlocked",
 * "TranscriptsDisabled", "TooManyRequests", ...) and `source` who said so. When the
 * fallback fails, `cause` is the original YouTube block.
 */
export class TranscriptError extends Error {
  override readonly name = "TranscriptError";
  readonly code: string;
  readonly source: ErrorSource;
  readonly status: number | undefined;
  /** Seconds to wait, from Retry-After. */
  readonly retryAfter: number | undefined;
  readonly upgradeUrl: string | undefined;
  readonly requestId: string | undefined;

  constructor(code: string, message: string, details: ErrorDetails) {
    super(message, details.cause === undefined ? undefined : { cause: details.cause });
    this.code = code;
    this.source = details.source;
    this.status = details.status;
    this.retryAfter = details.retryAfter;
    this.upgradeUrl = details.upgradeUrl;
    this.requestId = details.requestId;
  }
}
