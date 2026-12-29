package com.transcriptyt.client;

/** A caption track that exists for a video. */
public record Track(String language, String languageCode, boolean isGenerated, boolean isTranslatable) {}
