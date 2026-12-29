package com.transcriptyt.client;

import java.util.List;

/** {@code source} is "youtube" or "transcriptyt" (which used quota). */
public record Transcript(
    String videoId,
    String language,
    String languageCode,
    boolean isGenerated,
    List<Snippet> snippets,
    String source) {}
