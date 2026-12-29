package com.transcriptyt.client;

/**
 * Every failure of this library. When the fallback fails, {@link #getCause()} is the original
 * YouTube block.
 */
public final class TranscriptException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  private final String code;
  private final String source;
  private final Integer status;
  private final Integer retryAfter;
  private final String upgradeUrl;
  private final String requestId;

  TranscriptException(String code, String message, String source) {
    this(code, message, source, null, null, null, null, null);
  }

  TranscriptException(
      String code,
      String message,
      String source,
      Integer status,
      Integer retryAfter,
      String upgradeUrl,
      String requestId,
      Throwable cause) {
    super(message, cause);
    this.code = code;
    this.source = source;
    this.status = status;
    this.retryAfter = retryAfter;
    this.upgradeUrl = upgradeUrl;
    this.requestId = requestId;
  }

  /** What happened: "IpBlocked", "TranscriptsDisabled", "TooManyRequests", ... */
  public String code() {
    return code;
  }

  /** Who said so: "youtube", "transcriptyt" or "client". */
  public String source() {
    return source;
  }

  /** The HTTP status, or null. */
  public Integer status() {
    return status;
  }

  /** Seconds to wait, or null. */
  public Integer retryAfter() {
    return retryAfter;
  }

  /** Where to get higher limits, or null. */
  public String upgradeUrl() {
    return upgradeUrl;
  }

  /** Quote this when reporting a problem with the API; may be null. */
  public String requestId() {
    return requestId;
  }
}
