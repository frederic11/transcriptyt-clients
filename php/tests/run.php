<?php

// Runs ../contract/contract.json with no test framework: php tests/run.php
// No network: requests go to a stub transport. The socket tests run when MOCK_API_URL
// points to contract/mock_server.py.

declare(strict_types=1);

use Transcriptyt\Client\{FallbackEvent, References, Response, Snippet, TranscriptException, TranscriptytClient};
use Transcriptyt\Client\{Transport, TransportException, YouTubeTranscripts};

error_reporting(E_ALL);
set_error_handler(function (int $level, string $message, string $file, int $line): bool {
    if (!(error_reporting() & $level)) {
        return false; // silenced with @
    }
    throw new ErrorException($message, 0, $level, $file, $line);
});
spl_autoload_register(function (string $class): void {
    require __DIR__ . '/../src/' . substr($class, strlen('Transcriptyt\Client\\')) . '.php';
});

$contract = json_decode(file_get_contents(__DIR__ . '/../../contract/contract.json'), true, flags: JSON_THROW_ON_ERROR);
define('KEY', $contract['api_key']);

function check(bool $ok, string $what): void
{
    if (!$ok) {
        throw new LogicException($what);
    }
}

function same(mixed $expected, mixed $actual, string $what): void
{
    // == ignores the order of keys and 0 vs 0.0; the encoded form keeps types apart otherwise.
    check($expected == $actual && gettype($expected) === gettype($actual), "$what\n  want " . json_encode($expected) . "\n  got  " . json_encode($actual));
}

final class Stub implements Transport
{
    public function __construct(private array $contract, public array $exchanges)
    {
    }

    public function send(string $method, string $url, array $headers, ?string $body, float $timeout, bool $followRedirects): Response
    {
        $exchange = array_shift($this->exchanges);
        check($exchange !== null, "unexpected request: $method $url");
        $expected = $this->contract['requests'][$exchange['request']];
        $answer = $this->contract['responses'][$exchange['response']];
        same("$expected[method] $expected[url]", "$method $url", 'request');
        if (isset($expected['json'])) {
            same($expected['json'], json_decode($body, true), 'body');
            same('application/json', $headers['Content-Type'], 'type');
        }
        foreach ($expected['headers'] ?? [] as $name => $value) {
            check(str_contains($headers[$name] ?? '', $value), "header $name");
        }
        $api = str_starts_with($exchange['request'], 'api_');
        same($api ? 'Bearer ' . KEY : null, $headers['Authorization'] ?? null, 'Authorization');
        unset($headers['Authorization']);
        check(!str_contains($url . $body . implode(' ', $headers), KEY), 'key leaked');
        same(!$api, $followRedirects, 'redirects');
        if (isset($answer['network_error'])) {
            throw new TransportException($answer['network_error'] === 'timeout', KEY);
        }

        return new Response($answer['status'], array_change_key_case($answer['headers']), $answer['body']);
    }
}

/** Objects to arrays with snake_case names. */
function plain(mixed $value): mixed
{
    if (is_object($value)) {
        $result = [];
        foreach (get_object_vars($value) as $name => $item) {
            $result[strtolower(preg_replace('/[A-Z]/', '_$0', $name))] = plain($item);
        }

        return $result;
    }

    return is_array($value) ? array_map(plain(...), $value) : $value;
}

function dump(mixed $value): string
{
    ob_start();
    var_dump($value);

    return ob_get_clean() . print_r($value, true);
}

function run_case(array $case, Stub $stub, array &$events): mixed
{
    $args = $case['args'];
    $options = [];
    foreach (['api_key' => 'apiKey', 'api_url' => 'apiUrl', 'fallback' => 'fallback'] as $from => $to) {
        if (isset($case['client'][$from])) {
            $options[$to] = $case['client'][$from];
        }
    }
    if ($case['op'] === 'fetch' || $case['op'] === 'list') {
        $youtube = new YouTubeTranscripts(
            ...$options,
            transport: $stub,
            apiTransport: $stub,
            onFallback: function (FallbackEvent $event) use (&$events): void {
                $events[] = $event;
            },
        );
        if ($case['op'] === 'list') {
            return plain($youtube->list($args['video']));
        }

        return plain($youtube->fetch(
            $args['video'],
            $args['languages'] ?? ['en'],
            $args['type'] ?? 'any',
            $args['preserve_formatting'] ?? false,
        ));
    }
    $client = new TranscriptytClient(...$options, transport: $stub);
    check(!str_contains(dump($client), KEY), 'dumping the client shows the key');

    return match ($case['op']) {
        'api_fetch' => plain($client->fetch($args['video'])),
        'api_fetch_text' => $client->fetchText($args['video'], $args['format']),
        'api_list' => plain($client->list($args['video'])),
        'api_metadata' => $client->videoMetadata($args['video']),
        'api_channel' => $client->channelMetadata($args['channel']),
    };
}

