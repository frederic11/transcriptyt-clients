"""
A drop-in YouTubeTranscriptApi that can continue through Transcriptyt.

The direct path is the original youtube-transcript-api, installed as a dependency,
so repairs for YouTube's changes arrive with its releases.
"""

import logging
from dataclasses import dataclass
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple, Type, Union
from xml.etree.ElementTree import ParseError

from requests import Session
from youtube_transcript_api import (
    AgeRestricted,
    CouldNotRetrieveTranscript,
    FetchedTranscript,
    FetchedTranscriptSnippet,
    NoTranscriptFound,
    RequestBlocked,
    Transcript,
    TranscriptList,
    TranscriptsDisabled,
    VideoUnavailable,
    VideoUnplayable,
    YouTubeDataUnparsable,
)
from youtube_transcript_api import YouTubeTranscriptApi as _DirectApi
from youtube_transcript_api.proxies import ProxyConfig

from ._client import DEFAULT_API_URL, MAX_LANGUAGES, TranscriptytClient, TranscriptytError
from ._refs import extract_video_id

logger = logging.getLogger("transcriptyt_client")

_BLOCKED_HINT = (
    "You can use a proxy (proxy_config=...), or let this library continue through the paid "
    "Transcriptyt API: YouTubeTranscriptApi(fallback=True) with TRANSCRIPTYT_API_KEY set. "
    "Keys: https://transcriptyt.com"
)


@dataclass(frozen=True)
class FallbackEvent:
    """Passed to on_fallback just before a request that uses Transcriptyt quota."""

    video_id: str
    operation: str  # "fetch" or "list"
    reason: str  # "RequestBlocked" or "IpBlocked"


class FallbackError(TranscriptytError, CouldNotRetrieveTranscript):
    """YouTube blocked the direct request, and Transcriptyt could not help either."""

    def __init__(self, error: TranscriptytError, video_id: str):
        self.video_id = video_id
        TranscriptytError.__init__(
            self,
            error.code,
            error.message,
            source=error.source,
            status=error.status,
            retry_after=error.retry_after,
            upgrade_url=error.upgrade_url,
            request_id=error.request_id,
        )

    def __str__(self) -> str:
        return (
            f"YouTube blocked the direct request for video {self.video_id}, and the "
            f"Transcriptyt fallback failed. {self.message}"
        )


class FallbackBlocked(FallbackError, RequestBlocked):
    """Quota, key, network or service problems: the video is still blocked for you."""

    def __init__(self, error: TranscriptytError, video_id: str):
        self._proxy_config = None
        FallbackError.__init__(self, error, video_id)


# What Transcriptyt says about the video itself keeps the original library's type, so
# existing "except TranscriptsDisabled" code works on both paths.
class _FallbackDisabled(FallbackError, TranscriptsDisabled): ...


class _FallbackNotFound(FallbackError, NoTranscriptFound): ...


class _FallbackUnavailable(FallbackError, VideoUnavailable): ...


class _FallbackAgeRestricted(FallbackError, AgeRestricted): ...


class _FallbackUnplayable(FallbackError, VideoUnplayable):
    def __init__(self, error: TranscriptytError, video_id: str):
        self.reason, self.sub_reasons = error.message, []
        FallbackError.__init__(self, error, video_id)


_VIDEO_ERRORS: Dict[str, Type[FallbackError]] = {
    "TranscriptsDisabled": _FallbackDisabled,
    "NoTranscriptFound": _FallbackNotFound,
    "VideoUnavailable": _FallbackUnavailable,
    "AgeRestricted": _FallbackAgeRestricted,
    "VideoUnplayable": _FallbackUnplayable,
}


def _refine(error: Exception, video_id: str) -> Exception:
    """Recognise blocks and age gates the original library reports as something else."""
    if isinstance(error, VideoUnplayable):
        reason = (error.reason or "").replace("\u2019", "'")
        if reason.startswith("Sign in to confirm you're not a bot"):
            return RequestBlocked(video_id)
        if reason.startswith("Sign in to confirm your age"):
            return AgeRestricted(video_id)
    if isinstance(error, ParseError):
        # YouTube answers a soft-blocked caption download with an empty body.
        # expat code 3 is "no element found"; at 1:0 there was no content at all.
        if getattr(error, "code", None) == 3 and getattr(error, "position", None) == (1, 0):
            return RequestBlocked(video_id)
        return YouTubeDataUnparsable(video_id)
    return error


