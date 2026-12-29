package com.transcriptyt.client;

import java.util.List;

/**
 * @param languages language codes in priority order
 * @param type "any" (manual captions first), "manual" or "generated"
 * @param preserveFormatting keep tags such as {@code <i>} and {@code <b>}
 */
public record FetchOptions(List<String> languages, String type, boolean preserveFormatting) {
  public static final FetchOptions DEFAULT = new FetchOptions(List.of("en"), "any", false);

  public FetchOptions {
    languages = List.copyOf(languages);
  }

  public static FetchOptions languages(String... codes) {
    return new FetchOptions(List.of(codes), "any", false);
  }
}
