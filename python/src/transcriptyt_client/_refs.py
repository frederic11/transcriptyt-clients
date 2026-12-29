"""Reduce YouTube video and channel references to the IDs the API takes."""

import re
from typing import Optional
from urllib.parse import SplitResult, parse_qs, urlsplit

_VIDEO_ID = re.compile(r"[A-Za-z0-9_-]{11}\Z")
_CHANNEL_ID = re.compile(r"UC[A-Za-z0-9_-]{22}\Z")
_HANDLE = re.compile(r"[A-Za-z0-9._-]{3,30}\Z")
_FORBIDDEN = re.compile(r"[\\\x00-\x20\x7f-\x9f]")


def _youtube_url(value: str) -> Optional[SplitResult]:
    """The parsed URL when it is an http(s) YouTube URL without credentials."""
    if _FORBIDDEN.search(value):
        return None
    if "://" not in value.split("?", 1)[0]:
        value = "https://" + value
    try:
        url = urlsplit(value)
        host = (url.hostname or "").rstrip(".")
    except ValueError:
        return None
    if url.scheme not in ("http", "https") or "@" in url.netloc:
        return None
    if host in ("youtu.be", "www.youtu.be"):
        return url
    for domain in ("youtube.com", "youtube-nocookie.com"):
        if host == domain or host.endswith("." + domain):
            return url
    return None


def _is_short(url: SplitResult) -> bool:
    return (url.hostname or "").rstrip(".").endswith("youtu.be")


def extract_video_id(value: str) -> Optional[str]:
    """The 11-character ID from an ID or a YouTube video URL, or None."""
    value = value.strip()
    if _VIDEO_ID.match(value):
        return value
    url = _youtube_url(value)
    if url is None:
        return None
    if _is_short(url):
        candidate = url.path.lstrip("/").split("/")[0]
    else:
        candidate = parse_qs(url.query).get("v", [""])[0]
        if not candidate:
            match = re.match(r"/(?:shorts|embed|live|v)/([^/]+)", url.path)
            candidate = match.group(1) if match else ""
    return candidate if _VIDEO_ID.match(candidate) else None


def extract_channel_ref(value: str) -> Optional[str]:
    """A UC... channel ID or an @handle from an ID, handle or channel URL, or None."""
    value = value.strip()
    if "/" in value:
        url = _youtube_url(value)
        if url is None or _is_short(url):
            return None
        match = re.match(r"/(?:channel/(UC[^/]+)|(@[^/]+))(?:/|\Z)", url.path)
        if match is None:
            return None
        value = match.group(1) or match.group(2)
    if _CHANNEL_ID.match(value):
        return value
    handle = value[1:] if value.startswith("@") else value
    return "@" + handle if _HANDLE.match(handle) else None
