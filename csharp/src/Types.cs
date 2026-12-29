using System.Globalization;

namespace Transcriptyt.Client;

/// <summary>One caption. Times are in seconds.</summary>
public sealed record Snippet(string Text, double Start, double Duration);

/// <param name="Source">"youtube" or "transcriptyt" (which used quota).</param>
public sealed record Transcript(
    string VideoId, string Language, string LanguageCode, bool IsGenerated, IReadOnlyList<Snippet> Snippets, string Source);

/// <summary>A caption track that exists for a video.</summary>
public sealed record Track(string Language, string LanguageCode, bool IsGenerated, bool IsTranslatable);

/// <param name="Source">"youtube" or "transcriptyt" (which used quota).</param>
public sealed record TranscriptList(string VideoId, IReadOnlyList<Track> Transcripts, string Source);

/// <summary>Passed to OnFallback just before a request that uses Transcriptyt quota.</summary>
/// <param name="Operation">"fetch" or "list".</param>
/// <param name="Reason">"IpBlocked" or "RequestBlocked".</param>
public sealed record FallbackEvent(string VideoId, string Operation, string Reason);

public sealed record FetchOptions
{
    /// <summary>Language codes in priority order.</summary>
    public IReadOnlyList<string> Languages { get; init; } = ["en"];

    /// <summary>"any" (manual captions first), "manual" or "generated".</summary>
    public string Type { get; init; } = "any";

    /// <summary>Keep tags such as &lt;i&gt; and &lt;b&gt;.</summary>
    public bool PreserveFormatting { get; init; }
}

/// <summary>
/// Every failure of this library, except cancellation. When the fallback fails, InnerException is
/// the original YouTube block.
/// </summary>
public sealed class TranscriptException : Exception
{
    internal TranscriptException(string code, string message, string origin, Exception? inner = null)
        : base(message, inner)
    {
        Code = code;
        Origin = origin;
    }

    /// <summary>What happened: "IpBlocked", "TranscriptsDisabled", "TooManyRequests", ...</summary>
    public string Code { get; }

    /// <summary>Who said so: "youtube", "transcriptyt" or "client".</summary>
    public string Origin { get; }

    /// <summary>The HTTP status, if there was an answer.</summary>
    public int? Status { get; internal init; }

    /// <summary>Seconds to wait.</summary>
    public int? RetryAfter { get; internal init; }

    public string? UpgradeUrl { get; internal init; }

    /// <summary>Quote this when reporting a problem with the API.</summary>
    public string? RequestId { get; internal init; }
}

/// <summary>Snippets as text or subtitles. A cue ends when the next one starts.</summary>
public static class Formats
{
    /// <summary>Plain text without timestamps.</summary>
    public static string Text(IReadOnlyList<Snippet> snippets) => string.Join("\n", snippets.Select(s => s.Text));

    public static string Srt(IReadOnlyList<Snippet> snippets) =>
        string.Join("\n\n", snippets.Select((s, i) => $"{i + 1}\n{Times(snippets, i, ',')}\n{s.Text}")) + "\n";

    public static string WebVtt(IReadOnlyList<Snippet> snippets) =>
        "WEBVTT\n\n"
        + string.Join("\n\n", snippets.Select((s, i) => $"{Times(snippets, i, '.')}\n{s.Text.Replace("-->", "--&gt;")}"))
        + "\n";

    private static string Times(IReadOnlyList<Snippet> snippets, int i, char separator)
    {
        var end = snippets[i].Start + snippets[i].Duration;
        if (i + 1 < snippets.Count) end = Math.Min(end, snippets[i + 1].Start);
        return $"{Timestamp(snippets[i].Start, separator)} --> {Timestamp(end, separator)}";
    }

    private static string Timestamp(double seconds, char separator)
    {
        var ms = (long)Math.Round(seconds * 1000);
        return string.Create(
            CultureInfo.InvariantCulture,
            $"{ms / 3_600_000:00}:{ms / 60_000 % 60:00}:{ms / 1000 % 60:00}{separator}{ms % 1000:000}");
    }
}
