#!/usr/bin/env python3
"""Small streets of Metro Vancouver from OpenStreetMap, for the maps in the app.

    python3 shared/tools/streets.py <folder for raw answers> shared/src/commonMain/composeResources/files/maps/small-streets.bin

Raw answers are kept, so a second run only asks for what is missing. Use a new folder to get newer streets, which once a
year is plenty. The main roads are in streets.json and left out here. Data: OpenStreetMap contributors, ODbL.

The file is a row of numbers as written by number() and step(): how many streets, then for each how many points, then for each
point its step east and north from the point before, in 1/100000 degree. The first starts at WEST, SOUTH.
"""
import json, math, os, sys, time, urllib.error, urllib.parse, urllib.request

WEST, SOUTH, EAST, NORTH = -123.35, 48.99, -122.40, 49.44
KINDS = "tertiary|unclassified|residential|living_street|pedestrian"
API = "https://overpass-api.de/api/interpreter"
TOLERANCE = 3e-5  # about 3 m


def fetch(raw):
    os.makedirs(raw, exist_ok=True)
    cols, rows = 5, 3
    for i in range(cols):
        for j in range(rows):
            path = os.path.join(raw, f"{i}-{j}.json")
            if os.path.exists(path):
                continue
            w, h = (EAST - WEST) / cols, (NORTH - SOUTH) / rows
            box = f"{SOUTH + j * h:.4f},{WEST + i * w:.4f},{SOUTH + (j + 1) * h:.4f},{WEST + (i + 1) * w:.4f}"
            query = f'[out:json][timeout:120];way["highway"~"^({KINDS})$"]["area"!="yes"]({box});out ids geom qt;'
            for attempt in range(8):
                try:
                    ask = urllib.request.Request(API, urllib.parse.urlencode({"data": query}).encode(), {"User-Agent": "streets-extract/1.0"})
                    with urllib.request.urlopen(ask, timeout=180) as answer:
                        text = answer.read()
                    found = json.loads(text)
                    if found.get("remark"):
                        raise ValueError(found["remark"][:120])
                    with open(path, "wb") as out:
                        out.write(text)
                    print(i, j, len(found["elements"]), "ways", len(text) // 1024, "kB", flush=True)
                    break
                except (urllib.error.URLError, ValueError, TimeoutError, OSError) as e:
                    print(i, j, "again:", str(e)[:120], flush=True)
                    time.sleep(20 * (attempt + 1))
            else:
                sys.exit(f"{path} is still missing")
            time.sleep(6)


def simplified(p):
    """Douglas-Peucker, with longitude squeezed to match latitude."""
    if len(p) < 3:
        return p
    k = math.cos(math.radians(49.2))
    keep, stack = {0, len(p) - 1}, [(0, len(p) - 1)]
    while stack:
        a, b = stack.pop()
        (ax, ay), (bx, by) = p[a], p[b]
        dx, dy = (bx - ax) * k, by - ay
        long = math.hypot(dx, dy)
        worst, at = 0, None
        for i in range(a + 1, b):
            x, y = (p[i][0] - ax) * k, p[i][1] - ay
            d = abs(x * dy - y * dx) / long if long else math.hypot(x, y)
            if d > worst:
                worst, at = d, i
        if worst > TOLERANCE:
            keep.add(at)
            stack += [(a, at), (at, b)]
    return [p[i] for i in sorted(keep)]


def number(value):
    """A number from 0 up in as few bytes as possible: seven bits a byte, the high bit says that more follow."""
    out = bytearray()
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)
    return out


def step(value):
    """The same for numbers that can be negative: the sign goes into the lowest bit."""
    return number(value * 2 if value >= 0 else -value * 2 - 1)


def write(raw, out):
    ways = {}
    for name in os.listdir(raw):
        if name.endswith(".json"):
            with open(os.path.join(raw, name)) as f:
                for way in json.load(f)["elements"]:
                    ways[way["id"]] = [(p["lon"], p["lat"]) for p in way["geometry"]]
    lines = []
    for way, points in ways.items():
        line = [(round((x - WEST) * 1e5), round((y - SOUTH) * 1e5)) for x, y in simplified(points)]
        line = [p for i, p in enumerate(line) if i == 0 or p != line[i - 1]]
        if len(line) > 1:
            # Neighbours next to each other, so that the steps between them stay small.
            lines.append((line[0][0] // 1000, line[0][1] // 1000, way, line))
    lines.sort()
    data, px, py = number(len(lines)), 0, 0
    for _, _, _, line in lines:
        data += number(len(line))
        for x, y in line:
            data += step(x - px) + step(y - py)
            px, py = x, y
    with open(out, "wb") as f:
        f.write(data)
    print(len(lines), "streets,", sum(len(l[3]) for l in lines), "points,", len(data) // 1024, "kB")


if __name__ == "__main__":
    fetch(sys.argv[1])
    write(sys.argv[1], sys.argv[2])
