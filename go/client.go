package transcriptyt

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// DefaultAPIURL is where the API lives.
const DefaultAPIURL = "https://api.transcriptyt.com"

const (
	maxLanguages = 10
	maxBody      = 32 << 20
	keyVariable  = "TRANSCRIPTYT_API_KEY"
	site         = "https://transcriptyt.com"
)

var (
	keyPattern        = regexp.MustCompile(`^[\x21-\x7e]+$`)
	retryAfterPattern = regexp.MustCompile(`^[0-9]{1,9}$`)
)

// ClientOptions configures a Client. The zero value works.
type ClientOptions struct {
	APIKey     string        // default: the TRANSCRIPTYT_API_KEY environment variable
	APIURL     string        // default: DefaultAPIURL
	Timeout    time.Duration // per request; default 90 s
	HTTPClient *http.Client  // its Transport and Jar are used; redirects are never followed
}

// Client is direct access to the Transcriptyt API. Every call uses your quota, so nothing
// is retried. The key is sent only to the API URL.
type Client struct {
	key  string
	url  string
	http *http.Client
}

// NewClient fails with code MissingApiKey, InvalidApiKey or InvalidApiUrl.
func NewClient(options ClientOptions) (*Client, error) {
	key := options.APIKey
	if key == "" {
		key = os.Getenv(keyVariable)
	}
	key = strings.TrimSpace(key)
	if key == "" {
		return nil, clientError("MissingApiKey", "No Transcriptyt API key: set APIKey or "+keyVariable+". Create a key at "+site+".")
	}
	if !keyPattern.MatchString(key) {
		return nil, clientError("InvalidApiKey", "The Transcriptyt API key contains spaces or invalid characters.")
	}
	base := strings.TrimSpace(options.APIURL)
	if base == "" {
		base = DefaultAPIURL
	}
	u, err := url.Parse(base)
	if err != nil || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" ||
		!(u.Scheme == "https" || (u.Scheme == "http" && isLocal(u.Hostname()))) {
		return nil, clientError("InvalidApiUrl", "The API URL must be an https:// URL without credentials or a query (http:// is allowed for localhost only).")
	}
	client := &http.Client{Timeout: options.Timeout}
	if options.HTTPClient != nil {
		client.Transport, client.Jar = options.HTTPClient.Transport, options.HTTPClient.Jar
	}
	if client.Timeout == 0 {
		client.Timeout = 90 * time.Second
	}
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	return &Client{key: key, url: strings.TrimRight(base, "/"), http: client}, nil
}

func isLocal(host string) bool {
	return host == "localhost" || host == "127.0.0.1" || host == "::1"
}

// Format keeps the key out of every fmt verb, including %+v and %#v.
func (c *Client) Format(state fmt.State, _ rune) {
	_, _ = io.WriteString(state, "transcriptyt.Client("+c.url+")")
}

// Fetch returns a transcript, given a video ID or URL.
func (c *Client) Fetch(ctx context.Context, video string, options *FetchOptions) (*Transcript, error) {
	body, err := requestBody(video, options, "json")
	if err != nil {
		return nil, err
	}
	var result Transcript
	if err := c.json(ctx, http.MethodPost, "/api/v1/transcript", body, &result, func() bool {
		return result.Snippets != nil && result.LanguageCode != ""
	}); err != nil {
		return nil, err
	}
	result.Source = "transcriptyt"
	return &result, nil
}

// FetchText returns a transcript formatted by the API: "text" (with timestamps), "srt" or "webvtt".
func (c *Client) FetchText(ctx context.Context, video, format string, options *FetchOptions) (string, error) {
	body, err := requestBody(video, options, format)
	if err != nil {
		return "", err
	}
	data, _, err := c.send(ctx, http.MethodPost, "/api/v1/transcript", body)
	return string(data), err
}

// List returns the transcripts that exist for a video.
func (c *Client) List(ctx context.Context, video string) (*TranscriptList, error) {
	id, err := requireVideoID(video)
	if err != nil {
		return nil, err
	}
	var result TranscriptList
	if err := c.json(ctx, http.MethodGet, "/api/v1/transcript/"+id+"/list", nil, &result, func() bool {
		return result.Transcripts != nil
	}); err != nil {
		return nil, err
	}
	result.Source = "transcriptyt"
	return &result, nil
}

// VideoMetadata returns a video's title, channel, length and so on.
func (c *Client) VideoMetadata(ctx context.Context, video string) (*VideoMetadata, error) {
	id, err := requireVideoID(video)
	if err != nil {
		return nil, err
	}
	var result VideoMetadata
	if err := c.json(ctx, http.MethodGet, "/api/v1/metadata/"+id, nil, &result, func() bool {
		return result.VideoID != ""
	}); err != nil {
		return nil, err
	}
	return &result, nil
}

// ChannelMetadata takes a UC... channel ID, an @handle or a channel URL.
func (c *Client) ChannelMetadata(ctx context.Context, channel string) (*ChannelMetadata, error) {
	ref, ok := ExtractChannelRef(channel)
	if !ok {
		return nil, clientError("InvalidChannelRef", "Expected a UC... channel ID, an @handle or a channel URL.")
	}
	var result ChannelMetadata
	if err := c.json(ctx, http.MethodGet, "/api/v1/channel/"+ref, nil, &result, func() bool {
		return result.ChannelID != ""
	}); err != nil {
		return nil, err
	}
	return &result, nil
}

