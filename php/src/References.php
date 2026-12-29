<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** Reduces YouTube video and channel references to the IDs the API takes. */
final class References
{
    /** The 11-character ID from an ID or a YouTube video URL, or null. */
    public static function videoId(string $value): ?string
    {
        $value = trim($value);
        if (self::isVideoId($value)) {
            return $value;
        }
        $url = self::youtubeUrl($value);
        if ($url === null) {
            return null;
        }
        if ($url['short']) {
            $candidate = explode('/', ltrim($url['path'], '/'))[0];
        } else {
            parse_str($url['query'], $query);
            $candidate = $query['v'] ?? '';
            if ($candidate === '' && preg_match('~^/(?:shorts|embed|live|v)/([^/]+)~', $url['path'], $match)) {
                $candidate = $match[1];
            }
        }

        return is_string($candidate) && self::isVideoId($candidate) ? $candidate : null;
    }

    /** A UC... channel ID or an @handle from an ID, handle or channel URL, or null. */
    public static function channel(string $value): ?string
    {
        $value = trim($value);
        if (str_contains($value, '/')) {
            $url = self::youtubeUrl($value);
            if (
                $url === null || $url['short']
                || !preg_match('~^/(?:channel/(UC[^/]+)|(@[^/]+))(?:/|\z)~', $url['path'], $match)
            ) {
                return null;
            }
            $value = $match[2] ?? $match[1];
        }
        if (preg_match('/^UC[A-Za-z0-9_-]{22}\z/', $value)) {
            return $value;
        }
        $handle = str_starts_with($value, '@') ? substr($value, 1) : $value;

        return preg_match('/^[A-Za-z0-9._-]{3,30}\z/', $handle) ? "@$handle" : null;
    }

    private static function isVideoId(string $value): bool
    {
        return preg_match('/^[A-Za-z0-9_-]{11}\z/', $value) === 1;
    }

    /** @return array{path: string, query: string, short: bool}|null for an http(s) YouTube URL without credentials */
    private static function youtubeUrl(string $value): ?array
    {
        // /u also refuses text that is not UTF-8 (preg_match returns false).
        if (preg_match('/[\\\\\x{00}-\x{20}\x{7f}-\x{9f}]/u', $value) !== 0) {
            return null;
        }
        if (!str_contains(explode('?', $value, 2)[0], '://')) {
            $value = "https://$value";
        }
        $url = parse_url($value);
        if (
            !is_array($url) || !in_array(strtolower($url['scheme'] ?? ''), ['http', 'https'], true)
            || isset($url['user']) || isset($url['pass'])
        ) {
            return null;
        }
        $host = preg_replace('/\.\z/', '', strtolower($url['host'] ?? ''));
        $short = $host === 'youtu.be' || $host === 'www.youtu.be';
        $known = $short;
        foreach (['youtube.com', 'youtube-nocookie.com'] as $domain) {
            $known = $known || $host === $domain || str_ends_with($host, ".$domain");
        }

        return $known ? ['path' => $url['path'] ?? '', 'query' => $url['query'] ?? '', 'short' => $short] : null;
    }
}
