"""Client for the Transcriptyt HTTP API. Every request uses the caller's quota."""

import os
import re
from typing import Any, Dict, List, Optional, Sequence
from urllib.parse import urlsplit

import requests

from ._refs import extract_channel_ref, extract_video_id

DEFAULT_API_URL = "https://api.transcriptyt.com"
API_KEY_VARIABLE = "TRANSCRIPTYT_API_KEY"
MAX_LANGUAGES = 10
_SITE = "https://transcriptyt.com"
_USER_AGENT = "transcriptyt-client-python/0.1.0"


class TranscriptytError(Exception):
    """
    A request to Transcriptyt failed, or was refused before it was sent.

    `code` is the API's error code (for example "TooManyRequests") or one of
    MissingApiKey, InvalidApiKey, InvalidApiUrl, InvalidVideoId, InvalidChannelRef,
    NetworkError, Timeout, HttpError, InvalidResponse.
    """

    def __init__(
        self,
        code: str,
        message: str,
        *,
        source: str = "transcriptyt",
        status: Optional[int] = None,
        retry_after: Optional[int] = None,
        upgrade_url: Optional[str] = None,
        request_id: Optional[str] = None,
    ):
        Exception.__init__(self, message)  # not super(): FallbackError has two bases
        self.code = code
        self.message = message
        self.source = source
        self.status = status
        self.retry_after = retry_after
        self.upgrade_url = upgrade_url
        self.request_id = request_id


def _client_error(code: str, message: str) -> TranscriptytError:
    return TranscriptytError(code, message, source="client")


def _check_api_url(url: str) -> str:
    try:
        parts = urlsplit(url.strip())
        host = parts.hostname
    except ValueError:
        host = None
    if (
        not host
        or "@" in parts.netloc
        or parts.query
        or parts.fragment
        or not (
            parts.scheme == "https"
            or (parts.scheme == "http" and host in ("localhost", "127.0.0.1", "::1"))
        )
    ):
        raise _client_error(
            "InvalidApiUrl",
            "The API URL must be an https:// URL without credentials or a query "
            "(http:// is allowed for localhost only).",
        )
    return url.strip().rstrip("/")


