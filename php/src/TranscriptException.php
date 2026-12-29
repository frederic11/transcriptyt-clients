<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/**
 * Every failure of this library. $errorCode says what happened ("IpBlocked",
 * "TranscriptsDisabled", "TooManyRequests", ...) and $source who said so ("youtube",
 * "transcriptyt" or "client"). When the fallback fails, getPrevious() is the YouTube block.
 */
final class TranscriptException extends \RuntimeException
{
    public function __construct(
        public readonly string $errorCode,
        string $message,
        public readonly string $source,
        public readonly ?int $status = null,
        /** Seconds to wait. */
        public readonly ?int $retryAfter = null,
        public readonly ?string $upgradeUrl = null,
        public readonly ?string $requestId = null,
        ?\Throwable $previous = null,
    ) {
        parent::__construct($message, 0, $previous);
    }
}
