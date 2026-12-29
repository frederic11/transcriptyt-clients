<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** A caption track that exists for a video. */
final class Track
{
    public function __construct(
        public readonly string $language,
        public readonly string $languageCode,
        public readonly bool $isGenerated,
        public readonly bool $isTranslatable,
    ) {
    }
}
