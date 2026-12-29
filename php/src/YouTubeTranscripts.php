<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/**
 * Fetches captions straight from YouTube, the way youtube-transcript-api for Python
 * does (MIT, https://github.com/jdepoix/youtube-transcript-api).
 *
 * With fallback: true, a request YouTube blocks is repeated through the Transcriptyt API.
 * That sends the video ID and options there and uses your quota. Without it, nothing is
 * ever sent to Transcriptyt, even if an API key is set.
 */
final class YouTubeTranscripts
{
    private const YOUTUBE = 'https://www.youtube.com';
    private const CONTEXT = ['client' => ['clientName' => 'ANDROID', 'clientVersion' => '20.10.38']];
    private const CONSENT_FORM = 'action="https://consent.youtube.com/s"';
    private const KEPT_TAGS = '~</?(?!/?(?:strong|em|b|i|mark|small|del|ins|sub|sup)\b).*?\b>~i';
    private const BLOCKED = 'YouTube is blocking requests from this IP address. Pass a CurlTransport with a proxy as transport, '
        . 'or continue through the paid Transcriptyt API with fallback: true and TRANSCRIPTYT_API_KEY '
        . '(https://transcriptyt.com).';

    private readonly ?TranscriptytClient $client;

    /**
     * @param (\Closure(FallbackEvent): void)|null $onFallback called before each fallback request; throw to stop it
     * @param Transport $transport for YouTube
     * @param Transport $apiTransport for Transcriptyt
     */
    public function __construct(
        bool $fallback = false,
        #[\SensitiveParameter] ?string $apiKey = null,
        string $apiUrl = TranscriptytClient::DEFAULT_API_URL,
        private readonly ?\Closure $onFallback = null,
        private readonly float $timeout = 30.0,
        float $apiTimeout = 90.0,
        private readonly Transport $transport = new CurlTransport(),
        Transport $apiTransport = new CurlTransport(),
    ) {
        $this->client = $fallback ? new TranscriptytClient($apiKey, $apiUrl, $apiTimeout, $apiTransport) : null;
    }

    /**
     * The transcript of a video, given its ID or URL.
     *
     * @param list<string> $languages in priority order
     * @param string $type "any" (manual captions first), "manual" or "generated"
     */
    public function fetch(
        string $video,
        array $languages = ['en'],
        string $type = 'any',
        bool $preserveFormatting = false,
    ): Transcript {
        $id = TranscriptytClient::requireVideoId($video);

        return $this->withFallback(
            $id,
            'fetch',
            fn () => $this->fetchDirect($id, $languages, $type, $preserveFormatting),
            fn (TranscriptytClient $client) => $client->fetch(
                $id,
                array_slice(array_values(array_unique($languages)), 0, TranscriptytClient::MAX_LANGUAGES),
                $type,
                $preserveFormatting,
            ),
        );
    }

    /** The caption tracks of a video, given its ID or URL. */
    public function list(string $video): TranscriptList
    {
        $id = TranscriptytClient::requireVideoId($video);

        return $this->withFallback(
            $id,
            'list',
            fn () => new TranscriptList($id, array_column($this->tracks($id)[0], 'track'), 'youtube'),
            fn (TranscriptytClient $client) => $client->list($id),
        );
    }

    /**
     * @template T
     *
     * @param \Closure(): T $direct
     * @param \Closure(TranscriptytClient): T $paid
     *
     * @return T
     */
    private function withFallback(string $id, string $operation, \Closure $direct, \Closure $paid): mixed
    {
        try {
            return $direct();
        } catch (TranscriptException $block) {
            if ($this->client === null || !in_array($block->errorCode, ['IpBlocked', 'RequestBlocked'], true)) {
                throw $block;
            }
        }
        if ($this->onFallback !== null) {
            ($this->onFallback)(new FallbackEvent($id, $operation, $block->errorCode));
        }
        try {
            return $paid($this->client);
        } catch (TranscriptException $e) {
            throw new TranscriptException(
                $e->errorCode,
                'YouTube blocked the direct request, and the Transcriptyt fallback failed. ' . $e->getMessage(),
                $e->source,
                $e->status,
                $e->retryAfter,
                $e->upgradeUrl,
                $e->requestId,
                $block,
            );
        }
    }

