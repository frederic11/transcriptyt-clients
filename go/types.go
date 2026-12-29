// Package transcriptyt fetches YouTube transcripts from your own machine, with an opt-in
// fallback to the paid Transcriptyt API for when YouTube blocks you.
package transcriptyt

import (
	"fmt"
	"math"
	"strings"
)

// Snippet is one caption. Times are in seconds.
type Snippet struct {
	Text     string  `json:"text"`
	Start    float64 `json:"start"`
	Duration float64 `json:"duration"`
}

// Transcript is a fetched transcript. Source is "youtube" or "transcriptyt" (which used quota).
type Transcript struct {
	VideoID      string    `json:"video_id"`
	Language     string    `json:"language"`
	LanguageCode string    `json:"language_code"`
	IsGenerated  bool      `json:"is_generated"`
	Snippets     []Snippet `json:"snippets"`
	Source       string    `json:"source"`
}

// Track describes a caption track that exists for a video.
type Track struct {
	Language       string `json:"language"`
	LanguageCode   string `json:"language_code"`
	IsGenerated    bool   `json:"is_generated"`
	IsTranslatable bool   `json:"is_translatable"`
}

// TranscriptList is the caption tracks of a video, manual ones first.
type TranscriptList struct {
	VideoID     string  `json:"video_id"`
	Transcripts []Track `json:"transcripts"`
	Source      string  `json:"source"`
}

// FetchOptions may be nil: English, manual captions before automatic ones, no tags.
type FetchOptions struct {
	Languages          []string // in priority order
	Type               string   // "any" (default), "manual" or "generated"
	PreserveFormatting bool     // keep tags such as <i> and <b>
}

func (o *FetchOptions) resolved() FetchOptions {
	var result FetchOptions
	if o != nil {
		result = *o
	}
	if len(result.Languages) == 0 {
		result.Languages = []string{"en"}
	}
	if result.Type == "" {
		result.Type = "any"
	}
	return result
}

// Image is a thumbnail, avatar or banner.
type Image struct {
	URL    string `json:"url"`
	Width  int    `json:"width"`
	Height int    `json:"height"`
}

// VideoMetadata describes a video. Pointers are nil when YouTube does not say.
type VideoMetadata struct {
	VideoID           string   `json:"video_id"`
	Title             string   `json:"title"`
	Description       string   `json:"description"`
	Author            string   `json:"author"`
	ChannelID         string   `json:"channel_id"`
	LengthSeconds     int64    `json:"length_seconds"`
	ViewCount         *int64   `json:"view_count"`
	Keywords          []string `json:"keywords"`
	Thumbnails        []Image  `json:"thumbnails"`
	PublishDate       *string  `json:"publish_date"`
	IsLiveContent     bool     `json:"is_live_content"`
	IsMembersOnly     bool     `json:"is_members_only"`
	MembersOnlyReason *string  `json:"members_only_reason"`
}

// ChannelMetadata describes a channel. Pointers are nil when YouTube does not say.
type ChannelMetadata struct {
	ChannelID           string   `json:"channel_id"`
	Handle              *string  `json:"handle"`
	Title               string   `json:"title"`
	Description         string   `json:"description"`
	VanityURL           *string  `json:"vanity_url"`
	SubscriberCountText *string  `json:"subscriber_count_text"`
	VideoCount          *int64   `json:"video_count"`
	ViewCount           *int64   `json:"view_count"`
	Keywords            []string `json:"keywords"`
	Country             *string  `json:"country"`
	Avatars             []Image  `json:"avatars"`
	Banners             []Image  `json:"banners"`
	IsFamilySafe        *bool    `json:"is_family_safe"`
}

// Error is every failure of this library. Code says what happened ("IpBlocked",
// "TranscriptsDisabled", "TooManyRequests", ...) and Source who said so ("youtube",
// "transcriptyt" or "client"). When the fallback fails, Cause is the YouTube block.
type Error struct {
	Code       string
	Message    string
	Source     string
	Status     int  // HTTP status, or 0
	RetryAfter *int // seconds, or nil
	UpgradeURL string
	RequestID  string
	Cause      error
}

func (e *Error) Error() string { return e.Message }

func (e *Error) Unwrap() error { return e.Cause }

// Format returns the snippets as "text" (no timestamps), "srt" or "webvtt".
// A cue ends when the next one starts.
func Format(snippets []Snippet, format string) (string, error) {
	parts := make([]string, len(snippets))
	switch format {
	case "text":
		for i, s := range snippets {
			parts[i] = s.Text
		}
		return strings.Join(parts, "\n"), nil
	case "srt", "webvtt":
	default:
		return "", fmt.Errorf("unknown format %q: use text, srt or webvtt", format)
	}
	separator, header := ".", "WEBVTT\n\n"
	if format == "srt" {
		separator, header = ",", ""
	}
	for i, s := range snippets {
		end := s.Start + s.Duration
		if i+1 < len(snippets) {
			end = math.Min(end, snippets[i+1].Start)
		}
		cue := timestamp(s.Start, separator) + " --> " + timestamp(end, separator) + "\n"
		if format == "srt" {
			parts[i] = fmt.Sprintf("%d\n%s%s", i+1, cue, s.Text)
		} else {
			parts[i] = cue + strings.ReplaceAll(s.Text, "-->", "--&gt;")
		}
	}
	return header + strings.Join(parts, "\n\n") + "\n", nil
}

func timestamp(seconds float64, separator string) string {
	ms := int64(math.Round(seconds * 1000))
	return fmt.Sprintf("%02d:%02d:%02d%s%03d", ms/3600000, ms/60000%60, ms/1000%60, separator, ms%1000)
}
