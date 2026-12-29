Gem::Specification.new do |spec|
  spec.name = "transcriptyt-client"
  spec.version = "0.1.0"
  spec.summary = "YouTube transcripts from your own machine, with an opt-in fallback to the Transcriptyt API"
  spec.authors = ["Transcriptyt"]
  spec.homepage = "https://transcriptyt.com"
  spec.metadata["source_code_uri"] = "https://github.com/frederic11/transcriptyt-clients"
  spec.license = "MIT"
  spec.required_ruby_version = ">= 2.6"
  spec.files = Dir["lib/**/*.rb"] + ["README.md", "LICENSE"]
  spec.metadata["allowed_push_host"] = "https://rubygems.org"
end
