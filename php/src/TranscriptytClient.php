<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/**
 * Direct access to the Transcriptyt API. Every call uses your quota, so nothing is
 * retried. The key is sent only to $apiUrl; redirects are not followed.
 */
final class TranscriptytClient
{
    public const DEFAULT_API_URL = 'https://api.transcriptyt.com';
    public const MAX_LANGUAGES = 10;
    private const KEY_VARIABLE = 'TRANSCRIPTYT_API_KEY';
    private const SITE = 'https://transcriptyt.com';

    private readonly string $key;
    private readonly string $url;

    /** @param string|null $apiKey default: the TRANSCRIPTYT_API_KEY environment variable */
    public function __construct(
        #[\SensitiveParameter] ?string $apiKey = null,
        string $apiUrl = self::DEFAULT_API_URL,
        private readonly float $timeout = 90.0,
        private readonly Transport $transport = new CurlTransport(),
    ) {
        $key = trim($apiKey ?? (getenv(self::KEY_VARIABLE) ?: ''));
        if ($key === '') {
            throw self::clientError(
                'MissingApiKey',
                'No Transcriptyt API key: pass apiKey or set ' . self::KEY_VARIABLE . '. Create a key at ' . self::SITE . '.',
            );
        }
        if (!preg_match('/^[\x21-\x7e]+\z/', $key)) {
            throw self::clientError('InvalidApiKey', 'The Transcriptyt API key contains spaces or invalid characters.');
        }
        $this->key = $key;
        $this->url = self::checkUrl(trim($apiUrl));
    }

    /** @return array<string, string> var_dump() and print_r() output, without the key */
    public function __debugInfo(): array
    {
        return ['url' => $this->url];
    }

    /** @return array<string, mixed> */
    public function __serialize(): array
    {
        throw new \LogicException('TranscriptytClient holds an API key and cannot be serialized.');
    }

    /** @param list<string> $languages */
    public function fetch(
        string $video,
        array $languages = ['en'],
        string $type = 'any',
        bool $preserveFormatting = false,
    ): Transcript {
        $body = self::body($video, $languages, $type, $preserveFormatting, 'json');

        return $this->json('POST', '/api/v1/transcript', $body, fn (array $data) => new Transcript(
            $data['video_id'],
            $data['language'],
            $data['language_code'],
            $data['is_generated'],
            array_map(fn (array $s) => new Snippet($s['text'], $s['start'], $s['duration']), $data['snippets']),
            'transcriptyt',
        ));
    }

    /**
     * A transcript formatted by the API: "text" (with timestamps), "srt" or "webvtt".
     *
     * @param list<string> $languages
     */
    public function fetchText(
        string $video,
        string $format,
        array $languages = ['en'],
        string $type = 'any',
        bool $preserveFormatting = false,
    ): string {
        return $this->send('POST', '/api/v1/transcript', self::body($video, $languages, $type, $preserveFormatting, $format))->body;
    }

    public function list(string $video): TranscriptList
    {
        return $this->json('GET', '/api/v1/transcript/' . self::requireVideoId($video) . '/list', null, fn (array $data) => new TranscriptList(
            $data['video_id'],
            array_map(
                fn (array $t) => new Track($t['language'], $t['language_code'], $t['is_generated'], $t['is_translatable']),
                $data['transcripts'],
            ),
            'transcriptyt',
        ));
    }

    /** @return array<string, mixed> the API's answer */
    public function videoMetadata(string $video): array
    {
        return $this->json('GET', '/api/v1/metadata/' . self::requireVideoId($video), null, self::having('video_id'));
    }

    /**
     * @param string $channel a UC... channel ID, an @handle or a channel URL
     *
     * @return array<string, mixed> the API's answer
     */
    public function channelMetadata(string $channel): array
    {
        $ref = References::channel($channel)
            ?? throw self::clientError('InvalidChannelRef', 'Expected a UC... channel ID, an @handle or a channel URL.');

        return $this->json('GET', "/api/v1/channel/$ref", null, self::having('channel_id'));
    }

    /** @internal */
    public static function requireVideoId(string $video): string
    {
        return References::videoId($video)
            ?? throw self::clientError('InvalidVideoId', 'Expected an 11-character YouTube video ID or a video URL.');
    }

    private static function clientError(string $code, string $message): TranscriptException
    {
        return new TranscriptException($code, $message, 'client');
    }

