#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Every US populated place for BookedWeather's map and "places in this ZIP code" list, from GeoNames (CC BY 4.0):
towns, villages, hamlets and the named neighborhoods inside cities (2026-11-18: "unable to see smaller towns
inside a city"). Abandoned, historical and destroyed places are left out.

Input: downloads/geonames/us/US.txt (export/dump/US.zip) and downloads/geonames/admin1CodesASCII.txt.
Places with their own post office (a name in GeoNames' ZIP code list, export/zip/US.zip, within 10 mi) are marked, so
the map names a hamlet with its own post office before a crossroads with no population given (2026-11-18).

Output: apps/weather/app/src/main/assets/us_towns.tsv: name, state, latitude, longitude, population, kind
(0 a town, 1 a neighborhood of a city), post (1 = has its own ZIP code).
"""
import math, os
BASE = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(BASE, "downloads/geonames")
OUT = os.path.join(BASE, "apps/weather/app/src/main/assets/us_towns.tsv")
SKIP = {"PPLQ", "PPLH", "PPLW", "PPLCH"}
admin = {}
for line in open(os.path.join(SRC, "admin1CodesASCII.txt"), encoding="utf-8"):
    f = line.rstrip("\n").split("\t")
    if len(f) >= 2: admin[f[0]] = f[1]
post = {}
for line in open(os.path.join(SRC, "zip/US.txt"), encoding="utf-8"):
    f = line.rstrip("\n").split("\t")
    if len(f) < 11 or not f[9]: continue
    post.setdefault((f[2].lower(), f[4]), []).append((float(f[9]), float(f[10])))
def has_post(name, state, lat, lon):
    for (a, b) in post.get((name.lower(), state), []):
        if math.hypot(a - lat, (b - lon) * math.cos(math.radians(lat))) * 111 < 16: return 1
    return 0
rows, seen = [], set()
for line in open(os.path.join(SRC, "us/US.txt"), encoding="utf-8"):
    f = line.rstrip("\n").split("\t")
    if len(f) < 15 or f[6] != "P" or f[7] in SKIP or f[8] != "US": continue
    state = admin.get(f"US.{f[10]}", "")
    if not state: continue
    lat, lon = round(float(f[4]), 4), round(float(f[5]), 4)
    key = (f[1].lower(), state, round(lat, 2), round(lon, 2))  # the same name twice within about half a mile
    if key in seen: continue
    seen.add(key)
    rows.append((f[1].replace("\t", " "), state, f"{lat:.4f}", f"{lon:.4f}", int(f[14] or 0), 1 if f[7] == "PPLX" else 0,
                 has_post(f[1], f[10], lat, lon)))
rows.sort(key=lambda r: (r[1], r[0]))
os.makedirs(os.path.dirname(OUT), exist_ok=True)
with open(OUT, "w", encoding="utf-8") as o:
    o.write("# GeoNames US populated places (CC BY 4.0, www.geonames.org): name, state, latitude, longitude, population, kind (1 = neighborhood), post (1 = own ZIP code)\n")
    for r in rows: o.write("\t".join(map(str, r)) + "\n")
print(len(rows), "places ->", OUT, os.path.getsize(OUT), "bytes")
