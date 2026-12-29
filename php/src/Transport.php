<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

interface Transport
{
    /**
     * @param array<string, string> $headers
     *
     * @throws TransportException
     */
    public function send(
        string $method,
        string $url,
        #[\SensitiveParameter] array $headers,
        ?string $body,
        float $timeout,
        bool $followRedirects,
    ): Response;
}
