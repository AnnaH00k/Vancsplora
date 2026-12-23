"""Packs every shop, restaurant, pool and library of Metro Vancouver into one small file for the app's map.

    python3 shared/tools/places.py <places.json of our server> shared/src/commonMain/composeResources/files/maps/places.txt

Our server reads the places from OpenStreetMap once a week and keeps them as places.json in its data folder. The app
ships with a copy, so the map is full without a connection and nobody learns which part of town someone looks at.
One place per line, tab-separated: id, name, kind, category, address, city, opening hours, phone, web page, lat, lon.
"""
import json
import sys

source, target = sys.argv[1:3]
with open(source, encoding="utf-8") as f:
    data = json.load(f)


def text(place, field):
    return " ".join(str(place.get(field) or "").split())


rows = []
for p in data["value"]:
    if p.get("source") != "OpenStreetMap" or p.get("lat") is None or p.get("lon") is None:
        continue
    fields = [text(p, f) for f in ("id", "name", "kind", "category", "address", "city", "openingHours", "phone", "url")]
    fields[0] = fields[0].removeprefix("osm-")
    rows.append("\t".join(fields + [f"{p['lat']:.5f}", f"{p['lon']:.5f}"]))
# Sorted, so the next version differs only where the town does.
rows.sort()
with open(target, "w", encoding="utf-8", newline="\n") as out:
    out.write("\n".join(rows) + "\n")
print(len(rows), "places,", sum(len(r.encode()) + 1 for r in rows) // 1024, "kB")
