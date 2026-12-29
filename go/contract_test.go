package transcriptyt

// Runs ../contract/contract.json. No network: requests go to a stub RoundTripper. The
// socket tests run when MOCK_API_URL points to contract/mock_server.py.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"reflect"
	"strings"
	"testing"
	"time"
)

type exchange struct{ Request, Response string }

type contractCase struct {
	Name string
	Op   string
	Args struct {
		Video, Channel, Format, Type string
		Languages                    []string
		PreserveFormatting           bool `json:"preserve_formatting"`
	}
	Client struct {
		APIKey   string `json:"api_key"`
		APIURL   string `json:"api_url"`
		Fallback bool
	}
	Env    map[string]string
	HTTP   []exchange
	Expect struct {
		Result any
		Error  map[string]any
	}
	FallbackEvents int `json:"fallback_events"`
}

var contract struct {
	APIKey   string `json:"api_key"`
	Requests map[string]struct {
		Method, URL string
		JSON        any
		Headers     map[string]string
	}
	Responses map[string]struct {
		Status       int
		Headers      map[string]string
		Body         string
		NetworkError string `json:"network_error"`
	}
	Cases    []contractCase
	VideoIDs []struct {
		Input  string
		Output *string
	} `json:"video_ids"`
	ChannelRefs []struct {
		Input  string
		Output *string
	} `json:"channel_refs"`
	Formats []struct {
		Format, Output string
		Snippets       []Snippet
	}
}

func TestMain(m *testing.M) {
	data, err := os.ReadFile("../contract/contract.json")
	if err == nil {
		err = json.Unmarshal(data, &contract)
	}
	if err != nil {
		panic(err)
	}
	os.Exit(m.Run())
}

type stub struct {
	t         *testing.T
	exchanges []exchange
}

type timeoutError struct{}

func (timeoutError) Error() string   { return contract.APIKey }
func (timeoutError) Timeout() bool   { return true }
func (timeoutError) Temporary() bool { return true }

func (s *stub) RoundTrip(r *http.Request) (*http.Response, error) {
	if len(s.exchanges) == 0 {
		s.t.Fatalf("unexpected request: %s %s", r.Method, r.URL)
	}
	next := s.exchanges[0]
	s.exchanges = s.exchanges[1:]
	expected, answer := contract.Requests[next.Request], contract.Responses[next.Response]
	if r.Method != expected.Method || r.URL.String() != expected.URL {
		s.t.Errorf("got %s %s, want %s %s", r.Method, r.URL, expected.Method, expected.URL)
	}
	var body []byte
	if r.Body != nil {
		body, _ = io.ReadAll(r.Body)
	}
	if expected.JSON != nil {
		var got any
		_ = json.Unmarshal(body, &got)
		if !reflect.DeepEqual(got, expected.JSON) || r.Header.Get("Content-Type") != "application/json" {
			s.t.Errorf("wrong body: %s", body)
		}
	}
	for name, value := range expected.Headers {
		if !strings.Contains(r.Header.Get(name), value) {
			s.t.Errorf("%s is %q", name, r.Header.Get(name))
		}
	}
	key := contract.APIKey
	if strings.HasPrefix(next.Request, "api_") {
		if r.Header.Get("Authorization") != "Bearer "+key {
			s.t.Error("wrong Authorization")
		}
	} else if strings.Contains(fmt.Sprint(r.Header), key) || r.Header.Get("Authorization") != "" {
		s.t.Error("key sent to YouTube")
	}
	if strings.Contains(r.URL.String()+string(body), key) {
		s.t.Error("key in URL or body")
	}
	switch answer.NetworkError {
	case "timeout":
		return nil, timeoutError{}
	case "connect":
		return nil, errors.New(key)
	}
	headers := http.Header{}
	for name, value := range answer.Headers {
		headers.Set(name, value)
	}
	return &http.Response{StatusCode: answer.Status, Header: headers, Body: io.NopCloser(strings.NewReader(answer.Body)), Request: r}, nil
}

func (c *contractCase) run(t *testing.T, s *stub, events *int) (any, error) {
	ctx := context.Background()
	httpClient := &http.Client{Transport: s}
	api := ClientOptions{APIKey: c.Client.APIKey, APIURL: c.Client.APIURL, HTTPClient: httpClient}
	options := &FetchOptions{Languages: c.Args.Languages, Type: c.Args.Type, PreserveFormatting: c.Args.PreserveFormatting}
	if c.Op == "fetch" || c.Op == "list" {
		youtube, err := NewYouTubeTranscripts(YouTubeOptions{
			Fallback: c.Client.Fallback, API: api, HTTPClient: httpClient,
			OnFallback: func(FallbackEvent) error { *events++; return nil },
		})
		if err != nil {
			return nil, err
		}
		if c.Op == "list" {
			return youtube.List(ctx, c.Args.Video)
		}
		return youtube.Fetch(ctx, c.Args.Video, options)
	}
	client, err := NewClient(api)
	if err != nil {
		return nil, err
	}
	if printed := fmt.Sprintf("%v %+v %#v %s", client, client, client, client); strings.Contains(printed, contract.APIKey) {
		t.Error("printing the client shows the key")
	}
	switch c.Op {
	case "api_fetch":
		return client.Fetch(ctx, c.Args.Video, options)
	case "api_fetch_text":
		return client.FetchText(ctx, c.Args.Video, c.Args.Format, options)
	case "api_list":
		return client.List(ctx, c.Args.Video)
	case "api_metadata":
		return client.VideoMetadata(ctx, c.Args.Video)
	case "api_channel":
		return client.ChannelMetadata(ctx, c.Args.Channel)
	}
	t.Fatalf("unknown op %s", c.Op)
	return nil, nil
}

