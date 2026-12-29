<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** Passed to onFallback just before a request that uses Transcriptyt quota. */
final class FallbackEvent
{
    public function __construct(
        public readonly string $videoId,
        /** "fetch" or "list" */
        public readonly string $operation,
        /** "IpBlocked" or "RequestBlocked" */
        public readonly string $reason,
    ) {
    }
}
