# frozen_string_literal: true

module Transcriptyt
  # Times are in seconds.
  Snippet = Struct.new(:text, :start, :duration, keyword_init: true)
  # `source` is "youtube" or "transcriptyt" (which used quota).
  Transcript = Struct.new(:video_id, :language, :language_code, :is_generated, :snippets, :source, keyword_init: true)
  Track = Struct.new(:language, :language_code, :is_generated, :is_translatable, keyword_init: true)
  TranscriptList = Struct.new(:video_id, :transcripts, :source, keyword_init: true)
  # Passed to on_fallback just before a request that uses Transcriptyt quota.
  FallbackEvent = Struct.new(:video_id, :operation, :reason, keyword_init: true)

  # Snippets as :text (no timestamps), :srt or :webvtt. A cue ends when the next one starts.
  def self.format(snippets, format)
    return snippets.map(&:text).join("\n") if format.to_sym == :text
    raise ArgumentError, "format must be :text, :srt or :webvtt" unless %i[srt webvtt].include?(format.to_sym)

    srt = format.to_sym == :srt
    cues = snippets.each_with_index.map do |snippet, i|
      finish = [snippet.start + snippet.duration, i + 1 < snippets.size ? snippets[i + 1].start : Float::INFINITY].min
      time = [snippet.start, finish].map { |t| timestamp(t, srt ? "," : ".") }.join(" --> ")
      srt ? "#{i + 1}\n#{time}\n#{snippet.text}" : "#{time}\n#{snippet.text.gsub('-->', '--&gt;')}"
    end
    "#{srt ? '' : "WEBVTT\n\n"}#{cues.join("\n\n")}\n"
  end

  def self.timestamp(seconds, separator)
    total, ms = (seconds * 1000).round.divmod(1000)
    Kernel.format("%02d:%02d:%02d%s%03d", total / 3600, total / 60 % 60, total % 60, separator, ms)
  end
  private_class_method :timestamp
end
