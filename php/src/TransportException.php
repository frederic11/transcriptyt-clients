<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** A Transport throws this when there is no HTTP answer. Its message is not shown to users. */
final class TransportException extends \RuntimeException
{
    public function __construct(public readonly bool $timedOut, string $message = '')
    {
        parent::__construct($message);
    }
}
