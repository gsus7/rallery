#!/usr/bin/env python3
"""Builds android/app/src/main/assets/map.bin, the offline map, from open data.

    python3 -I tools/build_map.py <folder with the sources> <output file>

Sources (see README): Natural Earth 1:10m GeoJSON files (public domain) and the GeoNames dumps
cities1000.zip, alternateNamesV2.zip and countryInfo.txt (CC BY 4.0).

File layout, integers are little-endian: "RMAP1", u32 count, then count entries
{u8 level, u16 x, u16 y, u32 offset, u32 size}, then the raw-deflate blobs. Offsets count from the first blob.
A tile blob: per layer {u8 id, varint parts, per part {varint points, zigzag varint dx, dy ...}}, in 1/4096 of a tile.
Entry (255, 0, 0) holds the cities, most populous first; (255, 1, 0) the countries.
"""
import io
import json
import math
import re
import struct
import sys
import zipfile
import zlib
from collections import defaultdict

LEVELS = (0, 3, 6)
EXTENT = 4096
# A little more than the tile itself, so that strokes and fills meet without seams.
MARGIN = 16 / EXTENT
LAND, LAKE, RIVER, ROAD, BORDER, REGION = range(1, 7)
POLYGONS = (LAND, LAKE)


def project(lon, lat):
    lat = max(-85.05, min(85.05, lat))
    return (lon + 180) / 360, 0.5 - math.log(math.tan(math.pi / 4 + math.radians(lat) / 2)) / (2 * math.pi)


def simplify(points, tolerance):
    """Douglas-Peucker without recursion."""
    if len(points) < 3:
        return points
    keep = bytearray(len(points))
    keep[0] = keep[-1] = 1
    stack = [(0, len(points) - 1)]
    limit = tolerance * tolerance
    while stack:
        first, last = stack.pop()
        ax, ay = points[first]
        dx, dy = points[last][0] - ax, points[last][1] - ay
        length = dx * dx + dy * dy
        worst, at = limit, -1
        for i in range(first + 1, last):
            px, py = points[i][0] - ax, points[i][1] - ay
            t = max(0.0, min(1.0, (px * dx + py * dy) / length)) if length else 0.0
            ex, ey = px - t * dx, py - t * dy
            d = ex * ex + ey * ey
            if d > worst:
                worst, at = d, i
        if at > 0:
            keep[at] = 1
            stack += [(first, at), (at, last)]
    return [p for p, k in zip(points, keep) if k]


def clip_ring(ring, axis, low, high):
    for limit, sign in ((low, 1), (high, -1)):
        out = []
        for i, b in enumerate(ring):
            a = ring[i - 1]
            ina, inb = sign * (a[axis] - limit) >= 0, sign * (b[axis] - limit) >= 0
            if ina != inb:
                t = (limit - a[axis]) / (b[axis] - a[axis])
                cut = [a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])]
                cut[axis] = limit
                out.append(tuple(cut))
            if inb:
                out.append(b)
        ring = out
        if len(ring) < 3:
            return []
    return ring


def clip_line(line, axis, low, high):
    """Returns the pieces of the line inside the strip."""
    parts, current = [], []
    for a, b in zip(line, line[1:]):
        d = b[axis] - a[axis]
        if d == 0:
            t0, t1 = (0.0, 1.0) if low <= a[axis] <= high else (1.0, 0.0)
        else:
            t0, t1 = sorted(((low - a[axis]) / d, (high - a[axis]) / d))
            t0, t1 = max(t0, 0.0), min(t1, 1.0)
        if t0 >= t1:
            if current:
                parts.append(current)
                current = []
            continue
        start = a if t0 == 0 else (a[0] + t0 * (b[0] - a[0]), a[1] + t0 * (b[1] - a[1]))
        end = b if t1 == 1 else (a[0] + t1 * (b[0] - a[0]), a[1] + t1 * (b[1] - a[1]))
        if not current:
            current = [start]
        current.append(end)
        if t1 < 1:
            parts.append(current)
            current = []
    if current:
        parts.append(current)
    return parts


