# frozen_string_literal: true

module Transcriptyt
  # Every failure of this library. `code` says what happened ("IpBlocked",
  # "TranscriptsDisabled", "TooManyRequests", ...); `source` who said so ("youtube",
  # "transcriptyt" or "client"). When the fallback fails, `cause` is the YouTube block.
  class Error < StandardError
    attr_reader :code, :source, :status, :retry_after, :upgrade_url, :request_id

    def initialize(code, message, source:, status: nil, retry_after: nil, upgrade_url: nil, request_id: nil)
      super(message)
      @code = code
      @source = source
      @status = status
      @retry_after = retry_after
      @upgrade_url = upgrade_url
      @request_id = request_id
    end
  end
end