func (c *Client) json(ctx context.Context, method, path string, body, target any, complete func() bool) error {
	data, response, err := c.send(ctx, method, path, body)
	if err != nil {
		return err
	}
	if json.Unmarshal(data, target) != nil || !complete() {
		return &Error{
			Code: "InvalidResponse", Message: "Transcriptyt sent an answer this client cannot read.", Source: "transcriptyt",
			Status: response.StatusCode, RequestID: response.Header.Get("X-Request-ID"),
		}
	}
	return nil
}

func (c *Client) send(ctx context.Context, method, path string, body any) ([]byte, *http.Response, error) {
	headers := http.Header{
		"Authorization": {"Bearer " + c.key},
		"Accept":        {"application/json, text/*;q=0.9"},
		"User-Agent":    {"transcriptyt-client-go/0.1.0"},
	}
	data, response, err := doRequest(ctx, c.http, method, c.url+path, headers, body, "Transcriptyt", "transcriptyt")
	if err != nil {
		return nil, nil, err
	}
	if response.StatusCode < 200 || response.StatusCode > 299 {
		return nil, nil, c.httpError(response, data)
	}
	return data, response, nil
}

func (c *Client) httpError(response *http.Response, body []byte) *Error {
	var data struct {
		Error      string `json:"error"`
		Message    string `json:"message"`
		UpgradeURL string `json:"upgrade_url"`
	}
	_ = json.Unmarshal(body, &data) // not JSON: a proxy's error page
	clean := func(value, fallback string) string {
		if value == "" {
			return fallback
		}
		runes := []rune(strings.ReplaceAll(value, c.key, "[redacted]"))
		return string(runes[:min(len(runes), 500)])
	}
	status := response.StatusCode
	result := &Error{
		Code: clean(data.Error, "HttpError"), Source: "transcriptyt", Status: status,
		UpgradeURL: clean(data.UpgradeURL, ""), RequestID: response.Header.Get("X-Request-ID"),
	}
	message := fmt.Sprintf("Transcriptyt answered %d %s: %s", status, result.Code, clean(data.Message, "no details given."))
	if status == http.StatusUnauthorized {
		message += " Check " + keyVariable + ", or create a new key at " + site + "."
	}
	if header := strings.TrimSpace(response.Header.Get("Retry-After")); retryAfterPattern.MatchString(header) {
		seconds, _ := strconv.Atoi(header)
		result.RetryAfter = &seconds
		message += " Retry after " + strconv.Itoa(seconds) + " seconds."
	}
	if status == http.StatusTooManyRequests && result.Code != "TooManyFailedAuthentications" {
		message += " Higher limits: " + clean(result.UpgradeURL, site+"/pricing")
	}
	result.Message = message
	return result
}

// doRequest leaves the text of network errors out: it can hold proxy credentials.
func doRequest(ctx context.Context, client *http.Client, method, address string, headers http.Header, body any, who, source string) ([]byte, *http.Response, error) {
	var reader io.Reader
	if body != nil {
		data, err := json.Marshal(body)
		if err != nil {
			return nil, nil, err
		}
		reader = bytes.NewReader(data)
	}
	request, err := http.NewRequestWithContext(ctx, method, address, reader)
	if err != nil {
		return nil, nil, &Error{Code: "NetworkError", Message: "Could not build the request to " + who + ".", Source: source}
	}
	request.Header = headers.Clone()
	if body != nil {
		request.Header.Set("Content-Type", "application/json")
	}
	response, err := client.Do(request)
	var data []byte
	if err == nil {
		defer response.Body.Close()
		data, err = io.ReadAll(io.LimitReader(response.Body, maxBody))
	}
	if err == nil {
		return data, response, nil
	}
	if ctx.Err() == context.Canceled {
		return nil, nil, context.Canceled
	}
	var timeout net.Error
	if errors.As(err, &timeout) && timeout.Timeout() {
		return nil, nil, &Error{Code: "Timeout", Message: who + " did not answer in time.", Source: source}
	}
	return nil, nil, &Error{Code: "NetworkError", Message: "Could not reach " + who + ".", Source: source}
}

func requestBody(video string, options *FetchOptions, format string) (map[string]any, error) {
	id, err := requireVideoID(video)
	if err != nil {
		return nil, err
	}
	o := options.resolved()
	return map[string]any{
		"video_id": id, "languages": o.Languages, "transcript_type": o.Type,
		"preserve_formatting": o.PreserveFormatting, "format": format,
	}, nil
}

func requireVideoID(video string) (string, error) {
	id, ok := ExtractVideoID(video)
	if !ok {
		return "", clientError("InvalidVideoId", "Expected an 11-character YouTube video ID or a video URL.")
	}
	return id, nil
}

func clientError(code, message string) error {
	return &Error{Code: code, Message: message, Source: "client"}
}