def cut(shape, polygon, level, tiles, layer):
    """Splits a shape between the tiles of a level: first into columns, then into rows."""
    n = 1 << level

    def slices(piece, axis):
        values = [p[axis] for p in piece]
        first = max(0, int((min(values) - MARGIN / n) * n))
        last = min(n - 1, int((max(values) + MARGIN / n) * n))
        for i in range(first, last + 1):
            low, high = (i - MARGIN) / n, (i + 1 + MARGIN) / n
            if min(values) >= low and max(values) <= high:
                yield i, [piece]
            elif polygon:
                ring = clip_ring(piece, axis, low, high)
                yield i, [ring] if ring else []
            else:
                yield i, clip_line(piece, axis, low, high)

    for x, columns in slices(shape, 0):
        for column in columns:
            for y, pieces in slices(column, 1):
                for piece in pieces:
                    points = []
                    for px, py in piece:
                        q = (round((px * n - x) * EXTENT), round((py * n - y) * EXTENT))
                        if not points or points[-1] != q:
                            points.append(q)
                    if len(points) >= (3 if polygon else 2):
                        tiles[level, x, y][layer].append(points)


def varint(out, value):
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)


def signed(out, value):
    varint(out, value << 1 if value >= 0 else (-value << 1) - 1)


def text(out, value):
    raw = value.encode()
    varint(out, len(raw))
    out += raw


def deflate(data):
    packer = zlib.compressobj(9, zlib.DEFLATED, -15)
    return packer.compress(bytes(data)) + packer.flush()


def encode_tile(layers):
    out = bytearray()
    for layer in sorted(layers):
        out.append(layer)
        varint(out, len(layers[layer]))
        for points in layers[layer]:
            varint(out, len(points))
            x = y = 0
            for px, py in points:
                signed(out, px - x)
                signed(out, py - y)
                x, y = px, py
    return deflate(out)


def shapes(source, name, chosen=lambda properties: True):
    with open(f"{source}/{name}.geojson", encoding="utf-8") as file:
        for feature in json.load(file)["features"]:
            geometry = feature["geometry"]
            if not geometry or not chosen(feature["properties"]):
                continue
            kind, c = geometry["type"], geometry["coordinates"]
            lines = {"LineString": lambda: [c], "MultiLineString": lambda: c, "Polygon": lambda: c,
                     "MultiPolygon": lambda: [ring for polygon in c for ring in polygon]}[kind]()
            for line in lines:
                yield [project(p[0], p[1]) for p in line], feature["properties"]


def rank(properties):
    value = properties.get("scalerank", properties.get("SCALERANK"))
    return 99 if value is None else value


# Which layers appear at which level, by Natural Earth's own importance rank.
PLAN = (
    ("ne_10m_land", LAND, {0: 99, 3: 99, 6: 99}),
    ("ne_10m_minor_islands", LAND, {6: 99}),
    ("ne_10m_lakes", LAKE, {0: 1, 3: 4, 6: 99}),
    ("ne_10m_rivers_lake_centerlines", RIVER, {3: 4, 6: 9}),
    ("ne_10m_roads", ROAD, {6: 7}),
    ("ne_10m_admin_0_boundary_lines_land", BORDER, {0: 99, 3: 99, 6: 99}),
    ("ne_10m_admin_1_states_provinces_lines", REGION, {6: 7}),
)


def read_layer(source, name, layer, levels):
    tiles = defaultdict(lambda: defaultdict(list))
    polygon = layer in POLYGONS
    for shape, properties in shapes(source, name, lambda p: p.get("featurecla") != "Ferry"):
        for level, most in levels.items():
            if layer != LAND and rank(properties) > most:
                continue
            # Half a pixel at the largest zoom the level is shown at.
            tolerance = 0.5 / 256 / (1 << level) / (4 if level < 6 else 8)
            line = simplify(shape, tolerance)
            if polygon:
                xs, ys = [p[0] for p in line], [p[1] for p in line]
                if len(line) < 4 or max(max(xs) - min(xs), max(ys) - min(ys)) < 2 * tolerance:
                    continue
            cut(line, polygon, level, tiles, layer)
    return {key: dict(layers) for key, layers in tiles.items()}


def geometry(source):
    tiles = defaultdict(lambda: defaultdict(list))
    for row in PLAN:
        for key, layers in read_layer(source, *row).items():
            for layer, found in layers.items():
                tiles[key][layer] += found
    return tiles


