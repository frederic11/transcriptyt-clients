package transcriptyt

import (
	"net/url"
	"regexp"
	"strings"
)

var (
	videoIDPattern   = regexp.MustCompile(`^[A-Za-z0-9_-]{11}$`)
	channelIDPattern = regexp.MustCompile(`^UC[A-Za-z0-9_-]{22}$`)
	handlePattern    = regexp.MustCompile(`^[A-Za-z0-9._-]{3,30}$`)
	forbiddenPattern = regexp.MustCompile(`[\\\x00-\x20\x7f-\x{9f}]`)
	videoPathPattern = regexp.MustCompile(`^/(?:shorts|embed|live|v)/([^/]+)`)
	channelPattern   = regexp.MustCompile(`^/(?:channel/(UC[^/]+)|(@[^/]+))(?:/|$)`)
)

// ExtractVideoID returns the 11-character ID from an ID or a YouTube video URL.
func ExtractVideoID(value string) (string, bool) {
	value = strings.TrimSpace(value)
	if videoIDPattern.MatchString(value) {
		return value, true
	}
	u, short := youtubeURL(value)
	if u == nil {
		return "", false
	}
	var candidate string
	if short {
		candidate, _, _ = strings.Cut(strings.TrimLeft(u.EscapedPath(), "/"), "/")
	} else if candidate = u.Query().Get("v"); candidate == "" {
		if match := videoPathPattern.FindStringSubmatch(u.EscapedPath()); match != nil {
			candidate = match[1]
		}
	}
	return candidate, videoIDPattern.MatchString(candidate)
}

// ExtractChannelRef returns a UC... channel ID or an @handle from an ID, handle or channel URL.
func ExtractChannelRef(value string) (string, bool) {
	value = strings.TrimSpace(value)
	if strings.Contains(value, "/") {
		u, short := youtubeURL(value)
		if u == nil || short {
			return "", false
		}
		match := channelPattern.FindStringSubmatch(u.EscapedPath())
		if match == nil {
			return "", false
		}
		value = match[1] + match[2]
	}
	if channelIDPattern.MatchString(value) {
		return value, true
	}
	handle := strings.TrimPrefix(value, "@")
	return "@" + handle, handlePattern.MatchString(handle)
}

// youtubeURL parses an http(s) YouTube URL without credentials, or returns nil.
func youtubeURL(value string) (u *url.URL, short bool) {
	if forbiddenPattern.MatchString(value) {
		return nil, false
	}
	if before, _, _ := strings.Cut(value, "?"); !strings.Contains(before, "://") {
		value = "https://" + value
	}
	u, err := url.Parse(value)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.User != nil {
		return nil, false
	}
	host := strings.TrimSuffix(strings.ToLower(u.Hostname()), ".")
	if host == "youtu.be" || host == "www.youtu.be" {
		return u, true
	}
	for _, domain := range []string{"youtube.com", "youtube-nocookie.com"} {
		if host == domain || strings.HasSuffix(host, "."+domain) {
			return u, false
		}
	}
	return nil, false
}
