# SPDX-License-Identifier: AGPL-3.0-only
"""Read a whole-device archive (wholedisk.py format) as if it were the device: read(offset, length) over the
compressed parts. Each part is opened once and read forward; a backwards read reopens it."""
import gzip
import json
from pathlib import Path


class Capture:
    def __init__(self, folder):
        self.folder = Path(folder)
        self.m = json.loads((self.folder / "manifest.json").read_text())
        if self.m.get("kind") != "whole-device":
            raise ValueError("not a whole-device archive")
        self.chunk, self.parts = self.m["chunk"], self.m["parts"]
        self.disk_bytes = self.m["disk_bytes"]
        self._open = {}

    def _stream(self, i, pos):
        cur = self._open.get(i)
        if cur is None or cur[1] > pos:
            if cur:
                cur[0].close()
            cur = [gzip.open(self.folder / self.parts[str(i)]["gz_file"], "rb"), 0]
            self._open[i] = cur
        if pos > cur[1]:
            cur[0].seek(pos)
            cur[1] = pos
        return cur

    def read(self, off, n):
        if off < 0 or off + n > self.disk_bytes:
            raise ValueError("read outside the disk")
        out = bytearray()
        while n:
            i, w = divmod(off, self.chunk)
            k = min(n, self.chunk - w)
            cur = self._stream(i, w)
            data = cur[0].read(k)
            cur[1] += len(data)
            if len(data) != k:
                raise IOError(f"part {i} ended early")
            out += data
            off += k
            n -= k
        return bytes(out)

    def close(self):
        for f, _ in self._open.values():
            f.close()
        self._open.clear()