def russian_names(source, wanted):
    """The best Russian name for every wanted id; slang and outdated names only if there is nothing else."""
    best = {}
    with zipfile.ZipFile(f"{source}/alternateNamesV2.zip") as archive:
        with archive.open("alternateNamesV2.txt") as file:
            for raw in file:
                if b"\tru\t" not in raw:
                    continue
                row = raw.decode("utf-8").rstrip("\r\n").split("\t") + [""] * 6
                # Some of the names marked as Russian are transliterations.
                if row[2] != "ru" or int(row[1]) not in wanted or not re.search("[А-Яа-яЁё]", row[3]):
                    continue
                score = (row[7] != "1", row[4] == "1", row[6] != "1", row[5] != "1")
                if row[1] not in best or score > best[row[1]][0]:
                    best[row[1]] = (score, row[3])
    return {int(key): name for key, (_, name) in best.items()}


def places(source):
    cities = []
    with zipfile.ZipFile(f"{source}/cities1000.zip") as archive:
        for raw in io.TextIOWrapper(archive.open("cities1000.txt"), "utf-8"):
            row = raw.rstrip("\n").split("\t")
            # PPLX is a part of a city, PPLH and PPLQ no longer exist.
            if row[7] not in ("PPLX", "PPLH", "PPLQ", "PPLW"):
                cities.append((int(row[14] or 0), int(row[0]), row[1], float(row[4]), float(row[5]), row[8]))
    countries = {}
    with open(f"{source}/countryInfo.txt", encoding="utf-8") as file:
        for line in file:
            row = line.rstrip("\n").split("\t")
            if not line.startswith("#") and len(row) > 16 and row[16]:
                countries[row[0]] = (int(row[16]), row[4])
    names = russian_names(source, {c[1] for c in cities} | {c[0] for c in countries.values()})
    codes = sorted(countries)
    label = {}
    with open(f"{source}/ne_50m_admin_0_countries.geojson", encoding="utf-8") as file:
        for feature in json.load(file)["features"]:
            p = feature["properties"]
            code = p["ISO_A2_EH"] if p["ISO_A2_EH"] != "-99" else p["ISO_A2"]
            if code not in label:
                label[code] = (p["LABEL_X"], p["LABEL_Y"], p["MIN_LABEL"], p.get("NAME_RU"))

    def position(out, lon, lat):
        x, y = project(lon, lat)
        out += struct.pack("<II", int(x * 0xFFFFFFFF), int(y * 0xFFFFFFFF))

    second = bytearray()
    varint(second, len(codes))
    for code in codes:
        x, y, zoom, natural = label.get(code, (0, 0, 99, None))
        text(second, natural or names.get(countries[code][0]) or countries[code][1])
        position(second, x, y)
        second.append(min(int(zoom * 10), 255))
    first = bytearray()
    cities.sort(key=lambda c: (-c[0], c[1]))
    varint(first, len(cities))
    for population, key, name, lat, lon, code in cities:
        russian = names.get(key)
        text(first, russian or name)
        text(first, name if russian and russian != name else "")
        position(first, lon, lat)
        varint(first, population)
        first.append(codes.index(code) if code in countries else 255)
    print(len(cities), "cities,", sum(c[1] in names for c in cities), "with a Russian name", file=sys.stderr)
    return deflate(first), deflate(second)


def main():
    source, target = sys.argv[1:]
    tiles = geometry(source)
    cities, countries = places(source)
    blobs = [(key, encode_tile(layers)) for key, layers in sorted(tiles.items())]
    blobs += [((255, 0, 0), cities), ((255, 1, 0), countries)]
    index, offset = bytearray(), 0
    for (level, x, y), blob in blobs:
        index += struct.pack("<BHHII", level, x, y, offset, len(blob))
        offset += len(blob)
    with open(target, "wb") as file:
        file.write(b"RMAP1" + struct.pack("<I", len(blobs)) + index)
        for _, blob in blobs:
            file.write(blob)
    for level in LEVELS + (255,):
        print(level, sum(len(b) for k, b in blobs if k[0] == level), file=sys.stderr)


if __name__ == "__main__":
    main()