$tests = [];
foreach ($contract['cases'] as $case) {
    $tests[$case['name']] = function () use ($case, $contract): void {
        putenv('TRANSCRIPTYT_API_KEY');
        foreach ($case['env'] as $name => $value) {
            putenv("$name=$value");
        }
        $stub = new Stub($contract, $case['http']);
        $events = [];
        try {
            $result = run_case($case, $stub, $events);
            check(isset($case['expect']['result']), 'expected an error');
            same($case['expect']['result'], $result, 'result');
        } catch (TranscriptException $e) {
            $expected = $case['expect']['error'] ?? throw $e;
            foreach ($expected['message_contains'] ?? [] as $part) {
                check(str_contains($e->getMessage(), $part), "message lacks $part: {$e->getMessage()}");
            }
            foreach ($expected['message_excludes'] ?? [] as $part) {
                check(!str_contains($e->getMessage(), $part), "message has $part");
            }
            $actual = [
                'code' => $e->errorCode, 'source' => $e->source, 'status' => $e->status, 'retry_after' => $e->retryAfter,
                'upgrade_url' => $e->upgradeUrl, 'request_id' => $e->requestId, 'cause' => $e->getPrevious()?->errorCode,
            ];
            $expected += ['cause' => null];
            unset($expected['message_contains'], $expected['message_excludes']);
            foreach ($expected as $name => $value) {
                same($value, $actual[$name], $name);
            }
            check(!str_contains((string) $e, KEY), 'the exception shows the key');
        }
        same([], $stub->exchanges, 'requests not made');
        same($case['fallback_events'], count($events), 'fallback events');
    };
}
$tests['video IDs'] = function () use ($contract): void {
    foreach ($contract['video_ids'] as $row) {
        same($row['output'], References::videoId($row['input']), $row['input']);
    }
};
$tests['channel references'] = function () use ($contract): void {
    foreach ($contract['channel_refs'] as $row) {
        same($row['output'], References::channel($row['input']), $row['input']);
    }
};
$tests['formats'] = function () use ($contract): void {
    foreach ($contract['formats'] as $row) {
        same($row['output'], Snippet::format(array_map(fn (array $s) => new Snippet(...$s), $row['snippets']), $row['format']), $row['format']);
    }
};
$mock = getenv('MOCK_API_URL');
$skipped = 0;
if ($mock) {
    $failure = function (string $video, string $url, float $timeout = 10): TranscriptException {
        try {
            (new TranscriptytClient(KEY, $url, $timeout))->fetch($video);
        } catch (TranscriptException $e) {
            return $e;
        }
        throw new LogicException('no error');
    };
    $tests['sockets: transcript'] = fn () => same('Grüße & 日本語', (new TranscriptytClient(KEY, $mock))->fetch('abcDEF12345')->snippets[1]->text, 'text');
    $tests['sockets: a redirect is not followed'] = function () use ($failure, $mock): void {
        same(307, $failure('redirect_01', $mock)->status, 'status');
        same('0', file_get_contents("$mock/redirected-requests"), 'followed');
    };
    $tests['sockets: limit'] = fn () => same(86400, $failure('limited_429', $mock)->retryAfter, 'retry after');
    $tests['sockets: timeout'] = fn () => same('Timeout', $failure('slow_answer', $mock, 0.5)->errorCode, 'code');
    $tests['sockets: unreachable'] = fn () => same('NetworkError', $failure('abcDEF12345', 'http://127.0.0.1:1')->errorCode, 'code');
} else {
    $skipped = 5;
}

$failed = 0;
foreach ($tests as $name => $test) {
    try {
        $test();
    } catch (Throwable $e) {
        ++$failed;
        echo "FAIL $name\n  ", get_class($e), ': ', $e->getMessage(), ' at ', basename($e->getFile()), ':', $e->getLine(), "\n";
    }
}
printf("PHP %s: %d tests, %d failed, %d skipped\n", PHP_VERSION, count($tests), $failed, $skipped);
exit($failed ? 1 : 0);