    /** @param list<string> $languages */
    private function fetchDirect(string $id, array $languages, string $type, bool $preserveFormatting): Transcript
    {
        [$tracks, $headers] = $this->tracks($id);
        $found = null;
        foreach ($languages as $code) {
            foreach ($tracks as $candidate) { // manual ones come first
                $track = $candidate['track'];
                if ($track->languageCode === $code && ($type === 'any' || $track->isGenerated === ($type === 'generated'))) {
                    $found = $candidate;
                    break 2;
                }
            }
        }
        if ($found === null) {
            $available = array_map(
                fn (array $t) => $t['track']->languageCode . ($t['track']->isGenerated ? ' (auto-generated)' : ''),
                $tracks,
            );
            throw self::error('NoTranscriptFound', 'No ' . ($type === 'any' ? '' : "$type ") . 'transcript in: '
                . implode(', ', $languages) . '. Available: ' . (implode(', ', $available) ?: 'none') . '.');
        }
        if (str_contains($found['url'], '&exp=xpe')) {
            throw self::error('PoTokenRequired', "YouTube requires a PO token for this video's captions.");
        }
        $body = $this->request('GET', $found['url'], $headers);
        if (trim($body) === '') { // how YouTube answers a soft-blocked download
            throw self::error('RequestBlocked', self::BLOCKED);
        }
        $track = $found['track'];

        return new Transcript(
            $id,
            $track->language,
            $track->languageCode,
            $track->isGenerated,
            self::parseCaptions($body, $preserveFormatting),
            'youtube',
        );
    }

    /**
     * The tracks, manual ones first, and the headers (the consent cookie) for the download.
     *
     * @return array{list<array{track: Track, url: string}>, array<string, string>}
     */
    private function tracks(string $id): array
    {
        [$html, $headers] = $this->watchPage($id);
        if (!preg_match('/"INNERTUBE_API_KEY":\s*"([a-zA-Z0-9_-]+)"/', $html, $key)) {
            throw str_contains($html, 'class="g-recaptcha"') ? self::error('IpBlocked', self::BLOCKED) : self::unparsable();
        }
        $player = json_decode($this->request(
            'POST',
            self::YOUTUBE . '/youtubei/v1/player?key=' . $key[1],
            $headers + ['Content-Type' => 'application/json'],
            json_encode(['context' => self::CONTEXT, 'videoId' => $id], JSON_THROW_ON_ERROR),
        ), true);
        if (!is_array($player)) {
            throw self::unparsable();
        }
        self::assertPlayable($player['playabilityStatus'] ?? null);
        $found = $player['captions']['playerCaptionsTracklistRenderer']['captionTracks']
            ?? throw self::error('TranscriptsDisabled', 'Captions are disabled for this video.');
        $manual = $generated = [];
        foreach (is_array($found) ? $found : throw self::unparsable() as $data) {
            $code = $data['languageCode'] ?? null;
            $url = $data['baseUrl'] ?? null;
            if (!is_string($code) || !is_string($url)) {
                throw self::unparsable();
            }
            $language = $data['name']['runs'][0]['text'] ?? $data['name']['simpleText'] ?? $code;
            $isGenerated = ($data['kind'] ?? '') === 'asr';
            $track = [
                'track' => new Track((string) $language, $code, $isGenerated, ($data['isTranslatable'] ?? false) === true),
                'url' => str_replace('&fmt=srv3', '', $url),
            ];
            $isGenerated ? $generated[] = $track : $manual[] = $track;
        }

        return [[...$manual, ...$generated], $headers];
    }

    /** @return array{string, array<string, string>} the page and the headers for the next requests */
    private function watchPage(string $id): array
    {
        $url = self::YOUTUBE . "/watch?v=$id";
        $headers = [];
        $html = $this->request('GET', $url, $headers);
        if (str_contains($html, self::CONSENT_FORM)) {
            if (preg_match('/name="v" value="([\x21\x23-\x3a\x3c-\x7e]+)"/', $html, $value)) {
                $headers['Cookie'] = "CONSENT=YES+$value[1]";
                $html = $this->request('GET', $url, $headers);
            }
            if (str_contains($html, self::CONSENT_FORM)) {
                throw self::error('ConsentCookieFailed', "YouTube's cookie consent page could not be passed.");
            }
        }

        return [$html, $headers];
    }

