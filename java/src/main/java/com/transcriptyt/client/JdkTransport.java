package com.transcriptyt.client;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The default transport, on java.net.http. */
public final class JdkTransport implements Transport {
  private final HttpClient following;
  private final HttpClient direct;

  public JdkTransport() {
    this(HttpClient.newBuilder().proxy(ProxySelector.getDefault()));
  }

  /** Takes a builder with your own proxy, authenticator and so on. */
  public JdkTransport(HttpClient.Builder builder) {
    following = builder.followRedirects(HttpClient.Redirect.NORMAL).build();
    direct = builder.followRedirects(HttpClient.Redirect.NEVER).build();
  }

  @Override
  public Response send(
      String method,
      String url,
      Map<String, String> headers,
      String body,
      Duration timeout,
      boolean followRedirects)
      throws IOException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(url))
            .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
    headers.forEach(request::header);
    CompletableFuture<HttpResponse<String>> future =
        (followRedirects ? following : direct)
            .sendAsync(request.build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
    HttpResponse<String> response;
    try {
      // The request's own timeout would not cover the body.
      response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      future.cancel(true);
      throw new HttpTimeoutException("no answer in time");
    } catch (InterruptedException e) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new IOException("interrupted");
    } catch (ExecutionException e) {
      if (e.getCause() instanceof IOException io) throw io;
      throw new IOException(e.getCause());
    }
    Map<String, String> received = new HashMap<>();
    response
        .headers()
        .map()
        .forEach((name, values) -> received.put(name.toLowerCase(Locale.ROOT), values.get(0)));
    return new Response(response.statusCode(), received, response.body());
  }
}
