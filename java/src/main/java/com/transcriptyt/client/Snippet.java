package com.transcriptyt.client;

/** One caption. Times are in seconds. */
public record Snippet(String text, double start, double duration) {}
