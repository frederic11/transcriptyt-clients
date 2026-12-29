"""The real HTTP layer against contract/mock_server.py."""

import json
import os
import socket
import subprocess
import sys
import time
from pathlib import Path

import pytest
import requests

from transcriptyt_client import TranscriptytClient, TranscriptytError

CONTRACT = Path(__file__).parents[2] / "contract"
KEY = json.loads((CONTRACT / "contract.json").read_text("utf-8"))["api_key"]


@pytest.fixture(scope="module")
def url():
    if "MOCK_API_URL" in os.environ:
        yield os.environ["MOCK_API_URL"]
        return
    with socket.socket() as free:
        free.bind(("127.0.0.1", 0))
        port = free.getsockname()[1]
    server = subprocess.Popen([sys.executable, str(CONTRACT / "mock_server.py"), str(port)])
    base = f"http://127.0.0.1:{port}"
    for _ in range(100):
        try:
            requests.get(base + "/redirected-requests", timeout=1)
            break
        except requests.ConnectionError:
            time.sleep(0.05)
    yield base
    server.terminate()
    server.wait()


def failure(url, video, **options):
    with pytest.raises(TranscriptytError) as caught:
        TranscriptytClient(KEY, api_url=url, **options).fetch(video)
    return caught.value


def test_transcript(url, tmp_path, monkeypatch):
    netrc = tmp_path / "netrc"  # requests must not swap our key for one from ~/.netrc
    netrc.write_text("machine 127.0.0.1 login someone password else\n")
    monkeypatch.setenv("NETRC", str(netrc))
    result = TranscriptytClient(KEY, api_url=url).fetch("abcDEF12345")
    assert result["snippets"][1]["text"] == "Grüße & 日本語"


def test_redirect_is_not_followed(url):
    error = failure(url, "redirect_01")
    assert (error.code, error.status) == ("HttpError", 307)
    assert requests.get(url + "/redirected-requests", timeout=5).text == "0"


def test_limit(url):
    error = failure(url, "limited_429")
    assert (error.code, error.retry_after) == ("TooManyRequests", 86400)


def test_timeout(url):
    assert failure(url, "slow_answer", timeout=0.5).code == "Timeout"


def test_unreachable():
    assert failure("http://127.0.0.1:1", "abcDEF12345").code == "NetworkError"
