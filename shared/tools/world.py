#!/usr/bin/env python3
"""The coasts of the world, for the small map of people who are far away.

    python3 shared/tools/world.py ne_110m_land.geojson shared/src/commonMain/composeResources/files/maps/world.txt

Data: Natural Earth, "Land" 1:110m, in the public domain. From https://github.com/nvkelso/natural-earth-vector, folder geojson.

One line for each ring: its points as "east,north" steps from the point before, in tenths of a degree, the first from 0,0.
Antarctica is left out.
"""
import json, sys

rings = []
for feature in json.load(open(sys.argv[1]))["features"]:
    shape = feature["geometry"]
    for polygon in [shape["coordinates"]] if shape["type"] == "Polygon" else shape["coordinates"]:
        for ring in polygon:
            if max(lat for _, lat in ring) < -58:
                continue
            points = []
            for lon, lat in ring:
                point = (round(lon * 10), round(lat * 10))
                if not points or points[-1] != point:
                    points.append(point)
            if points[0] == points[-1]:
                points.pop()
            if len(points) >= 4:
                rings.append(points)

with open(sys.argv[2], "w") as out:
    for points in sorted(rings, key=len, reverse=True):
        x = y = 0
        steps = []
        for lon, lat in points:
            steps.append(f"{lon - x},{lat - y}")
            x, y = lon, lat
        out.write(" ".join(steps) + "\n")
