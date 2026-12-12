import json
import os
from http.server import BaseHTTPRequestHandler, HTTPServer

LOG = "/wake/requests.jsonl"


class Waker(BaseHTTPRequestHandler):
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        request = json.loads(body)
        with open(LOG, "a") as log:
            log.write(json.dumps({"auth": self.headers.get("Authorization", ""), **request}) + "\n")
        allowed = request.get("player") != os.environ.get("REFUSE", "")
        self.send_response(202 if allowed else 403)
        self.end_headers()

    def log_message(self, *args):
        pass


HTTPServer(("0.0.0.0", 8080), Waker).serve_forever()
