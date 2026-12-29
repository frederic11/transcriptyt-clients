# frozen_string_literal: true

# Runs ../contract/contract.json. No network: requests go to a stub transport. The
# socket tests at the end run when MOCK_API_URL points to contract/mock_server.py.
$LOAD_PATH.unshift File.expand_path("../lib", __dir__)
require "minitest/autorun"
require "transcriptyt-client"

CONTRACT = JSON.parse(File.read(File.expand_path("../../contract/contract.json", __dir__), encoding: "UTF-8"))
KEY = CONTRACT["api_key"]

class Stub
  attr_reader :exchanges

  def initialize(exchanges)
    @exchanges = exchanges.dup
  end

  def call(method, url, headers, body, timeout:, follow_redirects:)
    exchange = @exchanges.shift or raise "unexpected request: #{method} #{url}"
    expected = CONTRACT["requests"][exchange["request"]]
    answer = CONTRACT["responses"][exchange["response"]]
    raise "wrong request: #{method} #{url}" unless [method, url] == expected.values_at("method", "url")
    raise "wrong body: #{body}" if expected["json"] && JSON.parse(body) != expected["json"]
    raise "wrong type" if expected["json"] && headers["Content-Type"] != "application/json"
    raise "no timeout" unless timeout.positive?

    (expected["headers"] || {}).each { |name, value| raise "wrong #{name}" unless headers[name].include?(value) }
    api = exchange["request"].start_with?("api_")
    raise "wrong key" if api && headers["Authorization"] != "Bearer #{KEY}"
    raise "key leaked" if "#{url}#{body}#{headers unless api}".include?(KEY) || (!api && headers.key?("Authorization"))
    raise "redirects" if api == follow_redirects
    raise Net::ReadTimeout if answer["network_error"] == "timeout"
    raise Errno::ECONNREFUSED, KEY if answer["network_error"]

    Transcriptyt::Response.new(status: answer["status"], body: answer["body"],
                               headers: answer["headers"].map { |k, v| [k.downcase, v] }.to_h)
  end
end

def plain(value)
  case value
  when Struct then value.to_h.map { |k, v| [k.to_s, plain(v)] }.to_h
  when Array then value.map { |v| plain(v) }
  else value
  end
end

class ContractTest < Minitest::Test
  def setup
    ENV.delete("TRANSCRIPTYT_API_KEY")
  end
  alias teardown setup

  def run_case(test, stub, events)
    options = test["client"].transform_keys(&:to_sym)
    args = test["args"]
    if %w[fetch list].include?(test["op"])
      youtube = Transcriptyt::YouTubeTranscripts.new(transport: stub, api_transport: stub,
                                                     on_fallback: ->(e) { events << e }, **options)
      refute_includes youtube.inspect, KEY
      return plain(youtube.list(args["video"])) if test["op"] == "list"

      picked = args.select { |name, _| %w[languages type preserve_formatting].include?(name) }.transform_keys(&:to_sym)
      return plain(youtube.fetch(args["video"], **picked))
    end
    client = Transcriptyt::Client.new(transport: stub, **options)
    refute_includes client.inspect, KEY
    case test["op"]
    when "api_fetch" then plain(client.fetch(args["video"]))
    when "api_fetch_text" then client.fetch_text(args["video"], format: args["format"])
    when "api_list" then plain(client.list(args["video"]))
    when "api_metadata" then client.video_metadata(args["video"])
    when "api_channel" then client.channel_metadata(args["channel"])
    end
  end

  CONTRACT["cases"].each do |test|
    define_method("test_#{test['name']}") do
      test["env"].each { |name, value| ENV[name] = value }
      stub = Stub.new(test["http"])
      events = []
      if test["expect"].key?("result")
        assert_equal test["expect"]["result"], run_case(test, stub, events)
      else
        error = assert_raises(Transcriptyt::Error) { run_case(test, stub, events) }
        expected = test["expect"]["error"].dup
        (expected.delete("message_contains") || []).each { |part| assert_includes error.message, part }
        (expected.delete("message_excludes") || []).each { |part| refute_includes error.message, part }
        cause = expected.delete("cause")
        cause ? assert_equal(cause, error.cause.code) : assert_nil(error.cause)
        expected.each { |name, value| assert_equal value, error.public_send(name), name }
        refute_includes error.full_message + error.inspect, KEY
      end
      assert_empty stub.exchanges
      assert_equal test["fallback_events"], events.size
    end
  end

  def test_references
    CONTRACT["video_ids"].each { |r| assert_equal [r["output"]], [Transcriptyt.extract_video_id(r["input"])], r["input"] }
    CONTRACT["channel_refs"].each { |r| assert_equal [r["output"]], [Transcriptyt.extract_channel_ref(r["input"])], r["input"] }
  end

  def test_formats
    CONTRACT["formats"].each do |row|
      snippets = row["snippets"].map { |s| Transcriptyt::Snippet.new(**s.transform_keys(&:to_sym)) }
      assert_equal row["output"], Transcriptyt.format(snippets, row["format"])
    end
  end
end

class SocketTest < Minitest::Test
  def failure(video, api_url: ENV["MOCK_API_URL"], **options)
    skip "MOCK_API_URL is not set" unless api_url
    assert_raises(Transcriptyt::Error) { Transcriptyt::Client.new(api_key: KEY, api_url: api_url, **options).fetch(video) }
  end

  def test_transcript
    skip "MOCK_API_URL is not set" unless ENV["MOCK_API_URL"]
    result = Transcriptyt::Client.new(api_key: KEY, api_url: ENV["MOCK_API_URL"]).fetch("abcDEF12345")
    assert_equal "Grüße & 日本語", result.snippets[1].text
  end

  def test_redirect_is_not_followed
    assert_equal 307, failure("redirect_01").status
    assert_equal "0", Net::HTTP.get(URI("#{ENV['MOCK_API_URL']}/redirected-requests"))
  end

  def test_limit
    error = failure("limited_429")
    assert_equal ["TooManyRequests", 86_400], [error.code, error.retry_after]
  end

  def test_timeout
    assert_equal "Timeout", failure("slow_answer", timeout: 0.5).code
  end

  def test_unreachable
    assert_equal "NetworkError", failure("abcDEF12345", api_url: "http://127.0.0.1:1").code
  end
end
