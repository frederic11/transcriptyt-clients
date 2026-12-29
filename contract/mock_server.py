"""
A local stand-in for the Transcriptyt API, for the tests that use real sockets.

    python3 contract/mock_server.py 8099      # then MOCK_API_URL=http://127.0.0.1:8099

It listens on 127.0.0.1 only and answers POST /api/v1/transcript by video ID:
abcDEF12345 a transcript, redirect_01 a redirect, limited_429 a 429, slow_answer
nothing for 3 seconds. GET /redirected-requests says how many redirects were followed.
"""

import json
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

CONTRACT = json.loads((Path(__file__).parent / "contract.json").read_text("utf-8"))
followed = 0


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def answer(self, status, headers, body):
        data = body.encode("utf-8")
        self.send_response(status)
        for name, value in headers.items():
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(data)))
        try:
            self.end_headers()
            self.wfile.write(data)
        except ConnectionError:
            self.close_connection = True  # a client that timed out, as the tests want

    def canned(self, name):
        self.answer(**CONTRACT["responses"][name])

    def do_GET(self):
        global followed
        if self.path == "/redirected-requests":
            self.answer(200, {}, str(followed))
        else:
            followed += self.path == "/elsewhere"
            self.canned("api_404")

    def do_POST(self):
        global followed
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if self.path != "/api/v1/transcript":
            followed += self.path == "/elsewhere"
            return self.canned("api_404")
        if self.headers.get("Authorization") != "Bearer " + CONTRACT["api_key"]:
            return self.canned("api_401")
        video = json.loads(body)["video_id"]
        if video == "redirect_01":
            self.answer(307, {"Location": "/elsewhere"}, "")
        elif video == "limited_429":
            self.canned("api_429")
        else:
            if video == "slow_answer":
                time.sleep(3)
            self.canned("api_transcript")

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    ThreadingHTTPServer.daemon_threads = True
    ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
