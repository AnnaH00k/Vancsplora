"""
Draws the app icon: the outline of Vancouver's downtown peninsula and Stanley Park, white on black.

The coastline is the City of Vancouver's "Shoreline 2002" open data, licensed under the Open Government Licence -
Vancouver. Download it, then run from the project folder:

    curl -o shoreline.json https://opendata.vancouver.ca/api/explore/v2.1/catalog/datasets/shoreline-2002/exports/geojson
    python3 design/icon/make_icon.py shoreline.json
    swift design/icon/flatten.swift design/icon/app-icon.svg iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon.png

It writes the master SVG, the web favicon and the Android launcher icon. The last line makes the iPhone PNG.
"""
import json, math, sys

# The peninsula's shore runs from Burrard Inlet at longitude -123.106, west round Stanley Park, and back along False
# Creek to the same longitude. The shape is closed with a straight cut there.
FIRST, LAST = 3636, 11252
SMOOTH_M = 125   # Gaussian smoothing along the shore, in metres
SIMPLIFY_M = 5   # Douglas-Peucker tolerance, in metres
DETOUR_M = 140   # piers, causeways and marinas that come back within this distance are left out


def outline(path):
    coords = json.load(open(path))["features"][0]["geometry"]["coordinates"][FIRST:LAST]
    lat0 = 49.29; kx = 111320 * math.cos(math.radians(lat0)); ky = 110540
    pts = [((lon + 123.13) * kx, (lat0 - lat) * ky) for lon, lat in coords]
    kept, i, n = [], 0, len(pts)
    while i < n:
        kept.append(pts[i])
        back = next((j for j in range(min(n - 1, i + 3000), i + 15, -1) if math.dist(pts[i], pts[j]) < DETOUR_M), None)
        i = back if back else i + 1
    loop = kept + [kept[0]]
    even = []
    for a, b in zip(loop, loop[1:]):
        k = max(1, int(math.dist(a, b) // 5))
        even += [(a[0] + (b[0] - a[0]) * t / k, a[1] + (b[1] - a[1]) * t / k) for t in range(k)]
    s = SMOOTH_M / 5; r = int(3 * s); w = [math.exp(-0.5 * (k / s) ** 2) for k in range(-r, r + 1)]; m = len(even)
    smooth = []
    for i in range(m):
        tx = ty = tw = 0
        for k, wk in zip(range(-r, r + 1), w):
            x, y = even[(i + k) % m]; tx += x * wk; ty += y * wk; tw += wk
        smooth.append((tx / tw, ty / tw))
    h = len(smooth) // 2
    return simplify(smooth[:h + 1])[:-1] + simplify(smooth[h:] + [smooth[0]])[:-1]


def simplify(p):
    if len(p) < 3:
        return p
    (x1, y1), (x2, y2) = p[0], p[-1]; dx, dy = x2 - x1, y2 - y1; n = math.hypot(dx, dy) or 1e-9
    i, far = 0, -1
    for j in range(1, len(p) - 1):
        d = abs(dy * p[j][0] - dx * p[j][1] + x2 * y1 - y2 * x1) / n
        if d > far:
            i, far = j, d
    return simplify(p[:i + 1])[:-1] + simplify(p[i:]) if far > SIMPLIFY_M else [p[0], p[-1]]


def path_data(pts, size, share):
    """The outline centred in a size x size square, its longer side taking `share` of it."""
    xs = [p[0] for p in pts]; ys = [p[1] for p in pts]
    w, h = max(xs) - min(xs), max(ys) - min(ys); sc = size * share / max(w, h)
    ox = size / 2 - (min(xs) + w / 2) * sc; oy = size / 2 - (min(ys) + h / 2) * sc
    return "M" + " L".join(f"{ox + x * sc:.1f},{oy + y * sc:.1f}" for x, y in pts) + " Z"


def main(shoreline):
    pts = outline(shoreline)
    with open("design/icon/app-icon.svg", "w") as f:
        f.write('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="1024" height="1024">'
                '<rect width="1024" height="1024" fill="#000"/>'
                f'<path d="{path_data(pts, 1024, 0.74)}" fill="none" stroke="#fff" stroke-width="36" stroke-linejoin="round"/>'
                '</svg>\n')
    # Small in a browser tab: a bigger outline and a thicker line.
    with open("webApp/src/wasmJsMain/resources/favicon.svg", "w") as f:
        f.write('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024">'
                '<rect width="1024" height="1024" rx="224" fill="#000"/>'
                f'<path d="{path_data(pts, 1024, 0.80)}" fill="none" stroke="#fff" stroke-width="64" stroke-linejoin="round"/>'
                '</svg>\n')
    # Android adaptive icon: only the middle 66 of 108 dp is sure to show, so the outline stays inside that.
    with open("androidApp/src/main/res/drawable/ic_launcher_foreground.xml", "w") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<!-- Made by design/icon/make_icon.py: Vancouver\'s downtown peninsula and Stanley Park. -->\n'
                '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:width="108dp" android:height="108dp"\n'
                '    android:viewportWidth="1024" android:viewportHeight="1024">\n'
                '    <path\n'
                '        android:strokeColor="#FFFFFF" android:strokeWidth="26" android:strokeLineJoin="round"\n'
                f'        android:pathData="{path_data(pts, 1024, 0.58)}" />\n'
                '</vector>\n')
    with open("androidApp/src/main/res/drawable/ic_launcher_background.xml", "w") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:width="108dp" android:height="108dp"\n'
                '    android:viewportWidth="108" android:viewportHeight="108">\n'
                '    <path android:fillColor="#000000" android:pathData="M0,0h108v108h-108z" />\n'
                '</vector>\n')
    print(f"{len(pts)} points")


if __name__ == "__main__":
    main(sys.argv[1])