func TestContract(t *testing.T) {
	for _, c := range contract.Cases {
		t.Run(c.Name, func(t *testing.T) {
			t.Setenv("TRANSCRIPTYT_API_KEY", "")
			for name, value := range c.Env {
				t.Setenv(name, value)
			}
			s, events := &stub{t: t, exchanges: c.HTTP}, 0
			result, err := c.run(t, s, &events)
			if c.Expect.Error == nil {
				if err != nil {
					t.Fatal(err)
				}
				var plain any
				data, _ := json.Marshal(result)
				_ = json.Unmarshal(data, &plain)
				if !reflect.DeepEqual(plain, c.Expect.Result) {
					t.Errorf("got  %v\nwant %v", plain, c.Expect.Result)
				}
			} else {
				checkError(t, err, c.Expect.Error)
			}
			if len(s.exchanges) > 0 {
				t.Errorf("requests not made: %v", s.exchanges)
			}
			if events != c.FallbackEvents {
				t.Errorf("%d fallback events", events)
			}
		})
	}
}

func checkError(t *testing.T, err error, want map[string]any) {
	t.Helper()
	var failure *Error
	if !errors.As(err, &failure) {
		t.Fatalf("got error %v", err)
	}
	got := map[string]any{
		"code": failure.Code, "source": failure.Source, "status": float64(failure.Status),
		"upgrade_url": failure.UpgradeURL, "request_id": failure.RequestID,
	}
	if failure.RetryAfter != nil {
		got["retry_after"] = float64(*failure.RetryAfter)
	}
	var cause *Error
	if errors.As(failure.Cause, &cause) {
		got["cause"] = cause.Code
	}
	for name, value := range want {
		switch name {
		case "message_contains", "message_excludes":
			for _, part := range value.([]any) {
				if strings.Contains(failure.Message, part.(string)) != (name == "message_contains") {
					t.Errorf("%s %q: %s", name, part, failure.Message)
				}
			}
		default:
			if got[name] != value {
				t.Errorf("%s is %v, want %v", name, got[name], value)
			}
		}
	}
	if _, expected := want["cause"]; !expected && failure.Cause != nil {
		t.Errorf("unexpected cause %v", failure.Cause)
	}
	if strings.Contains(fmt.Sprintf("%v %+v", err, *failure), contract.APIKey) {
		t.Error("the error shows the key")
	}
}

func TestReferences(t *testing.T) {
	check := func(input, got string, ok bool, want *string) {
		if ok != (want != nil) || (ok && got != *want) {
			t.Errorf("%q: got %q %v", input, got, ok)
		}
	}
	for _, row := range contract.VideoIDs {
		got, ok := ExtractVideoID(row.Input)
		check(row.Input, got, ok, row.Output)
	}
	for _, row := range contract.ChannelRefs {
		got, ok := ExtractChannelRef(row.Input)
		check(row.Input, got, ok, row.Output)
	}
}

func TestFormats(t *testing.T) {
	for _, row := range contract.Formats {
		if got, err := Format(row.Snippets, row.Format); err != nil || got != row.Output {
			t.Errorf("%s: got %q, want %q", row.Format, got, row.Output)
		}
	}
}

func TestSockets(t *testing.T) {
	address := os.Getenv("MOCK_API_URL")
	if address == "" {
		t.Skip("MOCK_API_URL is not set")
	}
	fetch := func(address, video string, timeout time.Duration) (*Transcript, *Error) {
		client, err := NewClient(ClientOptions{APIKey: contract.APIKey, APIURL: address, Timeout: timeout})
		if err != nil {
			t.Fatal(err)
		}
		result, err := client.Fetch(context.Background(), video, nil)
		var failure *Error
		errors.As(err, &failure)
		return result, failure
	}
	if result, err := fetch(address, "abcDEF12345", 0); err != nil || result.Snippets[1].Text != "Grüße & 日本語" {
		t.Errorf("transcript: %v %v", result, err)
	}
	if _, err := fetch(address, "redirect_01", 0); err == nil || err.Status != 307 {
		t.Errorf("redirect: %v", err)
	}
	if response, err := http.Get(address + "/redirected-requests"); err != nil {
		t.Error(err)
	} else if body, _ := io.ReadAll(response.Body); string(body) != "0" {
		t.Error("a redirect was followed")
	}
	if _, err := fetch(address, "limited_429", 0); err == nil || err.Code != "TooManyRequests" || *err.RetryAfter != 86400 {
		t.Errorf("limit: %v", err)
	}
	if _, err := fetch(address, "slow_answer", 500*time.Millisecond); err == nil || err.Code != "Timeout" {
		t.Errorf("timeout: %v", err)
	}
	if _, err := fetch("http://127.0.0.1:1", "abcDEF12345", 0); err == nil || err.Code != "NetworkError" {
		t.Errorf("unreachable: %v", err)
	}
}
