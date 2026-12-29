package com.transcriptyt.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Snippets as text or subtitles. A cue ends when the next one starts. */
public final class Formats {
  private Formats() {}

  /** Plain text without timestamps. */
  public static String text(List<Snippet> snippets) {
    return snippets.stream().map(Snippet::text).collect(Collectors.joining("\n"));
  }

  public static String srt(List<Snippet> snippets) {
    List<String> cues = new ArrayList<>();
    for (int i = 0; i < snippets.size(); i++) {
      cues.add((i + 1) + "\n" + times(snippets, i, ',') + "\n" + snippets.get(i).text());
    }
    return String.join("\n\n", cues) + "\n";
  }

  public static String webvtt(List<Snippet> snippets) {
    List<String> cues = new ArrayList<>();
    for (int i = 0; i < snippets.size(); i++) {
      cues.add(times(snippets, i, '.') + "\n" + snippets.get(i).text().replace("-->", "--&gt;"));
    }
    return "WEBVTT\n\n" + String.join("\n\n", cues) + "\n";
  }

  private static String times(List<Snippet> snippets, int i, char separator) {
    Snippet snippet = snippets.get(i);
    double end = snippet.start() + snippet.duration();
    if (i + 1 < snippets.size()) end = Math.min(end, snippets.get(i + 1).start());
    return timestamp(snippet.start(), separator) + " --> " + timestamp(end, separator);
  }

  private static String timestamp(double seconds, char separator) {
    long ms = Math.round(seconds * 1000);
    return String.format(
        Locale.ROOT, "%02d:%02d:%02d%c%03d",
        ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, separator, ms % 1000);
  }
}
