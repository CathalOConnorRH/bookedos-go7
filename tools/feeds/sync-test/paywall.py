#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""A paywalled test site for Feeds' site sign-in (SignInScreen, SignIns, Net cookies): a summary-only feed, an article
page that shows a paywall stub unless the request carries the cookie session=feeds-test, and a sign-in form that sets it
(test account: reader / paywall-test-1, nothing real). Every request's Cookie header is logged, to see which requests
carried it. `python3 paywall.py` serves on 127.0.0.1:8093; `adb reverse tcp:8093 tcp:8093` makes it localhost on the tablet."""
import http.server, urllib.parse

ARTICLE = "<p>" + " ".join(["The full article text, only for signed-in readers: e-paper holds its picture without power."] * 12) + "</p>"

class H(http.server.BaseHTTPRequestHandler):
    def send(self, code, body, ctype="text/html; charset=utf-8", extra=()):
        b = body.encode(); self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(b)))
        for k, v in extra: self.send_header(k, v)
        self.end_headers(); self.wfile.write(b)

    def do_GET(self):
        print("GET", self.path, "cookie:", self.headers.get("Cookie"), flush=True)
        signed = "session=feeds-test" in (self.headers.get("Cookie") or "")
        if self.path == "/feed.xml":
            self.send(200, """<?xml version="1.0"?><rss version="2.0"><channel><title>Paywall Test</title><link>http://localhost:8093/</link>
<item><title>A paywalled article</title><link>http://localhost:8093/article</link><guid>pw-1</guid><pubDate>Wed, 02 Dec 2026 18:00:00 -0700</pubDate>
<description>Only a teaser here...</description></item></channel></rss>""", "application/rss+xml")
        elif self.path == "/article":
            self.send(200, "<html><head><title>A paywalled article</title></head><body><article><h1>A paywalled article</h1>"
                      + (ARTICLE if signed else "<p>Subscribe to continue reading. Sign in to read this article.</p>") + "</article></body></html>")
        else:
            self.send(200, "<html><body><h1>Paywall Test</h1>" + ("<p>Signed in.</p>" if signed else
                "<form method=post action=/login><p><input name=user placeholder=User></p><p><input name=pass type=password placeholder=Password></p><p><button>Sign in</button></p></form>") + "</body></html>")

    def do_POST(self):
        form = urllib.parse.parse_qs(self.rfile.read(int(self.headers.get("Content-Length", 0))).decode())
        ok = form.get("user") == ["reader"] and form.get("pass") == ["paywall-test-1"]
        print("POST", self.path, "ok" if ok else "refused", flush=True)
        self.send(200, "<html><body><p>Signed in.</p></body></html>" if ok else "<p>Wrong.</p>", extra=[("Set-Cookie", "session=feeds-test; Path=/")] if ok else [])

http.server.ThreadingHTTPServer(("127.0.0.1", 8093), H).serve_forever()
