"""Runs ../contract/contract.json. No network: requests go to a stub adapter."""

import json
import os
from pathlib import Path

import pytest
import requests
from requests.adapters import BaseAdapter
from youtube_transcript_api import CouldNotRetrieveTranscript, FetchedTranscript
from youtube_transcript_api import FetchedTranscriptSnippet
from youtube_transcript_api.formatters import FormatterLoader

from transcriptyt_client import (
    TranscriptytClient,
    TranscriptytError,
    YouTubeTranscriptApi,
    extract_channel_ref,
    extract_video_id,
)

PATH = Path(__file__).parents[2] / "contract" / "contract.json"
CONTRACT = json.loads(PATH.read_text("utf-8"))
KEY = CONTRACT["api_key"]


class StubAdapter(BaseAdapter):
    def __init__(self, exchanges):
        super().__init__()
        self.exchanges = list(exchanges)

    def close(self):
        pass

    def send(self, request, **kwargs):
        assert self.exchanges, f"unexpected request: {request.method} {request.url}"
        exchange = self.exchanges.pop(0)
        expected = CONTRACT["requests"][exchange["request"]]
        answer = CONTRACT["responses"][exchange["response"]]
        assert (request.method, request.url) == (expected["method"], expected["url"])
        if "json" in expected:
            assert json.loads(request.body) == expected["json"]
            assert request.headers["Content-Type"] == "application/json"
        for name, value in expected.get("headers", {}).items():
            assert value in request.headers[name]
        assert KEY not in request.url and KEY not in str(request.body)
        if exchange["request"].startswith("api_"):
            assert request.headers["Authorization"] == f"Bearer {KEY}"
        else:
            assert KEY not in str(request.headers) and "Authorization" not in request.headers
        if "network_error" in answer:
            timeout = answer["network_error"] == "timeout"
            raise (requests.ReadTimeout if timeout else requests.ConnectionError)(f"stub {KEY}")
        response = requests.Response()
        response.status_code = answer["status"]
        response.headers.update(answer["headers"])
        response.encoding = "utf-8"
        response._content = answer["body"].encode("utf-8")
        response.url, response.request = request.url, request
        return response


def session(adapter):
    result = requests.Session()
    result.trust_env = False
    for prefix in ("http://", "https://"):
        result.mount(prefix, adapter)
    return result


def run(case, adapter, events):
    options = dict(case["client"])
    args = case["args"]
    video = args.get("video")
    if case["op"] in ("fetch", "list"):
        api = YouTubeTranscriptApi(
            http_client=session(adapter),
            api_session=session(adapter),
            on_fallback=events.append,
            **options,
        )
        if case["op"] == "list":
            listed = api.list(video)
            fields = ("language", "language_code", "is_generated", "is_translatable")
            return {
                "video_id": listed.video_id,
                "source": listed.source,
                "transcripts": [{f: getattr(t, f) for f in fields} for t in listed],
            }
        result = api.fetch(
            video,
            args.get("languages", ["en"]),
            args.get("preserve_formatting", False),
            transcript_type=args.get("type", "any"),
        )
        return {
            "video_id": result.video_id,
            "language": result.language,
            "language_code": result.language_code,
            "is_generated": result.is_generated,
            "source": result.source,
            "snippets": result.to_raw_data(),
        }
    client = TranscriptytClient(session=session(adapter), **options)
    assert KEY not in repr(client)
    if case["op"] == "api_fetch":
        return {**client.fetch(video), "source": "transcriptyt"}
    if case["op"] == "api_fetch_text":
        return client.fetch_text(video, format=args["format"])
    if case["op"] == "api_metadata":
        return client.video_metadata(video)
    if case["op"] == "api_channel":
        return client.channel_metadata(args["channel"])
    data = client.list(video)
    for item in data["transcripts"]:
        item.pop("translation_languages")
    return {**data, "source": "transcriptyt"}


def describe(error):
    if isinstance(error, TranscriptytError):
        return error.code, error.source
    if isinstance(error, CouldNotRetrieveTranscript):
        name = type(error).__name__
        return {"FailedToCreateConsentCookie": "ConsentCookieFailed"}.get(name, name), "youtube"
    assert isinstance(error, requests.ConnectionError), repr(error)
    return "NetworkError", "youtube"  # the original library lets requests' errors through


@pytest.mark.parametrize("case", CONTRACT["cases"], ids=lambda case: case["name"])
def test_case(case, monkeypatch, caplog):
    caplog.set_level("DEBUG")
    monkeypatch.delenv("TRANSCRIPTYT_API_KEY", raising=False)
    for name, value in case["env"].items():
        monkeypatch.setenv(name, value)
    adapter, events, expect = StubAdapter(case["http"]), [], case["expect"]
    if "result" in expect:
        assert run(case, adapter, events) == expect["result"]
    else:
        with pytest.raises(Exception) as caught:
            run(case, adapter, events)
        error, wanted = caught.value, dict(expect["error"])
        assert describe(error) == (wanted.pop("code"), wanted.pop("source"))
        text = str(error)
        assert all(part in text for part in wanted.pop("message_contains", []))
        assert not any(part in text for part in wanted.pop("message_excludes", []))
        if "cause" in wanted:
            assert type(error.__cause__).__name__ == wanted.pop("cause")
            assert isinstance(error, CouldNotRetrieveTranscript)
        for name, value in wanted.items():
            assert getattr(error, name) == value, name
        if "stub" not in text:  # requests' own YouTube error, whose text is the stub's
            assert KEY not in text + repr(error) + repr(vars(error))
    assert adapter.exchanges == [], "expected requests were not made"
    assert len(events) == case["fallback_events"]
    assert KEY not in caplog.text


@pytest.mark.parametrize("row", CONTRACT["video_ids"], ids=lambda row: repr(row["input"]))
def test_video_id(row):
    assert extract_video_id(row["input"]) == row["output"]


@pytest.mark.parametrize("row", CONTRACT["channel_refs"], ids=lambda row: repr(row["input"]))
def test_channel_ref(row):
    assert extract_channel_ref(row["input"]) == row["output"]


@pytest.mark.parametrize("row", CONTRACT["formats"])
def test_format(row):
    snippets = [FetchedTranscriptSnippet(**s) for s in row["snippets"]]
    transcript = FetchedTranscript(snippets, "x", "English", "en", False)
    assert FormatterLoader().load(row["format"]).format_transcript(transcript) == row["output"]


def test_contract_was_found():
    assert os.path.getsize(PATH) and len(CONTRACT["cases"]) > 60
