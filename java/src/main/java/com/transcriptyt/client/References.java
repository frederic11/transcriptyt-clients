package com.transcriptyt.client;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reduces YouTube video and channel references to the IDs the API takes. */
public final class References {
  private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
  private static final Pattern CHANNEL_ID = Pattern.compile("UC[A-Za-z0-9_-]{22}");
  private static final Pattern HANDLE = Pattern.compile("[A-Za-z0-9._-]{3,30}");
  private static final Pattern VIDEO_PATH = Pattern.compile("^/(?:shorts|embed|live|v)/([^/]+)");
  private static final Pattern CHANNEL_PATH = Pattern.compile("^/(?:channel/(UC[^/]+)|(@[^/]+))(?:/|$)");

  private References() {}

  /** The 11-character ID from an ID or a YouTube video URL. */
  public static Optional<String> videoId(String value) {
    String text = value.strip();
    if (VIDEO_ID.matcher(text).matches()) return Optional.of(text);
    URI url = youtubeUrl(text);
    if (url == null) return Optional.empty();
    String path = url.getRawPath() == null ? "" : url.getRawPath();
    String candidate = "";
    if (isShort(url)) {
      candidate = path.replaceFirst("^/+", "").split("/", 2)[0];
    } else {
      for (String pair : (url.getRawQuery() == null ? "" : url.getRawQuery()).split("&")) {
        if (candidate.isEmpty() && pair.startsWith("v=")) candidate = decode(pair.substring(2));
      }
      Matcher match = VIDEO_PATH.matcher(path);
      if (candidate.isEmpty() && match.find()) candidate = match.group(1);
    }
    return Optional.of(candidate).filter(id -> VIDEO_ID.matcher(id).matches());
  }

  /** A UC... channel ID or an @handle from an ID, handle or channel URL. */
  public static Optional<String> channel(String value) {
    String text = value.strip();
    if (text.contains("/")) {
      URI url = youtubeUrl(text);
      if (url == null || isShort(url) || url.getRawPath() == null) return Optional.empty();
      Matcher match = CHANNEL_PATH.matcher(url.getRawPath());
      if (!match.find()) return Optional.empty();
      text = match.group(1) != null ? match.group(1) : match.group(2);
    }
    if (CHANNEL_ID.matcher(text).matches()) return Optional.of(text);
    String handle = text.startsWith("@") ? text.substring(1) : text;
    return HANDLE.matcher(handle).matches() ? Optional.of("@" + handle) : Optional.empty();
  }

  private static String decode(String value) {
    try {
      return URLDecoder.decode(value, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return "";
    }
  }

  /** The URL when it is an http(s) YouTube URL without credentials, or null. */
  private static URI youtubeUrl(String value) {
    URI url;
    try {
      // java.net.URI refuses spaces, control characters and backslashes.
      url = new URI(value.split("\\?", 2)[0].contains("://") ? value : "https://" + value);
    } catch (URISyntaxException e) {
      return null;
    }
    String scheme = String.valueOf(url.getScheme()).toLowerCase(Locale.ROOT);
    if (!List.of("http", "https").contains(scheme) || url.getHost() == null || url.getRawUserInfo() != null) {
      return null;
    }
    String host = host(url);
    boolean known = isShort(url);
    for (String domain : List.of("youtube.com", "youtube-nocookie.com")) {
      known |= host.equals(domain) || host.endsWith("." + domain);
    }
    return known ? url : null;
  }

  private static boolean isShort(URI url) {
    return host(url).equals("youtu.be") || host(url).equals("www.youtu.be");
  }

  private static String host(URI url) {
    return url.getHost().toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
  }
}
