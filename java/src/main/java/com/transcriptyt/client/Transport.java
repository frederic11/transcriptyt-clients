package com.transcriptyt.client;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

/** Sends HTTP requests. The default is {@link JdkTransport}. */
@FunctionalInterface
public interface Transport {
  /**
   * @param body may be null
   * @throws java.net.http.HttpTimeoutException when there is no answer in time
   */
  Response send(
      String method,
      String url,
      Map<String, String> headers,
      String body,
      Duration timeout,
      boolean followRedirects)
      throws IOException;

  /** @param headers names in lower case */
  record Response(int status, Map<String, String> headers, String body) {}
}
