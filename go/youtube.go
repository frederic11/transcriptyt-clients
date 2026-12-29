package transcriptyt

import (
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"html"
	"net/http"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

const (
	youtube     = "https://www.youtube.com"
	consentForm = `action="https://consent.youtube.com/s"`
	blocked     = "YouTube is blocking requests from this IP address. Set HTTPClient to one that uses a proxy, or continue " +
		"through the paid Transcriptyt API with Fallback: true and TRANSCRIPTYT_API_KEY (https://transcriptyt.com)."
)

var (
	innertubeKey = regexp.MustCompile(`"INNERTUBE_API_KEY":\s*"([a-zA-Z0-9_-]+)"`)
	consentValue = regexp.MustCompile(`name="v" value="([\x21\x23-\x3a\x3c-\x7e]+)"`)
	anyTag       = regexp.MustCompile(`<[^>]*>`)
	keptTag      = regexp.MustCompile(`(?i)^</?(?:strong|em|b|i|mark|small|del|ins|sub|sup)\b`)
)

// FallbackEvent is passed to OnFallback just before a request that uses Transcriptyt quota.
type FallbackEvent struct {
	VideoID   string
	Operation string // "fetch" or "list"
	Reason    string // "IpBlocked" or "RequestBlocked"
}

// YouTubeOptions configures YouTubeTranscripts. The zero value fetches from YouTube only.
type YouTubeOptions struct {
	// Fallback repeats a request that YouTube blocked through the Transcriptyt API. That
	// sends the video ID and options there and uses your quota. When it is false, nothing is
	// ever sent to Transcriptyt, even if an API key is set.
	Fallback bool
	// OnFallback is called before each fallback request. Return an error to stop it.
	OnFallback func(FallbackEvent) error
	// API configures the fallback.
	API ClientOptions
	// HTTPClient is used for YouTube. Default: a client with a 30 s timeout.
	HTTPClient *http.Client
}

// YouTubeTranscripts fetches captions straight from YouTube, the way youtube-transcript-api
// for Python does (MIT, https://github.com/jdepoix/youtube-transcript-api).
type YouTubeTranscripts struct {
	http       *http.Client
	client     *Client
	onFallback func(FallbackEvent) error
}

// NewYouTubeTranscripts fails only when Fallback is set and the API options are not usable.
func NewYouTubeTranscripts(options YouTubeOptions) (*YouTubeTranscripts, error) {
	result := &YouTubeTranscripts{http: options.HTTPClient, onFallback: options.OnFallback}
	if result.http == nil {
		result.http = &http.Client{Timeout: 30 * time.Second}
	}
	if options.Fallback {
		client, err := NewClient(options.API)
		if err != nil {
			return nil, err
		}
		result.client = client
	}
	return result, nil
}

// Fetch returns the transcript of a video, given its ID or URL.
func (y *YouTubeTranscripts) Fetch(ctx context.Context, video string, options *FetchOptions) (*Transcript, error) {
	id, err := requireVideoID(video)
	if err != nil {
		return nil, err
	}
	o := options.resolved()
	result, err := y.fetchDirect(ctx, id, o)
	if err == nil {
		return result, nil
	}
	return withFallback(y, id, "fetch", err, func(client *Client) (*Transcript, error) {
		var languages []string
		for _, code := range o.Languages {
			if len(languages) < maxLanguages && !slices.Contains(languages, code) {
				languages = append(languages, code)
			}
		}
		o.Languages = languages
		return client.Fetch(ctx, id, &o)
	})
}

// List returns the caption tracks of a video, given its ID or URL.
func (y *YouTubeTranscripts) List(ctx context.Context, video string) (*TranscriptList, error) {
	id, err := requireVideoID(video)
	if err != nil {
		return nil, err
	}
	tracks, _, err := y.tracks(ctx, id)
	if err != nil {
		return withFallback(y, id, "list", err, func(client *Client) (*TranscriptList, error) {
			return client.List(ctx, id)
		})
	}
	result := &TranscriptList{VideoID: id, Transcripts: []Track{}, Source: "youtube"}
	for _, track := range tracks {
		result.Transcripts = append(result.Transcripts, track.Track)
	}
	return result, nil
}

func withFallback[T any](y *YouTubeTranscripts, id, operation string, direct error, paid func(*Client) (*T, error)) (*T, error) {
	var block *Error
	if y.client == nil || !errors.As(direct, &block) || (block.Code != "IpBlocked" && block.Code != "RequestBlocked") {
		return nil, direct
	}
	if y.onFallback != nil {
		if err := y.onFallback(FallbackEvent{VideoID: id, Operation: operation, Reason: block.Code}); err != nil {
			return nil, err
		}
	}
	result, err := paid(y.client)
	var failure *Error
	if errors.As(err, &failure) {
		wrapped := *failure
		wrapped.Message = "YouTube blocked the direct request, and the Transcriptyt fallback failed. " + failure.Message
		wrapped.Cause = block
		return nil, &wrapped
	}
	return result, err
}

type directTrack struct {
	Track
	url string
}

func (y *YouTubeTranscripts) fetchDirect(ctx context.Context, id string, o FetchOptions) (*Transcript, error) {
	tracks, headers, err := y.tracks(ctx, id)
	if err != nil {
		return nil, err
	}
	track := findTrack(tracks, o)
	if track == nil {
		available := make([]string, len(tracks))
		for i, t := range tracks {
			available[i] = t.LanguageCode
			if t.IsGenerated {
				available[i] += " (auto-generated)"
			}
		}
		return nil, youtubeError("NoTranscriptFound", fmt.Sprintf("No transcript of type %q in: %s. Available: %s.",
			o.Type, strings.Join(o.Languages, ", "), strings.Join(available, ", ")))
	}
	if strings.Contains(track.url, "&exp=xpe") {
		return nil, youtubeError("PoTokenRequired", "YouTube requires a PO token for this video's captions.")
	}
	body, err := y.request(ctx, http.MethodGet, track.url, headers, nil)
	if err != nil {
		return nil, err
	}
	if strings.TrimSpace(body) == "" { // how YouTube answers a soft-blocked download
		return nil, youtubeError("RequestBlocked", blocked)
	}
	snippets, err := parseCaptions(body, o.PreserveFormatting)
	if err != nil {
		return nil, err
	}
	return &Transcript{
		VideoID: id, Language: track.Language, LanguageCode: track.LanguageCode, IsGenerated: track.IsGenerated,
		Snippets: snippets, Source: "youtube",
	}, nil
}

// findTrack relies on manual tracks coming first.
func findTrack(tracks []directTrack, o FetchOptions) *directTrack {
	for _, code := range o.Languages {
		for i, t := range tracks {
			if t.LanguageCode == code && (o.Type == "any" || t.IsGenerated == (o.Type == "generated")) {
				return &tracks[i]
			}
		}
	}
	return nil
}

type playability struct {
	Status      string `json:"status"`
	Reason      string `json:"reason"`
	ErrorScreen struct {
		Renderer struct {
			Subreason struct {
				Runs []struct {
					Text string `json:"text"`
				} `json:"runs"`
			} `json:"subreason"`
		} `json:"playerErrorMessageRenderer"`
	} `json:"errorScreen"`
}

type playerResponse struct {
	Playability playability `json:"playabilityStatus"`
	Captions    struct {
		Renderer struct {
			Tracks []struct {
				BaseURL string `json:"baseUrl"`
				Name    struct {
					SimpleText string `json:"simpleText"`
					Runs       []struct {
						Text string `json:"text"`
					} `json:"runs"`
				} `json:"name"`
				LanguageCode   string `json:"languageCode"`
				Kind           string `json:"kind"`
				IsTranslatable bool   `json:"isTranslatable"`
			} `json:"captionTracks"`
		} `json:"playerCaptionsTracklistRenderer"`
	} `json:"captions"`
}

// tracks also returns the headers (the consent cookie) for the caption download.
func (y *YouTubeTranscripts) tracks(ctx context.Context, id string) ([]directTrack, http.Header, error) {
	page, headers, err := y.watchPage(ctx, id)
	if err != nil {
		return nil, nil, err
	}
	key := innertubeKey.FindStringSubmatch(page)
	if key == nil {
		if strings.Contains(page, `class="g-recaptcha"`) {
			return nil, nil, youtubeError("IpBlocked", blocked)
		}
		return nil, nil, unparsable()
	}
	body, err := y.request(ctx, http.MethodPost, youtube+"/youtubei/v1/player?key="+key[1], headers, map[string]any{
		"context": map[string]any{"client": map[string]string{"clientName": "ANDROID", "clientVersion": "20.10.38"}},
		"videoId": id,
	})
	if err != nil {
		return nil, nil, err
	}
	var player playerResponse
	if json.Unmarshal([]byte(body), &player) != nil {
		return nil, nil, unparsable()
	}
	if err := player.Playability.check(); err != nil {
		return nil, nil, err
	}
	if player.Captions.Renderer.Tracks == nil {
		return nil, nil, youtubeError("TranscriptsDisabled", "Captions are disabled for this video.")
	}
	var manual, generated []directTrack
	for _, t := range player.Captions.Renderer.Tracks {
		if t.BaseURL == "" || t.LanguageCode == "" {
			return nil, nil, unparsable()
		}
		language := t.Name.SimpleText
		if len(t.Name.Runs) > 0 {
			language = t.Name.Runs[0].Text
		}
		track := directTrack{
			Track: Track{Language: language, LanguageCode: t.LanguageCode, IsGenerated: t.Kind == "asr", IsTranslatable: t.IsTranslatable},
			url:   strings.Replace(t.BaseURL, "&fmt=srv3", "", 1),
		}
		if track.IsGenerated {
			generated = append(generated, track)
		} else {
			manual = append(manual, track)
		}
	}
	return append(manual, generated...), headers, nil
}

func (y *YouTubeTranscripts) watchPage(ctx context.Context, id string) (string, http.Header, error) {
	headers := http.Header{"Accept-Language": {"en-US"}}
	address := youtube + "/watch?v=" + id
	page, err := y.request(ctx, http.MethodGet, address, headers, nil)
	if err != nil || !strings.Contains(page, consentForm) {
		return page, headers, err
	}
	if value := consentValue.FindStringSubmatch(page); value != nil {
		headers.Set("Cookie", "CONSENT=YES+"+value[1])
		page, err = y.request(ctx, http.MethodGet, address, headers, nil)
		if err != nil || !strings.Contains(page, consentForm) {
			return page, headers, err
		}
	}
	return "", nil, youtubeError("ConsentCookieFailed", "YouTube's cookie consent page could not be passed.")
}

func (y *YouTubeTranscripts) request(ctx context.Context, method, address string, headers http.Header, body any) (string, error) {
	data, response, err := doRequest(ctx, y.http, method, address, headers, body, "YouTube", "youtube")
	if err != nil {
		return "", err
	}
	switch status := response.StatusCode; {
	case status == http.StatusTooManyRequests:
		return "", &Error{Code: "IpBlocked", Message: blocked, Source: "youtube", Status: status}
	case status < 200 || status > 299:
		return "", &Error{Code: "YouTubeRequestFailed", Message: fmt.Sprintf("YouTube answered with HTTP %d.", status), Source: "youtube", Status: status}
	}
	return string(data), nil
}

func (p *playability) check() error {
	if p.Status == "" || p.Status == "OK" {
		return nil
	}
	reason := strings.ReplaceAll(p.Reason, "\u2019", "'")
	switch {
	case p.Status == "LOGIN_REQUIRED" && strings.HasPrefix(reason, "Sign in to confirm you're not a bot"):
		return youtubeError("RequestBlocked", blocked)
	case p.Status == "LOGIN_REQUIRED" && (strings.HasPrefix(reason, "Sign in to confirm your age") ||
		reason == "This video may be inappropriate for some users."):
		return youtubeError("AgeRestricted", "This video is age-restricted.")
	case p.Status == "ERROR" && reason == "This video is unavailable":
		return youtubeError("VideoUnavailable", "This video is no longer available.")
	}
	if reason == "" {
		reason = "no reason given"
	}
	details := ""
	for _, run := range p.ErrorScreen.Renderer.Subreason.Runs {
		details += run.Text
	}
	if details != "" {
		details = " (" + details + ")"
	}
	return youtubeError("VideoUnplayable", "The video is unplayable: "+reason+details)
}

func parseCaptions(body string, preserveFormatting bool) ([]Snippet, error) {
	var document struct {
		XMLName xml.Name `xml:"transcript"`
		Texts   []struct {
			Start    string `xml:"start,attr"`
			Duration string `xml:"dur,attr"`
			Text     string `xml:",chardata"`
		} `xml:"text"`
	}
	if xml.Unmarshal([]byte(body), &document) != nil {
		return nil, unparsable()
	}
	snippets := []Snippet{}
	for _, t := range document.Texts {
		if t.Text == "" {
			continue
		}
		start, err := strconv.ParseFloat(t.Start, 64)
		if err != nil {
			return nil, unparsable()
		}
		duration := 0.0
		if t.Duration != "" {
			if duration, err = strconv.ParseFloat(t.Duration, 64); err != nil {
				return nil, unparsable()
			}
		}
		// The XML text is itself escaped HTML.
		text := anyTag.ReplaceAllStringFunc(html.UnescapeString(t.Text), func(tag string) string {
			if preserveFormatting && keptTag.MatchString(tag) {
				return tag
			}
			return ""
		})
		snippets = append(snippets, Snippet{Text: text, Start: start, Duration: duration})
	}
	return snippets, nil
}

func youtubeError(code, message string) error {
	return &Error{Code: code, Message: message, Source: "youtube"}
}

func unparsable() error {
	return youtubeError("YouTubeDataUnparsable", "YouTube's answer could not be read. It may have changed its format.")
}
