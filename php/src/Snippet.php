<?php

declare(strict_types=1);

namespace Transcriptyt\Client;

/** One caption. Times are in seconds. */
final class Snippet
{
    public function __construct(
        public readonly string $text,
        public readonly float $start,
        public readonly float $duration,
    ) {
    }

    /**
     * Snippets as "text" (no timestamps), "srt" or "webvtt". A cue ends when the next one starts.
     *
     * @param list<Snippet> $snippets
     */
    public static function format(array $snippets, string $format): string
    {
        if ($format === 'text') {
            return implode("\n", array_map(fn (Snippet $s) => $s->text, $snippets));
        }
        if ($format !== 'srt' && $format !== 'webvtt') {
            throw new \InvalidArgumentException('The format must be "text", "srt" or "webvtt".');
        }
        $srt = $format === 'srt';
        $cues = [];
        foreach ($snippets as $i => $snippet) {
            $end = min($snippet->start + $snippet->duration, $snippets[$i + 1]->start ?? INF);
            $separator = $srt ? ',' : '.';
            $time = self::timestamp($snippet->start, $separator) . ' --> ' . self::timestamp($end, $separator);
            $cues[] = $srt
                ? ($i + 1) . "\n$time\n$snippet->text"
                : "$time\n" . str_replace('-->', '--&gt;', $snippet->text);
        }

        return ($srt ? '' : "WEBVTT\n\n") . implode("\n\n", $cues) . "\n";
    }

    private static function timestamp(float $seconds, string $separator): string
    {
        $ms = (int) round($seconds * 1000);

        return sprintf(
            '%02d:%02d:%02d%s%03d',
            intdiv($ms, 3_600_000),
            intdiv($ms, 60_000) % 60,
            intdiv($ms, 1000) % 60,
            $separator,
            $ms % 1000,
        );
    }
}