    private static function assertPlayable(mixed $playability): void
    {
        $status = is_array($playability) ? $playability['status'] ?? 'OK' : 'OK';
        if ($status === 'OK') {
            return;
        }
        $reason = is_string($playability['reason'] ?? null) ? str_replace("\u{2019}", "'", $playability['reason']) : '';
        if ($status === 'LOGIN_REQUIRED') {
            if (str_starts_with($reason, "Sign in to confirm you're not a bot")) {
                throw self::error('RequestBlocked', self::BLOCKED);
            }
            if (
                str_starts_with($reason, 'Sign in to confirm your age')
                || $reason === 'This video may be inappropriate for some users.'
            ) {
                throw self::error('AgeRestricted', 'This video is age-restricted.');
            }
        }
        if ($status === 'ERROR' && $reason === 'This video is unavailable') {
            throw self::error('VideoUnavailable', 'This video is no longer available.');
        }
        $runs = $playability['errorScreen']['playerErrorMessageRenderer']['subreason']['runs'] ?? [];
        $details = is_array($runs) ? implode('', array_column($runs, 'text')) : '';
        throw self::error('VideoUnplayable', 'The video is unplayable: ' . ($reason ?: 'no reason given')
            . ($details === '' ? '' : " ($details)"));
    }

    /** @param array<string, string> $headers */
    private function request(string $method, string $url, array $headers, ?string $body = null): string
    {
        try {
            $response = $this->transport->send(
                $method,
                $url,
                ['Accept-Language' => 'en-US'] + $headers,
                $body,
                $this->timeout,
                true,
            );
        } catch (TransportException $e) {
            throw $e->timedOut
                ? self::error('Timeout', 'YouTube did not answer in time.')
                : self::error('NetworkError', 'Could not reach YouTube.');
        }
        $status = $response->status;
        if ($status === 429) {
            throw self::error('IpBlocked', self::BLOCKED, 429);
        }

        return $status >= 200 && $status < 300
            ? $response->body
            : throw self::error('YouTubeRequestFailed', "YouTube answered with HTTP $status.", $status);
    }

    /** @return list<Snippet> */
    private static function parseCaptions(string $xml, bool $preserveFormatting): array
    {
        if (!preg_match('~<transcript[\s/>]~', $xml)) {
            throw self::unparsable();
        }
        preg_match_all('~<text\b([^>]*?)(?:/>|>(.*?)</text>)~s', $xml, $matches, PREG_SET_ORDER);
        $snippets = [];
        foreach ($matches as $match) {
            if (($match[2] ?? '') === '') {
                continue;
            }
            $start = preg_match('/\bstart="([^"]*)"/', $match[1], $value) ? $value[1] : '';
            $duration = preg_match('/\bdur="([^"]*)"/', $match[1], $value) ? $value[1] : '0';
            if (!is_numeric($start) || !is_numeric($duration)) {
                throw self::unparsable();
            }
            // Escaped twice: once as XML, once as the HTML inside it.
            $text = self::unescape(self::unescape($match[2]));
            $text = preg_replace($preserveFormatting ? self::KEPT_TAGS : '/<[^>]*>/', '', $text);
            $snippets[] = new Snippet($text, (float) $start, (float) $duration);
        }

        return $snippets;
    }

    private static function unescape(string $text): string
    {
        return html_entity_decode($text, ENT_QUOTES | ENT_HTML5, 'UTF-8');
    }

    private static function unparsable(): TranscriptException
    {
        return self::error('YouTubeDataUnparsable', "YouTube's answer could not be read. It may have changed its format.");
    }

    private static function error(string $code, string $message, ?int $status = null): TranscriptException
    {
        return new TranscriptException($code, $message, 'youtube', $status);
    }
}