def _direct(video_id: str, call: Callable[[], Any]) -> Any:
    try:
        return call()
    except (VideoUnplayable, ParseError) as error:
        refined = _refine(error, video_id)
        if refined is error:
            raise
        raise refined from error


class _Fallback:
    def __init__(
        self,
        client: TranscriptytClient,
        on_fallback: Optional[Callable[[FallbackEvent], None]],
    ):
        self._client = client
        self._on_fallback = on_fallback

    def _call(self, video: str, operation: str, block: RequestBlocked, call: Callable) -> Any:
        video_id = extract_video_id(video)
        if video_id is None:
            raise block
        event = FallbackEvent(video_id, operation, type(block).__name__)
        logger.info(
            "YouTube blocked video %s (%s); using the Transcriptyt API, which uses your quota",
            video_id,
            event.reason,
        )
        if self._on_fallback is not None:
            self._on_fallback(event)
        try:
            return call(video_id)
        except TranscriptytError as error:
            raise _VIDEO_ERRORS.get(error.code, FallbackBlocked)(error, video_id) from block

    def fetch(
        self,
        video: str,
        languages: Sequence[str],
        kind: str,
        preserve_formatting: bool,
        block: RequestBlocked,
    ) -> FetchedTranscript:
        codes = list(dict.fromkeys(languages))[:MAX_LANGUAGES]
        return self._call(
            video,
            "fetch",
            block,
            lambda video_id: _to_fetched(
                self._client.fetch(
                    video_id,
                    codes,
                    transcript_type=kind,
                    preserve_formatting=preserve_formatting,
                )
            ),
        )

    def list(self, video: str, block: RequestBlocked) -> TranscriptList:
        return self._call(
            video,
            "list",
            block,
            lambda video_id: self._to_list(video_id, self._client.list(video_id), block),
        )

    def _to_list(
        self, video_id: str, data: Dict[str, Any], block: RequestBlocked
    ) -> TranscriptList:
        manual: Dict[str, Transcript] = {}
        generated: Dict[str, Transcript] = {}
        try:
            for item in data["transcripts"]:
                track = _ApiTranscript(self, block, video_id, item)
                (generated if track.is_generated else manual)[track.language_code] = track
        except (KeyError, TypeError):
            raise _unreadable() from None
        result = TranscriptList(video_id, manual, generated, [])
        result.source = "transcriptyt"  # type: ignore[attr-defined]
        return result


def _unreadable() -> TranscriptytError:
    return TranscriptytError(
        "InvalidResponse", "Transcriptyt sent an answer this client cannot read.", status=200
    )


def _to_fetched(data: Dict[str, Any]) -> FetchedTranscript:
    try:
        result = FetchedTranscript(
            snippets=[
                FetchedTranscriptSnippet(s["text"], float(s["start"]), float(s["duration"]))
                for s in data["snippets"]
            ],
            video_id=data["video_id"],
            language=data["language"],
            language_code=data["language_code"],
            is_generated=data["is_generated"],
        )
    except (KeyError, TypeError, ValueError):
        raise _unreadable() from None
    result.source = "transcriptyt"  # type: ignore[attr-defined]
    return result


class _DirectTranscript(Transcript):
    """A listed track: downloaded from YouTube, or through the fallback when that is blocked."""

    _fallback: Optional[_Fallback] = None
    _kind = "any"

    def fetch(self, preserve_formatting: bool = False) -> FetchedTranscript:
        try:
            result = _direct(self.video_id, lambda: Transcript.fetch(self, preserve_formatting))
        except RequestBlocked as block:
            # A translated track has no fallback: the API does not translate.
            if self._fallback is None or "&tlang=" in self._url:
                raise _with_hint(block) if self._fallback is None else block
            return self._fallback.fetch(
                self.video_id, [self.language_code], self._kind, preserve_formatting, block
            )
        result.source = "youtube"
        return result


