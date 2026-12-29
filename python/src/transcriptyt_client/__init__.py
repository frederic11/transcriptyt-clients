"""YouTube transcripts from your own machine, with an opt-in Transcriptyt fallback."""

from ._client import DEFAULT_API_URL, TranscriptytClient, TranscriptytError
from ._refs import extract_channel_ref, extract_video_id
from ._youtube import FallbackBlocked, FallbackError, FallbackEvent, YouTubeTranscriptApi

__version__ = "0.1.0"
__all__ = [
    "DEFAULT_API_URL",
    "FallbackBlocked",
    "FallbackError",
    "FallbackEvent",
    "TranscriptytClient",
    "TranscriptytError",
    "YouTubeTranscriptApi",
    "extract_channel_ref",
    "extract_video_id",
]
