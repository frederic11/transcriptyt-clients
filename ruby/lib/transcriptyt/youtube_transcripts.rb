# frozen_string_literal: true

require "json"

module Transcriptyt
  # Fetches captions straight from YouTube, the way youtube-transcript-api for Python
  # does (MIT, https://github.com/jdepoix/youtube-transcript-api).
  #
  # With `fallback: true`, a request YouTube blocks is repeated through the Transcriptyt
  # API. That sends the video ID and options there and uses your quota. Without it,
  # nothing is ever sent to Transcriptyt, even if an API key is set.
  class YouTubeTranscripts
    YOUTUBE = "https://www.youtube.com"
    CONTEXT = { client: { clientName: "ANDROID", clientVersion: "20.10.38" } }.freeze
    CONSENT_FORM = 'action="https://consent.youtube.com/s"'
    KEPT_TAGS = %r{</?(?!/?(?:strong|em|b|i|mark|small|del|ins|sub|sup)\b).*?\b>}i.freeze
    ENTITIES = { "amp" => "&", "lt" => "<", "gt" => ">", "quot" => '"', "apos" => "'", "nbsp" => "\u00a0" }.freeze
    BLOCKED = "YouTube is blocking requests from this IP address. Use Transcriptyt::Http.new(proxy: ...) as transport, " \
              "or continue through the paid Transcriptyt API with fallback: true and TRANSCRIPTYT_API_KEY " \
              "(https://transcriptyt.com)."
    private_constant :YOUTUBE, :CONTEXT, :CONSENT_FORM, :KEPT_TAGS, :ENTITIES, :BLOCKED

    # on_fallback: called with a FallbackEvent before each fallback request; raise to stop it.
    # transport is used for YouTube, api_transport for Transcriptyt.
    def initialize(fallback: false, api_key: nil, api_url: Client::DEFAULT_API_URL, on_fallback: nil,
                   timeout: 30, api_timeout: 90, transport: Http.new, api_transport: Http.new)
      @transport = transport
      @timeout = timeout
      @on_fallback = on_fallback
      @client = nil
      return unless fallback == true

      @client = Client.new(api_key: api_key, api_url: api_url, timeout: api_timeout, transport: api_transport)
    end

    # The transcript of a video, given its ID or URL.
    def fetch(video, languages: ["en"], type: "any", preserve_formatting: false)
      id = video_id(video)
      languages = Array(languages)
      with_fallback(id, "fetch", -> { fetch_direct(id, languages, type.to_s, preserve_formatting) }) do |client|
        client.fetch(id, languages: languages.uniq.first(Client::MAX_LANGUAGES), type: type,
                         preserve_formatting: preserve_formatting)
      end
    end

    # The caption tracks of a video, given its ID or URL.
    def list(video)
      id = video_id(video)
      direct = -> { TranscriptList.new(video_id: id, transcripts: tracks(id, {}).map(&:first), source: "youtube") }
      with_fallback(id, "list", direct) { |client| client.list(id) }
    end

    private

    def video_id(video)
      Transcriptyt.extract_video_id(video) ||
        raise(Error.new("InvalidVideoId", "Expected an 11-character YouTube video ID or a video URL.", source: "client"))
    end

    def with_fallback(id, operation, direct)
      direct.call
    rescue Error => block
      raise unless @client && %w[IpBlocked RequestBlocked].include?(block.code)

      @on_fallback&.call(FallbackEvent.new(video_id: id, operation: operation, reason: block.code))
      begin
        yield @client
      rescue Error => e
        message = "YouTube blocked the direct request, and the Transcriptyt fallback failed. #{e.message}"
        raise Error.new(e.code, message, source: e.source, status: e.status, retry_after: e.retry_after,
                                         upgrade_url: e.upgrade_url, request_id: e.request_id), cause: block
      end
    end

    def fetch_direct(id, languages, type, preserve_formatting)
      headers = {}
      all = tracks(id, headers)
      wanted = all.select { |track, _| type == "any" || track.is_generated == (type == "generated") }
      # Manual tracks come first in the list.
      track, url = languages.lazy.map { |code| wanted.find { |t, _| t.language_code == code } }.find(&:itself)
      unless track
        available = all.map { |t, _| t.language_code + (t.is_generated ? " (auto-generated)" : "") }.join(", ")
        fail_with("NoTranscriptFound", "No #{"#{type} " unless type == 'any'}transcript in: #{languages.join(', ')}. " \
                                       "Available: #{available.empty? ? 'none' : available}.")
      end
      fail_with("PoTokenRequired", "YouTube requires a PO token for this video's captions.") if url.include?("&exp=xpe")
      body = request("GET", url, headers)
      fail_with("RequestBlocked", BLOCKED) if body.strip.empty? # how YouTube answers a soft-blocked download
      Transcript.new(video_id: id, language: track.language, language_code: track.language_code,
                     is_generated: track.is_generated, snippets: parse_captions(body, preserve_formatting),
                     source: "youtube")
    end

    # [[Track, url], ...], manual ones first. `headers` receives the consent cookie, if any.
    def tracks(id, headers)
      html = watch_page(id, headers)
      key = html[/"INNERTUBE_API_KEY":\s*"([a-zA-Z0-9_-]+)"/, 1]
      unless key
        fail_with("IpBlocked", BLOCKED) if html.include?('class="g-recaptcha"')
        unparsable
      end
      player = JSON.parse(request("POST", "#{YOUTUBE}/youtubei/v1/player?key=#{key}",
                                  headers.merge("Content-Type" => "application/json"),
                                  JSON.generate(context: CONTEXT, videoId: id)))
      assert_playable(player["playabilityStatus"] || {})
      captions = player.dig("captions", "playerCaptionsTracklistRenderer", "captionTracks")
      fail_with("TranscriptsDisabled", "Captions are disabled for this video.") if captions.nil?
      captions.map { |track| read_track(track) }.partition { |track, _| !track.is_generated }.flatten(1)
    rescue JSON::ParserError, TypeError, NoMethodError, KeyError # not the shape we know
      unparsable
    end

    def read_track(data)
      name = data["name"] || {}
      code = data.fetch("languageCode")
      [Track.new(language: name.dig("runs", 0, "text") || name["simpleText"] || code, language_code: code,
                 is_generated: data["kind"] == "asr", is_translatable: data["isTranslatable"] == true),
       data.fetch("baseUrl").sub("&fmt=srv3", "")]
    end

    def watch_page(id, headers)
      url = "#{YOUTUBE}/watch?v=#{id}"
      html = request("GET", url, headers)
      return html unless html.include?(CONSENT_FORM)

      value = html[/name="v" value="([^"]*)"/, 1]
      if value && /\A[\x21-\x3a\x3c-\x7e]+\z/.match?(value)
        headers["Cookie"] = "CONSENT=YES+#{value}"
        html = request("GET", url, headers)
      end
      return html unless html.include?(CONSENT_FORM)

      fail_with("ConsentCookieFailed", "YouTube's cookie consent page could not be passed.")
    end

    def assert_playable(playability)
      status = playability["status"]
      return if status.nil? || status == "OK"

      reason = playability["reason"].to_s.tr("\u2019", "'")
      if status == "LOGIN_REQUIRED"
        fail_with("RequestBlocked", BLOCKED) if reason.start_with?("Sign in to confirm you're not a bot")
        if reason.start_with?("Sign in to confirm your age") || reason == "This video may be inappropriate for some users."
          fail_with("AgeRestricted", "This video is age-restricted.")
        end
      end
      if status == "ERROR" && reason == "This video is unavailable"
        fail_with("VideoUnavailable", "This video is no longer available.")
      end
      runs = playability.dig("errorScreen", "playerErrorMessageRenderer", "subreason", "runs") || []
      details = runs.map { |run| run["text"] }.join
      fail_with("VideoUnplayable", "The video is unplayable: #{reason.empty? ? 'no reason given' : reason}" \
                                   "#{" (#{details})" unless details.empty?}")
    end

    def request(method, url, headers, body = nil)
      response = Transcriptyt.send(:send_request, @transport, "YouTube", "youtube", method, url,
                                   { "Accept-Language" => "en-US" }.merge(headers), body,
                                   timeout: @timeout, follow_redirects: true)
      status = response.status
      fail_with("IpBlocked", BLOCKED, status: 429) if status == 429
      return response.body if status.between?(200, 299)

      fail_with("YouTubeRequestFailed", "YouTube answered with HTTP #{status}.", status: status)
    end

    def parse_captions(xml, preserve_formatting)
      unparsable unless %r{<transcript[\s/>]}.match?(xml)
      tags = preserve_formatting ? KEPT_TAGS : /<[^>]*>/
      xml.scan(%r{<text\b([^>]*?)(?:/>|>(.*?)</text>)}m).reject { |_, content| content.to_s.empty? }.map do |attributes, content|
        # Escaped twice: once as XML, once as the HTML inside it.
        Snippet.new(text: unescape(unescape(content)).gsub(tags, ""),
                    start: Float(attributes[/\bstart="([^"]*)"/, 1]),
                    duration: Float(attributes[/\bdur="([^"]*)"/, 1] || 0))
      end
    rescue ArgumentError, TypeError # a time that is missing or not a number
      unparsable
    end

    def unescape(text)
      text.gsub(/&(?:#(\d{1,7})|#[xX](\h{1,6})|([a-z]+));/) do |match|
        next ENTITIES.fetch(Regexp.last_match(3), match) if Regexp.last_match(3)

        code = Regexp.last_match(1) ? Regexp.last_match(1).to_i : Regexp.last_match(2).hex
        code.positive? && code <= 0x10ffff && !code.between?(0xd800, 0xdfff) ? [code].pack("U") : match
      end
    end

    def unparsable
      fail_with("YouTubeDataUnparsable", "YouTube's answer could not be read. It may have changed its format.")
    end

    def fail_with(code, message, status: nil)
      raise Error.new(code, message, source: "youtube", status: status)
    end
  end
end
