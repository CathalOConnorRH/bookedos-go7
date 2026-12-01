#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""World clock city list for BookedClock, from GeoNames (CC BY 4.0, geonames.org).

Input: downloads/geonames/cities15000.txt and admin1CodesASCII.txt (download.geonames.org/export/dump).
Output: apps/clock/app/src/main/assets/cities.tsv, one city a line, largest first:
    name, ascii name, state or province, country code, time zone, population
"""
import os, sys
BASE = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(BASE, "downloads/geonames")
OUT = os.path.join(BASE, "apps/clock/app/src/main/assets/cities.tsv")

admin = {}
for line in open(os.path.join(SRC, "admin1CodesASCII.txt"), encoding="utf-8"):
    f = line.rstrip("\n").split("\t")
    if len(f) >= 2: admin[f[0]] = f[1]

rows = []
for line in open(os.path.join(SRC, "cities15000.txt"), encoding="utf-8"):
    f = line.rstrip("\n").split("\t")
    name, ascii_, cc, a1, pop, zone = f[1], f[2], f[8], f[10], int(f[14] or 0), f[17]
    if not zone or "/" not in zone: continue
    clean = lambda s: s.replace("\t", " ").strip()
    rows.append((clean(name), clean(ascii_), clean(admin.get(f"{cc}.{a1}", "")), cc, zone, pop))

rows.sort(key=lambda r: -r[5])
os.makedirs(os.path.dirname(OUT), exist_ok=True)
with open(OUT, "w", encoding="utf-8") as o:
    o.write("# GeoNames cities15000 (CC BY 4.0, www.geonames.org): name, ascii, region, country, zone, population\n")
    for r in rows: o.write("\t".join(map(str, r)) + "\n")
print(len(rows), "cities ->", OUT, os.path.getsize(OUT), "bytes")
