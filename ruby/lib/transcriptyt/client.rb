# frozen_string_literal: true

require "json"

module Transcriptyt
  # Direct access to the Transcriptyt API. Every call uses your quota, so nothing is
  # retried. The key is sent only to `api_url`; redirects are not followed.
  class Client
    DEFAULT_API_URL = "https://api.transcriptyt.com"
    MAX_LANGUAGES = 10
    KEY_VARIABLE = "TRANSCRIPTYT_API_KEY"
    SITE = "https://transcriptyt.com"
    private_constant :KEY_VARIABLE, :SITE

    # api_key defaults to the TRANSCRIPTYT_API_KEY environment variable.
    def initialize(api_key: nil, api_url: DEFAULT_API_URL, timeout: 90, transport: Http.new)
      @key = (api_key || ENV[KEY_VARIABLE] || "").strip
      if @key.empty?
        fail_client("MissingApiKey", "No Transcriptyt API key: pass api_key or set #{KEY_VARIABLE}. Create a key at #{SITE}.")
      end
      unless /\A[\x21-\x7e]+\z/.match?(@key)
        fail_client("InvalidApiKey", "The Transcriptyt API key contains spaces or invalid characters.")
      end
      @url = check_url(api_url)
      @timeout = timeout
      @transport = transport
    end

    # Without the key.
    def inspect
      "#<#{self.class} #{@url}>"
    end

    def fetch(video, languages: ["en"], type: "any", preserve_formatting: false)
      data, response = json("POST", "/api/v1/transcript", request_body(video, languages, type, preserve_formatting, "json"))
      unreadable(response) unless data["snippets"].is_a?(Array) && data["snippets"].all?(Hash)
      Transcript.new(
        video_id: data["video_id"], language: data["language"], language_code: data["language_code"],
        is_generated: data["is_generated"], source: "transcriptyt",
        snippets: data["snippets"].map { |s| Snippet.new(text: s["text"], start: s["start"], duration: s["duration"]) }
      )
    end

    # A transcript formatted by the API: "text" (with timestamps), "srt" or "webvtt".
    def fetch_text(video, format:, languages: ["en"], type: "any", preserve_formatting: false)
      send_api("POST", "/api/v1/transcript", request_body(video, languages, type, preserve_formatting, format.to_s)).body
    end

    def list(video)
      data, response = json("GET", "/api/v1/transcript/#{video_id(video)}/list")
      unreadable(response) unless data["transcripts"].is_a?(Array) && data["transcripts"].all?(Hash)
      tracks = data["transcripts"].map do |t|
        Track.new(language: t["language"], language_code: t["language_code"],
                  is_generated: t["is_generated"], is_translatable: t["is_translatable"])
      end
      TranscriptList.new(video_id: data["video_id"], transcripts: tracks, source: "transcriptyt")
    end

    # The API's answer as a Hash.
    def video_metadata(video)
      data, response = json("GET", "/api/v1/metadata/#{video_id(video)}")
      data["video_id"] ? data : unreadable(response)
    end

    # Metadata for a UC... channel ID, an @handle or a channel URL, as a Hash.
    def channel_metadata(channel)
      ref = Transcriptyt.extract_channel_ref(channel)
      fail_client("InvalidChannelRef", "Expected a UC... channel ID, an @handle or a channel URL.") unless ref
      data, response = json("GET", "/api/v1/channel/#{ref}")
      data["channel_id"] ? data : unreadable(response)
    end

    private

    def fail_client(code, message)
      raise Error.new(code, message, source: "client")
    end

    def video_id(video)
      Transcriptyt.extract_video_id(video) ||
        fail_client("InvalidVideoId", "Expected an 11-character YouTube video ID or a video URL.")
    end

    def check_url(value)
      uri = begin
        URI.parse(value.strip)
      rescue URI::InvalidURIError
        nil
      end
      local = uri.instance_of?(URI::HTTP) && ["localhost", "127.0.0.1", "::1"].include?(uri.hostname)
      if !(uri.is_a?(URI::HTTPS) || local) || uri.host.to_s.empty? || uri.userinfo || uri.query || uri.fragment
        fail_client("InvalidApiUrl", "The API URL must be an https:// URL without credentials or a query " \
                                     "(http:// is allowed for localhost only).")
      end
      value.strip.sub(%r{/+\z}, "")
    end

    def request_body(video, languages, type, preserve_formatting, format)
      { video_id: video_id(video), languages: Array(languages), transcript_type: type.to_s,
        preserve_formatting: preserve_formatting, format: format }
    end

    def json(method, path, body = nil)
      response = send_api(method, path, body)
      data = parse(response.body)
      data ? [data, response] : unreadable(response)
    end

    def send_api(method, path, body = nil)
      headers = { "Authorization" => "Bearer #{@key}", "Accept" => "application/json, text/*;q=0.9",
                  "User-Agent" => "transcriptyt-client-ruby/0.1.0" }
      headers["Content-Type"] = "application/json" if body
      response = Transcriptyt.send(:send_request, @transport, "Transcriptyt", "transcriptyt", method, @url + path, headers,
                                   body && JSON.generate(body), timeout: @timeout, follow_redirects: false)
      raise http_error(response) unless response.status.between?(200, 299)

      response
    end

    def http_error(response)
      data = parse(response.body) || {}
      field = ->(name) { data[name].gsub(@key, "[redacted]")[0, 500] if data[name].is_a?(String) }
      status = response.status
      code = field.call("error") || "HttpError"
      upgrade_url = field.call("upgrade_url")
      retry_after = response.headers["retry-after"].to_s.strip[/\A\d{1,9}\z/]&.to_i
      message = +"Transcriptyt answered #{status} #{code}: #{field.call('message') || 'no details given.'}"
      message << " Check #{KEY_VARIABLE}, or create a new key at #{SITE}." if status == 401
      message << " Retry after #{retry_after} seconds." if retry_after
      if status == 429 && code != "TooManyFailedAuthentications"
        message << " Higher limits: #{upgrade_url || "#{SITE}/pricing"}"
      end
      Error.new(code, message, source: "transcriptyt", status: status, retry_after: retry_after,
                               upgrade_url: upgrade_url, request_id: response.headers["x-request-id"])
    end

    def parse(text)
      data = JSON.parse(text)
      data if data.is_a?(Hash)
    rescue JSON::ParserError
      nil
    end

    def unreadable(response)
      raise Error.new("InvalidResponse", "Transcriptyt sent an answer this client cannot read.", source: "transcriptyt",
                      status: response.status, request_id: response.headers["x-request-id"])
    end
  end
end
