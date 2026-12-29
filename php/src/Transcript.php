<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** $source is "youtube" or "transcriptyt" (which used quota). */
final class Transcript
{
    /** @param list<Snippet> $snippets */
    public function __construct(
        public readonly string $videoId,
        public readonly string $language,
        public readonly string $languageCode,
        public readonly bool $isGenerated,
        public readonly array $snippets,
        public readonly string $source,
    ) {
    }
}