    private static function checkUrl(string $url): string
    {
        $parts = parse_url($url) ?: [];
        $scheme = strtolower($parts['scheme'] ?? '');
        $host = $parts['host'] ?? '';
        $local = $scheme === 'http' && in_array($host, ['localhost', '127.0.0.1', '[::1]'], true);
        if (
            $host === '' || !($scheme === 'https' || $local) || preg_match('/[\\\\\x00-\x20\x7f]/', $url)
            || array_intersect_key($parts, ['user' => 1, 'pass' => 1, 'query' => 1, 'fragment' => 1])
        ) {
            throw self::clientError(
                'InvalidApiUrl',
                'The API URL must be an https:// URL without credentials or a query (http:// is allowed for localhost only).',
            );
        }

        return rtrim($url, '/');
    }

    /**
     * @param array<string> $languages
     *
     * @return array<string, mixed>
     */
    private static function body(string $video, array $languages, string $type, bool $formatting, string $format): array
    {
        return [
            'video_id' => self::requireVideoId($video),
            'languages' => array_values($languages),
            'transcript_type' => $type,
            'preserve_formatting' => $formatting,
            'format' => $format,
        ];
    }

    private static function having(string $field): \Closure
    {
        return fn (array $data) => is_string($data[$field] ?? null) ? $data : throw new \TypeError();
    }

    /**
     * @param array<string, mixed>|null $body
     * @param \Closure(array<mixed>): mixed $read throws a TypeError when the answer has another shape
     */
    private function json(string $method, string $path, ?array $body, \Closure $read): mixed
    {
        $response = $this->send($method, $path, $body);
        try {
            // A missing field is null, which the typed constructors refuse.
            return @$read(json_decode($response->body, true));
        } catch (\TypeError) {
            throw new TranscriptException(
                'InvalidResponse',
                'Transcriptyt sent an answer this client cannot read.',
                'transcriptyt',
                $response->status,
                requestId: $response->headers['x-request-id'] ?? null,
            );
        }
    }

    /** @param array<string, mixed>|null $body */
    private function send(string $method, string $path, ?array $body): Response
    {
        $headers = [
            'Authorization' => "Bearer $this->key",
            'Accept' => 'application/json, text/*;q=0.9',
            'User-Agent' => 'transcriptyt-client-php/0.1.0',
        ];
        if ($body !== null) {
            $headers['Content-Type'] = 'application/json';
            $body = json_encode($body, JSON_THROW_ON_ERROR);
        }
        try {
            $response = $this->transport->send($method, $this->url . $path, $headers, $body, $this->timeout, false);
        } catch (TransportException $e) {
            throw $e->timedOut
                ? new TranscriptException('Timeout', 'Transcriptyt did not answer in time.', 'transcriptyt')
                : new TranscriptException('NetworkError', 'Could not reach Transcriptyt.', 'transcriptyt');
        }

        return $response->status >= 200 && $response->status < 300 ? $response : throw $this->httpError($response);
    }

    private function httpError(Response $response): TranscriptException
    {
        $data = json_decode($response->body, true);
        $field = function (string $name) use ($data): ?string {
            $value = is_array($data) ? $data[$name] ?? null : null;
            if (!is_string($value)) {
                return null;
            }

            // At most 500 characters, without cutting one in half.
            return preg_replace('/^(.{500}).*/su', '$1', str_replace($this->key, '[redacted]', $value));
        };
        $status = $response->status;
        $code = $field('error') ?? 'HttpError';
        $upgradeUrl = $field('upgrade_url');
        $header = $response->headers['retry-after'] ?? '';
        $retryAfter = preg_match('/^\d{1,9}\z/', $header) ? (int) $header : null;
        $message = "Transcriptyt answered $status $code: " . ($field('message') ?? 'no details given.');
        if ($status === 401) {
            $message .= ' Check ' . self::KEY_VARIABLE . ', or create a new key at ' . self::SITE . '.';
        }
        if ($retryAfter !== null) {
            $message .= " Retry after $retryAfter seconds.";
        }
        if ($status === 429 && $code !== 'TooManyFailedAuthentications') {
            $message .= ' Higher limits: ' . ($upgradeUrl ?? self::SITE . '/pricing');
        }

        return new TranscriptException(
            $code,
            $message,
            'transcriptyt',
            $status,
            $retryAfter,
            $upgradeUrl,
            $response->headers['x-request-id'] ?? null,
        );
    }
}
