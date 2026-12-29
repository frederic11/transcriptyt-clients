<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** The caption tracks of a video. $source is "youtube" or "transcriptyt" (which used quota). */
final class TranscriptList
{
    /** @param list<Track> $transcripts */
    public function __construct(
        public readonly string $videoId,
        public readonly array $transcripts,
        public readonly string $source,
    ) {
    }
}
