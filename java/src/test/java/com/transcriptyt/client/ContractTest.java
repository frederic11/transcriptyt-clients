package com.transcriptyt.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Runs ../contract/contract.json. No network, except the socket test against contract/mock_server.py. */
class ContractTest {
  private static final Map<String, Object> CONTRACT = load();
  private static final String KEY = (String) CONTRACT.get("api_key");

  private static Map<String, Object> load() {
    try {
      String path = System.getenv().getOrDefault("CONTRACT", "../contract/contract.json");
      return Json.object(Json.parse(Files.readString(Path.of(path))));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<Map<String, Object>> rows(Object value) {
    return value == null ? List.of() : ((List<?>) value).stream().map(Json::object).toList();
  }

  /** Numbers compare by value. */
  private static Object normal(Object value) {
    if (value instanceof Number n) return n.doubleValue();
    if (value instanceof List<?> list) return list.stream().map(ContractTest::normal).toList();
    if (value instanceof Map<?, ?> map) {
      Map<Object, Object> result = new HashMap<>();
      map.forEach((k, v) -> result.put(k, normal(v)));
      return result;
    }
    return value;
  }

  private record Stub(Deque<Map<String, Object>> exchanges) implements Transport {
    @Override
    public Response send(
        String method, String url, Map<String, String> headers, String body, Duration timeout, boolean follow)
        throws IOException {
      assertFalse(exchanges.isEmpty(), "unexpected request: " + method + " " + url);
      Map<String, Object> exchange = exchanges.pop();
      String name = (String) exchange.get("request");
      Object expected = Json.get(CONTRACT, "requests", name);
      Object answer = Json.get(CONTRACT, "responses", exchange.get("response"));
      assertEquals(Json.get(expected, "method") + " " + Json.get(expected, "url"), method + " " + url);
      if (Json.get(expected, "json") != null) {
        assertEquals(Json.get(expected, "json"), Json.parse(body));
        assertEquals("application/json", headers.get("Content-Type"));
      }
      if (Json.get(expected, "headers") instanceof Map<?, ?> wanted) {
        wanted.forEach((k, v) -> assertTrue(headers.getOrDefault(k, "").contains((String) v), k + ""));
      }
      boolean api = name.startsWith("api_");
      assertEquals(api ? "Bearer " + KEY : null, headers.get("Authorization"));
      Map<String, String> others = new HashMap<>(headers);
      others.remove("Authorization");
      assertFalse((url + body + others).contains(KEY), "key leaked");
      assertEquals(!api, follow);
      Object failure = Json.get(answer, "network_error");
      if ("timeout".equals(failure)) throw new HttpTimeoutException(KEY);
      if (failure != null) throw new IOException(KEY);
      Map<String, String> received = new HashMap<>();
      Json.object(Json.get(answer, "headers"))
          .forEach((k, v) -> received.put(k.toLowerCase(Locale.ROOT), (String) v));
      return new Response(((Long) Json.get(answer, "status")).intValue(), received, (String) Json.get(answer, "body"));
    }
  }

  private static Object plain(Object result) {
    if (result instanceof Transcript t) {
      List<Object> snippets = new ArrayList<>();
      t.snippets().forEach(s -> snippets.add(Map.of("text", s.text(), "start", s.start(), "duration", s.duration())));
      return Map.of(
          "video_id", t.videoId(), "language", t.language(), "language_code", t.languageCode(),
          "is_generated", t.isGenerated(), "snippets", snippets, "source", t.source());
    }
    if (result instanceof TranscriptList list) {
      List<Object> tracks = new ArrayList<>();
      list.transcripts().forEach(t -> tracks.add(Map.of(
          "language", t.language(), "language_code", t.languageCode(),
          "is_generated", t.isGenerated(), "is_translatable", t.isTranslatable())));
      return Map.of("video_id", list.videoId(), "transcripts", tracks, "source", list.source());
    }
    return result;
  }

  private static Object run(Map<String, Object> test, Stub stub, List<FallbackEvent> events) {
    Map<String, Object> args = Json.object(test.get("args"));
    Map<String, Object> client = Json.object(test.get("client"));
    Function<String, String> environment = name -> (String) Json.get(test, "env", name);
    String video = (String) args.get("video");
    String apiKey = (String) client.get("api_key");
    String apiUrl = (String) client.get("api_url");
    String op = (String) test.get("op");
    if (op.equals("fetch") || op.equals("list")) {
      YouTubeTranscripts youtube = YouTubeTranscripts.builder()
          .fallback(Boolean.TRUE.equals(client.get("fallback")))
          .apiKey(apiKey).apiUrl(apiUrl).transport(stub).apiTransport(stub)
          .environment(environment).onFallback(events::add).build();
      if (op.equals("list")) return youtube.list(video);
      List<String> languages = args.get("languages") instanceof List<?> l
          ? l.stream().map(String.class::cast).toList() : List.of("en");
      return youtube.fetch(video, new FetchOptions(
          languages, (String) args.getOrDefault("type", "any"), Boolean.TRUE.equals(args.get("preserve_formatting"))));
    }
    TranscriptytClient api = new TranscriptytClient(apiKey, apiUrl, null, stub, environment);
    assertFalse(api.toString().contains(KEY));
    return switch (op) {
      case "api_fetch" -> api.fetch(video);
      case "api_fetch_text" -> api.fetchText(video, (String) args.get("format"), FetchOptions.DEFAULT);
      case "api_list" -> api.list(video);
      case "api_metadata" -> api.videoMetadata(video);
      case "api_channel" -> api.channelMetadata((String) args.get("channel"));
      default -> throw new IllegalStateException(op);
    };
  }

  @TestFactory
  Stream<DynamicTest> contract() {
    return rows(CONTRACT.get("cases")).stream()
        .map(test -> DynamicTest.dynamicTest((String) test.get("name"), () -> check(test)));
  }

  private static void check(Map<String, Object> test) {
    Stub stub = new Stub(new ArrayDeque<>(rows(test.get("http"))));
    List<FallbackEvent> events = new ArrayList<>();
    Map<String, Object> expected = Json.object(Json.get(test, "expect", "error"));
    if (expected == null) {
      assertEquals(normal(Json.get(test, "expect", "result")), normal(plain(run(test, stub, events))));
    } else {
      TranscriptException error = assertThrows(TranscriptException.class, () -> run(test, stub, events));
      Map<String, Object> actual = new LinkedHashMap<>();
      actual.put("code", error.code());
      actual.put("source", error.source());
      actual.put("status", error.status());
      actual.put("retry_after", error.retryAfter());
      actual.put("upgrade_url", error.upgradeUrl());
      actual.put("request_id", error.requestId());
      actual.put("cause", error.getCause() instanceof TranscriptException cause ? cause.code() : null);
      assertEquals(expected.get("cause"), actual.get("cause"));
      expected.forEach((name, value) -> {
        if (name.startsWith("message_")) {
          for (Object part : (List<?>) value) {
            assertEquals(name.equals("message_contains"), error.getMessage().contains((String) part), error.getMessage());
          }
        } else {
          assertEquals(normal(value), normal(actual.get(name)), name);
        }
      });
      StringWriter trace = new StringWriter();
      error.printStackTrace(new PrintWriter(trace));
      assertFalse(trace.toString().contains(KEY), "the exception shows the key");
    }
    assertTrue(stub.exchanges().isEmpty(), "requests not made: " + stub.exchanges());
    assertEquals(((Long) test.get("fallback_events")).intValue(), events.size());
  }

  @Test
  void references() {
    for (Map<String, Object> row : rows(CONTRACT.get("video_ids"))) {
      String input = (String) row.get("input");
      assertEquals(row.get("output"), References.videoId(input).orElse(null), input);
    }
    for (Map<String, Object> row : rows(CONTRACT.get("channel_refs"))) {
      String input = (String) row.get("input");
      assertEquals(row.get("output"), References.channel(input).orElse(null), input);
    }
  }

  @Test
  void formats() {
    for (Map<String, Object> row : rows(CONTRACT.get("formats"))) {
      List<Snippet> snippets = rows(row.get("snippets")).stream()
          .map(s -> new Snippet((String) s.get("text"), ((Number) s.get("start")).doubleValue(),
              ((Number) s.get("duration")).doubleValue()))
          .toList();
      assertEquals(row.get("output"), switch ((String) row.get("format")) {
        case "text" -> Formats.text(snippets);
        case "srt" -> Formats.srt(snippets);
        default -> Formats.webvtt(snippets);
      });
    }
  }

  @Test
  void json() {
    String text = "{\"a\":[1,-2.5e3,true,false,null,\"\\u00e9\\n\\\"\\ud83d\\ude00\"],\"b\":{}}";
    Object value = Json.parse(text);
    assertEquals("é\n\"😀", Json.get(value, "a", 5));
    assertEquals(value, Json.parse(Json.write(value)));
    for (String bad : List.of("", "{", "[1,]", "{\"a\"}", "01", "1 2", "\"\n\"", "nul", "[".repeat(5000))) {
      assertThrows(IllegalArgumentException.class, () -> Json.parse(bad), bad);
    }
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "MOCK_API_URL", matches = ".+")
  void sockets() throws Exception {
    String url = System.getenv("MOCK_API_URL");
    assertEquals("Grüße & 日本語", new TranscriptytClient(KEY, url, null, null).fetch("abcDEF12345").snippets().get(1).text());
    assertEquals(307, failure("redirect_01", url, 10_000).status());
    String followed = HttpClient.newHttpClient()
        .send(HttpRequest.newBuilder(URI.create(url + "/redirected-requests")).build(), BodyHandlers.ofString()).body();
    assertEquals("0", followed);
    assertEquals(86400, failure("limited_429", url, 10_000).retryAfter());
    assertEquals("Timeout", failure("slow_answer", url, 500).code());
    assertEquals("NetworkError", failure("abcDEF12345", "http://127.0.0.1:1", 10_000).code());
  }

  private static TranscriptException failure(String video, String url, long timeoutMs) {
    TranscriptytClient client = new TranscriptytClient(KEY, url, Duration.ofMillis(timeoutMs), null);
    return assertThrows(TranscriptException.class, () -> client.fetch(video));
  }
}
