using System.Text.RegularExpressions;

namespace Transcriptyt.Client;

/// <summary>Reduces YouTube video and channel references to the IDs the API takes.</summary>
public static partial class References
{
    [GeneratedRegex(@"^[A-Za-z0-9_-]{11}\z")]
    private static partial Regex VideoIdPattern();

    [GeneratedRegex(@"^UC[A-Za-z0-9_-]{22}\z")]
    private static partial Regex ChannelIdPattern();

    [GeneratedRegex(@"^[A-Za-z0-9._-]{3,30}\z")]
    private static partial Regex HandlePattern();

    [GeneratedRegex(@"[\\\u0000-\u0020\u007f-\u009f]")]
    private static partial Regex Forbidden();

    [GeneratedRegex(@"^/(?:shorts|embed|live|v)/([^/]+)")]
    private static partial Regex VideoPath();

    [GeneratedRegex(@"^/(?:channel/(UC[^/]+)|(@[^/]+))(?:/|\z)")]
    private static partial Regex ChannelPath();

    /// <summary>The 11-character ID from an ID or a YouTube video URL, or null.</summary>
    public static string? VideoId(string value)
    {
        value = value.Trim();
        if (VideoIdPattern().IsMatch(value)) return value;
        if (YouTubeUrl(value) is not var (url, isShort)) return null;
        string candidate;
        if (isShort)
        {
            candidate = url.AbsolutePath.TrimStart('/').Split('/')[0];
        }
        else
        {
            candidate = url.Query.TrimStart('?').Split('&')
                .Where(pair => pair.StartsWith("v=", StringComparison.Ordinal))
                .Select(pair => Uri.UnescapeDataString(pair[2..]))
                .FirstOrDefault("");
            if (candidate == "") candidate = VideoPath().Match(url.AbsolutePath).Groups[1].Value;
        }
        return VideoIdPattern().IsMatch(candidate) ? candidate : null;
    }

    /// <summary>A UC... channel ID or an @handle from an ID, handle or channel URL, or null.</summary>
    public static string? Channel(string value)
    {
        value = value.Trim();
        if (value.Contains('/'))
        {
            if (YouTubeUrl(value) is not (var url, false)) return null;
            var match = ChannelPath().Match(url.AbsolutePath);
            if (!match.Success) return null;
            value = match.Groups[1].Success ? match.Groups[1].Value : match.Groups[2].Value;
        }
        if (ChannelIdPattern().IsMatch(value)) return value;
        var handle = value.StartsWith('@') ? value[1..] : value;
        return HandlePattern().IsMatch(handle) ? "@" + handle : null;
    }

    /// <summary>The URL when it is an http(s) YouTube URL without credentials.</summary>
    private static (Uri Url, bool IsShort)? YouTubeUrl(string value)
    {
        if (Forbidden().IsMatch(value)) return null;
        if (!value.Split('?')[0].Contains("://")) value = "https://" + value;
        if (!Uri.TryCreate(value, UriKind.Absolute, out var url)
            || (url.Scheme != Uri.UriSchemeHttp && url.Scheme != Uri.UriSchemeHttps)
            || url.UserInfo != "")
        {
            return null;
        }
        var host = url.IdnHost.ToLowerInvariant();
        if (host.EndsWith('.')) host = host[..^1];
        if (host is "youtu.be" or "www.youtu.be") return (url, true);
        string[] domains = ["youtube.com", "youtube-nocookie.com"];
        return domains.Any(d => host == d || host.EndsWith("." + d, StringComparison.Ordinal)) ? (url, false) : null;
    }
}
