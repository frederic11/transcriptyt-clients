# frozen_string_literal: true

require "uri"

module Transcriptyt
  VIDEO_ID = /\A[A-Za-z0-9_-]{11}\z/.freeze
  CHANNEL_ID = /\AUC[A-Za-z0-9_-]{22}\z/.freeze
  HANDLE = /\A[A-Za-z0-9._-]{3,30}\z/.freeze
  private_constant :VIDEO_ID, :CHANNEL_ID, :HANDLE

  class << self
    # The 11-character ID from an ID or a YouTube video URL, or nil.
    def extract_video_id(value)
      value = value.to_s.strip
      return value if VIDEO_ID.match?(value)

      uri, short = youtube_uri(value)
      return nil unless uri

      candidate =
        if short
          uri.path.sub(%r{\A/+}, "").split("/").first
        else
          URI.decode_www_form(uri.query.to_s).assoc("v")&.last || uri.path[%r{\A/(?:shorts|embed|live|v)/([^/]+)}, 1]
        end
      candidate if candidate && VIDEO_ID.match?(candidate)
    rescue ArgumentError # a query that is not form-encoded
      nil
    end

    # A UC... channel ID or an @handle from an ID, handle or channel URL, or nil.
    def extract_channel_ref(value)
      value = value.to_s.strip
      if value.include?("/")
        uri, short = youtube_uri(value)
        return nil if uri.nil? || short

        match = %r{\A/(?:channel/(UC[^/]+)|(@[^/]+))(?:/|\z)}.match(uri.path)
        return nil unless match

        value = match[1] || match[2]
      end
      return value if CHANNEL_ID.match?(value)

      handle = value.sub(/\A@/, "")
      "@#{handle}" if HANDLE.match?(handle)
    end

    private

    # [uri, is_youtu_be] when it is an http(s) YouTube URL without credentials.
    def youtube_uri(value)
      return nil if /[\\\u0000-\u0020\u007f-\u009f]/.match?(value)

      value = "https://#{value}" unless value.split("?", 2).first.to_s.include?("://")
      uri = URI.parse(value)
      return nil if !uri.is_a?(URI::HTTP) || uri.userinfo || uri.host.nil?

      host = uri.host.downcase.chomp(".")
      return [uri, true] if ["youtu.be", "www.youtu.be"].include?(host)

      known = %w[youtube.com youtube-nocookie.com].any? { |d| host == d || host.end_with?(".#{d}") }
      known ? [uri, false] : nil
    rescue URI::InvalidURIError
      nil
    end
  end
end
