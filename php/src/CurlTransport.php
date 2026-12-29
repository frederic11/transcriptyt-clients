<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** The default transport. */
final class CurlTransport implements Transport
{
    /** @param string|null $proxy "http://user:password@host:port"; default: curl's own proxy variables */
    public function __construct(#[\SensitiveParameter] private readonly ?string $proxy = null)
    {
    }

    /** @return array<string, string> */
    public function __debugInfo(): array
    {
        return [];
    }

    public function send(
        string $method,
        string $url,
        #[\SensitiveParameter] array $headers,
        ?string $body,
        float $timeout,
        bool $followRedirects,
    ): Response {
        $received = [];
        $lines = [];
        foreach ($headers as $name => $value) {
            $lines[] = "$name: $value";
        }
        $curl = curl_init($url);
        curl_setopt_array($curl, [
            CURLOPT_CUSTOMREQUEST => $method,
            CURLOPT_HTTPHEADER => $lines,
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_TIMEOUT_MS => (int) ($timeout * 1000),
            CURLOPT_NOSIGNAL => true,
            CURLOPT_ENCODING => '',
            CURLOPT_FOLLOWLOCATION => $followRedirects && $method === 'GET',
            CURLOPT_MAXREDIRS => 5,
            CURLOPT_HEADERFUNCTION => function ($_, string $line) use (&$received): int {
                if (str_starts_with($line, 'HTTP/')) {
                    $received = []; // the next answer in a chain of redirects
                } elseif (str_contains($line, ':')) {
                    [$name, $value] = explode(':', $line, 2);
                    $received[strtolower(trim($name))] = trim($value);
                }

                return strlen($line);
            },
        ]);
        if (defined('CURLOPT_REDIR_PROTOCOLS_STR')) { // PHP 8.3
            curl_setopt($curl, CURLOPT_PROTOCOLS_STR, 'http,https');
            curl_setopt($curl, CURLOPT_REDIR_PROTOCOLS_STR, 'https');
        } else {
            curl_setopt($curl, CURLOPT_PROTOCOLS, CURLPROTO_HTTP | CURLPROTO_HTTPS);
            curl_setopt($curl, CURLOPT_REDIR_PROTOCOLS, CURLPROTO_HTTPS);
        }
        if ($body !== null) {
            curl_setopt($curl, CURLOPT_POSTFIELDS, $body);
        }
        if ($this->proxy !== null) {
            curl_setopt($curl, CURLOPT_PROXY, $this->proxy);
        }
        $answer = curl_exec($curl);
        if (!is_string($answer)) {
            throw new TransportException(curl_errno($curl) === CURLE_OPERATION_TIMEOUTED, curl_error($curl));
        }

        return new Response(curl_getinfo($curl, CURLINFO_RESPONSE_CODE), $received, $answer);
    }
}