class _ApiTranscript(Transcript):
    """A track listed by Transcriptyt. Fetching it is one more API request."""

    def __init__(
        self, fallback: _Fallback, block: RequestBlocked, video_id: str, item: Dict[str, Any]
    ):
        super().__init__(
            None,  # type: ignore[arg-type]
            video_id,
            "",
            item["language"],
            item["language_code"],
            item["is_generated"],
            [],
        )
        self._fallback = fallback
        self._block = block
        self._translatable = bool(item["is_translatable"])

    @property
    def is_translatable(self) -> bool:
        return self._translatable

    def fetch(self, preserve_formatting: bool = False) -> FetchedTranscript:
        kind = "generated" if self.is_generated else "manual"
        return self._fallback.fetch(
            self.video_id, [self.language_code], kind, preserve_formatting, self._block
        )


def _with_hint(block: RequestBlocked) -> RequestBlocked:
    if hasattr(block, "add_note") and _BLOCKED_HINT not in getattr(block, "__notes__", []):
        block.add_note(_BLOCKED_HINT)  # Python 3.11+: shown in tracebacks, str() is unchanged
    return block


class YouTubeTranscriptApi(_DirectApi):
    """
    youtube-transcript-api's YouTubeTranscriptApi with an opt-in fallback.

    With `fallback=True`, a request YouTube blocks (RequestBlocked, IpBlocked) is
    repeated through the Transcriptyt API. That sends the video ID and the options
    to Transcriptyt and uses your quota there. Without it, nothing is ever sent to
    Transcriptyt, even if an API key is set.

    Results carry `source`: "youtube" or "transcriptyt".

    :param fallback: enable the fallback. Raises TranscriptytError at once if there
        is no key in `api_key` or TRANSCRIPTYT_API_KEY.
    :param on_fallback: called before each fallback request; raise to stop it.
    """

    def __init__(
        self,
        proxy_config: Optional[ProxyConfig] = None,
        http_client: Optional[Session] = None,
        *,
        fallback: bool = False,
        api_key: Optional[str] = None,
        api_url: str = DEFAULT_API_URL,
        api_timeout: float = 90.0,
        api_session: Optional[Session] = None,
        on_fallback: Optional[Callable[[FallbackEvent], None]] = None,
    ):
        super().__init__(proxy_config=proxy_config, http_client=http_client)
        self._fallback: Optional[_Fallback] = None
        if fallback:
            client = TranscriptytClient(
                api_key, api_url=api_url, timeout=api_timeout, session=api_session
            )
            self._fallback = _Fallback(client, on_fallback)

    def _list_direct(self, video_id: str) -> TranscriptList:
        listed = _direct(video_id, lambda: _DirectApi.list(self, video_id))
        for track in listed:
            # Same data and same HTTP session; only fetch() differs.
            track.__class__ = _DirectTranscript
            track._fallback = self._fallback
            track._kind = "generated" if track.is_generated else "manual"
        listed.source = "youtube"
        return listed

    def list(self, video_id: str) -> TranscriptList:
        try:
            return self._list_direct(video_id)
        except RequestBlocked as block:
            if self._fallback is None:
                raise _with_hint(block)
            return self._fallback.list(video_id, block)

    def fetch(
        self,
        video_id: str,
        languages: Union[List[str], Tuple[str, ...]] = ("en",),
        preserve_formatting: bool = False,
        *,
        transcript_type: str = "any",
    ) -> FetchedTranscript:
        try:
            listed = self._list_direct(video_id)
            find = {
                "any": listed.find_transcript,
                "manual": listed.find_manually_created_transcript,
                "generated": listed.find_generated_transcript,
            }.get(transcript_type)
            if find is None:
                raise ValueError('transcript_type must be "any", "manual" or "generated"')
            track = find(languages)
            result = _direct(video_id, lambda: Transcript.fetch(track, preserve_formatting))
            result.source = "youtube"
            return result
        except RequestBlocked as block:
            if self._fallback is None:
                raise _with_hint(block)
            return self._fallback.fetch(
                video_id, languages, transcript_type, preserve_formatting, block
            )


__all__: List[str] = ["YouTubeTranscriptApi", "FallbackEvent", "FallbackError", "FallbackBlocked"]
