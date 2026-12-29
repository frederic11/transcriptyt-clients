package com.transcriptyt.client;

import java.util.List;

/** The caption tracks of a video. {@code source} is "youtube" or "transcriptyt" (which used quota). */
public record TranscriptList(String videoId, List<Track> transcripts, String source) {}