class TranscriptytClient:
    """
    Direct access to the Transcriptyt API.

    The key is `api_key`, or the TRANSCRIPTYT_API_KEY environment variable. It is
    sent only to `api_url`, and redirects are never followed. Nothing is retried:
    a retry would use quota.
    """

    def __init__(
        self,
        api_key: Optional[str] = None,
        *,
        api_url: str = DEFAULT_API_URL,
        timeout: float = 90.0,
        session: Optional[requests.Session] = None,
    ):
        key = (api_key if api_key is not None else os.environ.get(API_KEY_VARIABLE, "")).strip()
        if not key:
            raise _client_error(
                "MissingApiKey",
                f"No Transcriptyt API key: pass api_key or set {API_KEY_VARIABLE}. "
                f"Create a key at {_SITE}.",
            )
        if not re.fullmatch(r"[\x21-\x7e]+", key):
            raise _client_error(
                "InvalidApiKey", "The Transcriptyt API key contains spaces or invalid characters."
            )
        self._key = key
        self._url = _check_api_url(api_url)
        self._timeout = timeout
        self._session = requests.Session() if session is None else session

    def __repr__(self) -> str:
        return f"TranscriptytClient(api_url={self._url!r})"

    def __getstate__(self) -> Dict[str, Any]:
        raise TypeError("TranscriptytClient holds an API key and cannot be pickled")

    def fetch(
        self,
        video: str,
        languages: Sequence[str] = ("en",),
        *,
        transcript_type: str = "any",
        preserve_formatting: bool = False,
    ) -> Dict[str, Any]:
        """A transcript as the API's JSON: language, language_code, is_generated, snippets."""
        body = self._body(video, languages, transcript_type, preserve_formatting, "json")
        return self._json("POST", "/api/v1/transcript", ("snippets", "language_code"), body)

    def fetch_text(
        self,
        video: str,
        languages: Sequence[str] = ("en",),
        *,
        format: str = "text",
        transcript_type: str = "any",
        preserve_formatting: bool = False,
    ) -> str:
        """A transcript formatted by the API as "text", "srt" or "webvtt"."""
        body = self._body(video, languages, transcript_type, preserve_formatting, format)
        return self._send("POST", "/api/v1/transcript", body).content.decode("utf-8", "replace")

    def list(self, video: str) -> Dict[str, Any]:
        """The transcripts that exist for a video."""
        return self._json("GET", f"/api/v1/transcript/{self._video(video)}/list", ("transcripts",))

    def video_metadata(self, video: str) -> Dict[str, Any]:
        return self._json("GET", f"/api/v1/metadata/{self._video(video)}", ("video_id",))

    def channel_metadata(self, channel: str) -> Dict[str, Any]:
        """Metadata for a UC... channel ID, an @handle or a channel URL."""
        ref = extract_channel_ref(channel)
        if ref is None:
            raise _client_error(
                "InvalidChannelRef", "Expected a UC... channel ID, an @handle or a channel URL."
            )
        return self._json("GET", f"/api/v1/channel/{ref}", ("channel_id",))

    @staticmethod
    def _video(video: str) -> str:
        video_id = extract_video_id(video)
        if video_id is None:
            raise _client_error(
                "InvalidVideoId", "Expected an 11-character YouTube video ID or a video URL."
            )
        return video_id

    def _body(
        self, video: str, languages: Sequence[str], kind: str, formatting: bool, format: str
    ) -> Dict[str, Any]:
        codes: List[str] = [languages] if isinstance(languages, str) else [*languages]
        return {
            "video_id": self._video(video),
            "languages": codes,
            "transcript_type": kind,
            "preserve_formatting": formatting,
            "format": format,
        }

    def _json(
        self, method: str, path: str, required: Sequence[str], body: Optional[Dict[str, Any]] = None
    ) -> Dict[str, Any]:
        response = self._send(method, path, body)
        try:
            data = response.json()
        except ValueError:
            data = None
        if not isinstance(data, dict) or any(name not in data for name in required):
            raise TranscriptytError(
                "InvalidResponse",
                "Transcriptyt sent an answer this client cannot read.",
                status=response.status_code,
                request_id=response.headers.get("X-Request-ID"),
            )
        return data

    def _send(self, method: str, path: str, body: Optional[Dict[str, Any]]) -> requests.Response:
        # auth= is set so that requests never replaces our header with one from ~/.netrc.
        def bearer(request: requests.PreparedRequest) -> requests.PreparedRequest:
            request.headers["Authorization"] = f"Bearer {self._key}"
            return request

        failure: TranscriptytError
        try:
            response = self._session.request(
                method,
                self._url + path,
                json=body,
                headers={"Accept": "application/json, text/*;q=0.9", "User-Agent": _USER_AGENT},
                auth=bearer,
                timeout=self._timeout,
                allow_redirects=False,
            )
        except requests.Timeout:
            failure = TranscriptytError(
                "Timeout", f"Transcriptyt did not answer within {self._timeout:g} seconds."
            )
        except requests.RequestException as error:
            # Only the kind of error: its text can hold proxy credentials.
            failure = TranscriptytError(
                "NetworkError", f"Could not reach Transcriptyt ({type(error).__name__})."
            )
        else:
            if 200 <= response.status_code < 300:
                return response
            failure = self._http_error(response)
        raise failure

    def _http_error(self, response: requests.Response) -> TranscriptytError:
        try:
            data = response.json()
        except ValueError:
            data = None
        data = data if isinstance(data, dict) else {}

        def text(name: str) -> Optional[str]:
            value = data.get(name)
            return value.replace(self._key, "[redacted]")[:500] if isinstance(value, str) else None

        status = response.status_code
        code = text("error") or "HttpError"
        upgrade_url = text("upgrade_url")
        header = response.headers.get("Retry-After", "").strip()
        retry_after = int(header) if re.fullmatch(r"[0-9]{1,9}", header) else None
        message = (
            f"Transcriptyt answered {status} {code}: {text('message') or 'no details given.'}"
        )
        if status == 401:
            message += f" Check {API_KEY_VARIABLE}, or create a new key at {_SITE}."
        if retry_after is not None:
            message += f" Retry after {retry_after} seconds."
        if status == 429 and code != "TooManyFailedAuthentications":
            message += f" Higher limits: {upgrade_url or _SITE + '/pricing'}"
        return TranscriptytError(
            code,
            message,
            status=status,
            retry_after=retry_after,
            upgrade_url=upgrade_url,
            request_id=response.headers.get("X-Request-ID"),
        )
