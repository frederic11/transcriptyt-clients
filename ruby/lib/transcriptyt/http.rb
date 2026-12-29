# frozen_string_literal: true

require "net/http"
require "openssl"
require "uri"

module Transcriptyt
  # `headers` has lower-case names.
  Response = Struct.new(:status, :headers, :body, keyword_init: true)

  # The default transport. Yours can be any object with the same `call`; raise
  # Timeout::Error or an IOError/SystemCallError/SocketError for network failures.
  class Http
    MAX_REDIRECTS = 5

    # proxy: "http://user:password@host:port". Without it, http_proxy/https_proxy are used.
    def initialize(proxy: nil)
      @proxy = proxy && URI.parse(proxy)
    end

    def inspect
      "#<#{self.class}>"
    end

    def call(method, url, headers, body, timeout:, follow_redirects:)
      uri = URI.parse(url)
      (MAX_REDIRECTS + 1).times do
        response = request(method, uri, headers, body, timeout)
        location = response.headers["location"]
        return response unless follow_redirects && method == "GET" && response.status.between?(300, 399) && location

        target = URI.join(uri, location)
        raise IOError, "redirect to an unsupported address" unless target.is_a?(URI::HTTPS)

        headers = headers.reject { |name, _| name.casecmp?("cookie") } if target.host != uri.host
        uri = target
      end
      raise IOError, "too many redirects"
    end

    private

    def request(method, uri, headers, body, timeout)
      proxy = @proxy ? [@proxy.hostname, @proxy.port, unescape(@proxy.user), unescape(@proxy.password)] : [:ENV]
      http = Net::HTTP.new(uri.hostname, uri.port, *proxy)
      http.use_ssl = uri.is_a?(URI::HTTPS)
      http.open_timeout = http.read_timeout = http.write_timeout = timeout
      http.max_retries = 0 # a repeated API request would use quota
      request = Net::HTTP.const_get(method.capitalize).new(uri)
      headers.each { |name, value| request[name] = value }
      request.body = body if body
      answer = http.start { |connection| connection.request(request) }
      Response.new(status: answer.code.to_i, headers: answer.each_header.to_h,
                   body: answer.body.to_s.dup.force_encoding(Encoding::UTF_8).scrub)
    end

    def unescape(value)
      value && URI.decode_www_form_component(value)
    end
  end

  # Turns network failures into Error. Their text is left out: it can hold proxy credentials.
  def self.send_request(transport, who, source, *args, **options)
    transport.call(*args, **options)
  rescue Timeout::Error
    raise Error.new("Timeout", "#{who} did not answer in time.", source: source), cause: nil
  rescue IOError, SystemCallError, SocketError, OpenSSL::SSL::SSLError, Net::ProtocolError, Net::HTTPBadResponse => e
    raise Error.new("NetworkError", "Could not reach #{who} (#{e.class}).", source: source), cause: nil
  end
  private_class_method :send_request
end
