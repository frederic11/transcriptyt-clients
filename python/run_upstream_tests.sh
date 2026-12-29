#!/usr/bin/env bash
# Runs the test suite of an untouched youtube-transcript-api release against our
# YouTubeTranscriptApi. The release is downloaded into a temporary directory; its test
# files are not modified. Usage: [PYTHON=python] ./run_upstream_tests.sh [version]
set -euo pipefail
version="${1:-1.2.6}"
python="${PYTHON:-python}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
curl -fsSL "https://github.com/jdepoix/youtube-transcript-api/archive/refs/tags/v$version.tar.gz" | tar -xz -C "$work"
root="$work/youtube-transcript-api-$version"
# The plugin puts our class where the tests (and the CLI they exercise) import it from.
cat > "$work/use_ours.py" <<'PY'
import youtube_transcript_api
import youtube_transcript_api._cli
from transcriptyt_client import YouTubeTranscriptApi

youtube_transcript_api.YouTubeTranscriptApi = YouTubeTranscriptApi
youtube_transcript_api._cli.YouTubeTranscriptApi = YouTubeTranscriptApi

def pytest_report_header(config):
    return f"class under test: {youtube_transcript_api.YouTubeTranscriptApi}, library: {youtube_transcript_api.__file__}"
PY
cd "$root"
PYTHONPATH="$work:$root" "$python" -m pytest -p use_ours -p no:cacheprovider -q -s youtube_transcript_api/test
