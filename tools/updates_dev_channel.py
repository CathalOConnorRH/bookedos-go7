#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""The updater's schema 2 development override (docs/specs/UPDATES.md, "The development override"), as
tools/updates-test-channel.sh writes it to /data/misc/bookedos/dev/channel.json:

    python3 -I tools/updates_dev_channel.py <test root public PEM> <port> <feed>[,<feed>...]

prints {"schema":2, "url":"http://127.0.0.1:<port>/v2", "key":"<PEM>", "feeds":[...], "default":"<first feed>"}.
Refuses what updater 1.4.0 would refuse (core Identity.kt, Channel.parse): a feed name outside [a-z0-9-], a feed
given twice, a key that is not a public key. The device takes the file only with rooted debugging on.
"""
import json, re, sys

FEED = re.compile(r"[a-z0-9][a-z0-9-]{0,63}\Z")


def override(pem: str, port: int, feeds: list) -> dict:
    if "PRIVATE KEY" in pem or "-----BEGIN PUBLIC KEY-----" not in pem:
        raise ValueError("the key must be a public key in PEM form (the test root's .pub.pem)")
    if not feeds or len(set(feeds)) != len(feeds) or not all(FEED.match(f) for f in feeds):
        raise ValueError(f"bad feed list {feeds}: lower-case words joined by '-', each once")
    if not 0 < port < 65536:
        raise ValueError("bad port")
    return {"schema": 2, "url": f"http://127.0.0.1:{port}/v2", "key": pem, "feeds": feeds, "default": feeds[0]}


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    try:
        doc = override(open(sys.argv[1]).read(), int(sys.argv[2]), [f for f in sys.argv[3].split(",") if f])
    except (OSError, ValueError) as e:
        sys.exit(f"!! {e}")
    print(json.dumps(doc))


if __name__ == "__main__":
    main()
