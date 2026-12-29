package com.transcriptyt.client;

/**
 * Passed to {@code onFallback} just before a request that uses Transcriptyt quota.
 *
 * @param operation "fetch" or "list"
 * @param reason "IpBlocked" or "RequestBlocked"
 */
public record FallbackEvent(String videoId, String operation, String reason) {}
