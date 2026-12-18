import argparse
import gzip
import io
import json
import math
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

import numpy as np
import shapefile
from PIL import Image, ImageDraw
from shapely.geometry import LineString, Polygon, shape
from shapely.ops import polygonize, unary_union

from map_geometry import SUPERSAMPLE, H, Laea, Ring, View, W, main_ring, polygons

ASSETS = Path("app/src/main/assets")
MAPS_DIR = ASSETS / "maps"
FLAGS_SEED = ASSETS / "seed_flags.json"
COUNTRY_SEED = ASSETS / "seed_maps.json"
DEPT_SEED = ASSETS / "seed_dept_maps.json"
REGION_SEED = ASSETS / "seed_region_maps.json"
ARRONDISSEMENT_SEED = ASSETS / "seed_arrondissement_maps.json"
STATE_SEED = ASSETS / "seed_state_maps.json"
DATA = Path("data/maps")
SHEET_PATH = Path("mockups/maps_sheet.png")
SOURCES = {
    "ne_10m_admin_0_map_units.zip": "https://naciscdn.org/naturalearth/10m/cultural/ne_10m_admin_0_map_units.zip",
    "ne_50m_lakes.zip": "https://naciscdn.org/naturalearth/50m/physical/ne_50m_lakes.zip",
    "ne_10m_rivers_lake_centerlines.zip": "https://naciscdn.org/naturalearth/10m/physical/ne_10m_rivers_lake_centerlines.zip",
    "ne_10m_geography_marine_polys.zip": "https://naciscdn.org/naturalearth/10m/physical/ne_10m_geography_marine_polys.zip",
    "ne_10m_populated_places.zip": "https://naciscdn.org/naturalearth/10m/cultural/ne_10m_populated_places.zip",
    "communes.json": "https://geo.api.gouv.fr/communes?fields=nom,code,codeDepartement,population,centre&format=json",
    "ne_50m_admin_1_states_provinces_lakes.zip": "https://naciscdn.org/naturalearth/50m/cultural/ne_50m_admin_1_states_provinces_lakes.zip",
    "departements.geojson": "https://raw.githubusercontent.com/gregoiredavid/france-geojson/master/departements-avec-outre-mer.geojson",
    "regions.geojson": "https://raw.githubusercontent.com/gregoiredavid/france-geojson/master/regions-avec-outre-mer.geojson",
    "arrondissements.geojson": "https://opendata.paris.fr/api/explore/v2.1/catalog/datasets/arrondissements/exports/geojson",
    "paris_water.json": "https://overpass-api.de/api/interpreter?data="
    + urllib.parse.quote(
        '[out:json][timeout:60];(way["natural"="water"]["water"="river"](48.65,2.05,49.05,2.68);'
        'relation["natural"="water"]["water"="river"](48.65,2.05,49.05,2.68););out geom;'
    ),
}

SEA = (214, 230, 240)
LAND = (228, 224, 214)
BORDER = (130, 124, 114)
TARGET = (214, 64, 46)
TARGET_EDGE = (150, 36, 24)
INSET_EDGE = (110, 110, 110)
SUBURBS = (244, 242, 237)
PARIS_BORDER = (176, 169, 156)
PARIS_EDGE = (120, 113, 102)
RIVER = (140, 188, 222)
# The fixed map a place is shown on, (lat, lon, width in km): the first holding all of it, so every
# country of a continent sits on the same page of the atlas.
FRAMES = (
    (17, -74, 4600),  # Caribbean
    (18, 80, 5000),  # South Asia
    (54, 8, 5000),  # Europe
    (34, 52, 6000),  # Middle East
    (22, 110, 8400),  # East Asia
    (-22, -60, 8800),  # South America
    (50, -98, 9000),  # North America
    (0, 18, 10000),  # Africa
    (-20, 75, 8000),  # Indian Ocean
    (-42, -45, 8000),  # South Atlantic
    (-10, -178, 12000),  # Pacific
)
# A place whose middle lies farther than this share of the page from its center gets the page
# shifted onto it, at the same scale.
CENTER_SLACK = 0.3
# A place no page holds gets its own map, its extent filling this share of it, never narrower.
MAX_FILL = 0.7
OWN_FRAME_MIN_KM = 3000
# A target at least this many pixels across reads on the page, a smaller one gets a lens.
READS_PX = 90
LENS = 280
# The lens never spans less, so it holds a coast or a border and not a lone blob.
LENS_MIN_KM = 220
LENS_FILL = 0.55
# Pieces this close to a kept one belong to the same archipelago, farther ones are other territories.
ARCHIPELAGO_GAP_KM = 1600
ARCHIPELAGO_MAX_ISLAND_KM = 300
# Pixels across under which a target gets a circle around it, a Paris department the zoom inset.
TINY_PX = 16
PARIS_INSET_PX = 22
# The radius of the dot on an island too small to draw, kept near the island's true size.
SPECK = 2.5
CITY_DOT = 4.5
LENS_CITY_DOT = 4
PARIS_INSET_CITY_DOT = 4
# The span of the lens around a world city, wide enough to hold a coast or a river bend.
CITY_LENS_KM = 700
# The rivers drawn in it, Natural Earth's scalerank up to this.
RIVER_RANK = 8

# Map units not drawn as anyone's: disputed spots, bases, reefs. They stay plain land.
PLAIN_UNITS = {
    "KAS",
    "ESB",
    "WSB",
    "USG",
    "BRI",
    "SPI",
    "BRT",
    "PGA",
    "BJN",
    "SER",
    "SCR",
    "CNM",
    "PFA",
    "CLP",
    "CSI",
    "ATC",
}
# Map units counted with the country that claims them.
UNIT_CODES = {"CYN": "cy", "SOL": "so", "KNX": "kr", "KNZ": "kp", "SYU": "sy"}
NAMES = {"af": "Afghanistan", "bq": "Pays-Bas caribéens"}
SKIPPED_FLAGS = {"af-taliban"}
OVERSEAS_DEPTS = {"971": "gp", "972": "mq", "973": "gf", "974": "re", "976": "yt"}
OVERSEAS_REGIONS = {"01": "gp", "02": "mq", "03": "gf", "04": "re", "06": "yt"}
US_DC = "us-dc"
# Too far from the other states to share their map: shown on their atlas page, like a country.
OWN_MAP_STATES = {"us-ak", "us-hi"}
PARIS = (2.35, 48.86)
PARIS_HEIGHT = 540


def fetch(url, attempts=3):
    request = urllib.request.Request(url, headers={"User-Agent": "cognitools-maps"})
    for attempt in range(attempts):
        try:
            with urllib.request.urlopen(request) as response:
                body = response.read()
            break
        except urllib.error.HTTPError as e:
            # Overpass answers 502 and 504 when busy, and a retry a little later usually goes through.
            if e.code not in (429, 502, 503, 504) or attempt == attempts - 1:
                raise
            print(f"HTTP {e.code}, retrying in {10 * (attempt + 1)} s", flush=True)
            time.sleep(10 * (attempt + 1))
    # Paris open data gzips its export even to a client that never asked for it.
    return gzip.decompress(body) if body[:2] == b"\x1f\x8b" else body


def source(name):
    path = DATA / name
    if not path.exists():
        DATA.mkdir(parents=True, exist_ok=True)
        print(f"downloading {name}", flush=True)
        body = fetch(SOURCES[name])
        # Overpass answers a failed query with a 200 and an HTML page, which must not be cached as data.
        if name.endswith((".json", ".geojson")) and body.lstrip()[:1] not in (b"{", b"["):
            raise RuntimeError(f"{name}: not JSON, the server said: {body[:300]!r}")
        path.write_bytes(body)
    return path


def read_shapes(name):
    archive = zipfile.ZipFile(source(name))
    stem = name.removesuffix(".zip")
    reader = shapefile.Reader(
        shp=io.BytesIO(archive.read(f"{stem}.shp")),
        dbf=io.BytesIO(archive.read(f"{stem}.dbf")),
        shx=io.BytesIO(archive.read(f"{stem}.shx")),
        encoding="utf-8",
    )
    return [
        (rec.as_dict(), shape(shp.__geo_interface__))
        for rec, shp in zip(reader.records(), reader.shapes(), strict=True)
    ]


def unit_code(rec):
    unit = rec["GU_A3"]
    if unit in PLAIN_UNITS:
        return None
    if unit in UNIT_CODES:
        return UNIT_CODES[unit]
    if rec["ADM0_A3"] == "UMI":
        return "um"
    code = rec["ISO_A2_EH"]
    return None if code == "-99" else code.lower()


def load_world():
    """{code: [(exterior, holes)]} with every map unit of a country merged, plain land under None keys."""
    grouped, plain = {}, []
    for rec, geom in read_shapes("ne_10m_admin_0_map_units.zip"):
        code = unit_code(rec)
        if code is None:
            plain.append(geom)
        else:
            grouped.setdefault(code, []).append(geom)
    world = {}
    for code, geoms in grouped.items():
        geom = geoms[0] if len(geoms) == 1 else unary_union([g.buffer(0) for g in geoms])
        world[code] = polygons(geom)
    world[None] = [p for g in plain for p in polygons(g)]
    return world


def load_lakes():
    return [
        Ring(p.exterior.coords) for _, g in read_shapes("ne_50m_lakes.zip") for p in getattr(g, "geoms", [g])
    ]


def load_rivers():
    return [
        Ring(line.coords)
        for rec, g in read_shapes("ne_10m_rivers_lake_centerlines.zip")
        if rec["scalerank"] <= RIVER_RANK
        for line in getattr(g, "geoms", [g])
        if len(line.coords) > 1
    ]


def load_french(name):
    """{code: (name, polygons)} of the departments or regions file."""
    data = json.loads(source(name).read_text())
    return {
        f["properties"]["code"]: (f["properties"]["nom"], polygons(shape(f["geometry"])))
        for f in data["features"]
    }


def load_states():
    """{code: (name, polygons)} of the US states and DC, coded as flagcdn does (us-ca)."""
    return {
        f"us-{rec['postal'].lower()}": (rec["name_fr"], polygons(geom))
        for rec, geom in read_shapes("ne_50m_admin_1_states_provinces_lakes.zip")
        if rec["iso_a2"] == "US"
    }


def load_arrondissements():
    """{number: polygons} of the Paris arrondissements, and the polygons of Paris as a whole."""
    data = json.loads(source("arrondissements.geojson").read_text())
    shapes = {f["properties"]["c_ar"]: shape(f["geometry"]) for f in data["features"]}
    # The buffer closes the slivers between neighbours, which would draw as an inner edge.
    whole = unary_union([s.buffer(1e-5) for s in shapes.values()])
    return {n: polygons(s) for n, s in shapes.items()}, polygons(whole)


def load_paris_water():
    """The polygons of the rivers around Paris, from OpenStreetMap's ways and multipolygons."""
    shapes = []
    for element in json.loads(source("paris_water.json").read_text())["elements"]:
        if element["type"] == "way":
            coords = [(p["lon"], p["lat"]) for p in element["geometry"]]
            if len(coords) > 3 and coords[0] == coords[-1]:
                shapes.append(Polygon(coords).buffer(0))
            continue
        rings = {"outer": [], "inner": []}
        for member in element["members"]:
            if member["type"] == "way" and member.get("role") in rings and "geometry" in member:
                rings[member["role"]].append(LineString([(p["lon"], p["lat"]) for p in member["geometry"]]))
        outer = unary_union(list(polygonize(rings["outer"])))
        shapes.append(outer.difference(unary_union(list(polygonize(rings["inner"])))))
    # Shrunk then grown back, which drops the canals: thin stray lines at this scale.
    water = polygons(unary_union(shapes).buffer(-2e-4).buffer(2e-4))
    return [(ext, holes) for ext, holes in water if ext.area > 2e-6]


def outline(draw, ring, pts, color, width):
    """The ring's edge, minus the seams Natural Earth cuts along the antimeridian and the pole."""
    lon, lat = ring.lonlat[:, 0], ring.lonlat[:, 1]
    seam = (np.abs(lon) > 179.99) | (lat < -89.99)
    cut = seam[:-1] & seam[1:]
    start = 0
    for i in list(np.nonzero(cut)[0]) + [len(pts) - 1]:
        if i - start >= 1:
            draw.line(pts[start : i + 1].ravel().tolist(), fill=color, width=width, joint="curve")
        start = i + 1


def draw_map(view, target, world, lakes, layers=(), border=2 * SUPERSAMPLE, borders=True):
    """
    The view supersampled, every land gray, [target] red. Without [borders], only the coasts are
    drawn: the land is filled again over the edges, which leaves their sea side alone.
    """
    img = Image.new("RGB", (view.w * SUPERSAMPLE, view.h * SUPERSAMPLE), SEA)
    draw = ImageDraw.Draw(img)
    edges = []
    fills = []
    for features in [world, *layers]:
        for polys in features.values():
            for ext, holes in polys:
                if not view.shows(ext):
                    continue
                pts = view.px(ext)
                if not view.on_canvas(pts):
                    continue
                fills.append(pts)
                edges.append((ext, pts))
                edges += [(h, view.px(h)) for h in holes if view.shows(h)]
    lake_pts = [view.px(lake) for lake in lakes if view.shows(lake)]
    lake_pts = [pts for pts in lake_pts if view.on_canvas(pts)]
    for pts in fills:
        draw.polygon(pts.ravel().tolist(), fill=LAND)
    for pts in lake_pts:
        draw.polygon(pts.ravel().tolist(), fill=SEA)
    for ring, pts in edges:
        outline(draw, ring, pts, BORDER, border if borders else 2 * border)
    if not borders:
        for pts in fills:
            draw.polygon(pts.ravel().tolist(), fill=LAND)
        for pts in lake_pts:
            draw.polygon(pts.ravel().tolist(), fill=SEA)

    mask = Image.new("L", img.size, 0)
    mask_draw = ImageDraw.Draw(mask)
    target_edges = []
    for ext, holes in target:
        if not view.shows(ext):
            continue
        pts = view.px(ext)
        mask_draw.polygon(pts.ravel().tolist(), fill=255)
        target_edges.append((ext, pts))
        for hole in holes:
            mask_draw.polygon(view.px(hole).ravel().tolist(), fill=0)
    for pts in lake_pts:
        mask_draw.polygon(pts.ravel().tolist(), fill=0)
    img.paste(TARGET, (0, 0, *img.size), mask)
    for ring, pts in target_edges:
        outline(draw, ring, pts, TARGET_EDGE, SUPERSAMPLE)
    return img


def target_pts(target, proj):
    """The km points of the target's biggest piece and the pieces near it, far territories left out."""
    main_pts = proj.forward(main_ring(target).lonlat)
    origin = main_pts.mean(0)
    span = 2 * np.hypot(*(main_pts - origin).T).max()
    reach = max(800.0, span)
    pts = [proj.forward(ext.lonlat) for ext, _ in target]
    centers = np.array([p.mean(0) for p in pts])
    kept = np.hypot(*(centers - origin).T) <= reach
    # An archipelago chains on island by island, so Kiribati keeps its three groups. A country with
    # a mainland does not, or Portugal would drag the Azores onto its page.
    while span < ARCHIPELAGO_MAX_ISLAND_KM:
        gaps = np.hypot(*(centers[:, None] - centers[kept][None]).transpose(2, 0, 1)).min(1)
        grown = kept | (gaps <= ARCHIPELAGO_GAP_KM)
        if (grown == kept).all():
            break
        kept = grown
    return np.concatenate([p for p, keep in zip(pts, kept, strict=True) if keep])


def box_km(pts):
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    return x0, y0, x1, y1


def box_px(view, pts):
    px = view.km_to_px(pts) / SUPERSAMPLE
    return (*px.min(0), *px.max(0))


def page_frame(target):
    """The first page of the atlas holding the target, and whether its main piece is too far off center."""
    for frame in FRAMES:
        lat, lon, width = frame
        proj = Laea(lat, lon)
        if np.abs(target_pts(target, proj)).max() <= width * 0.47:
            x0, y0, x1, y1 = box_km(proj.forward(main_ring(target).lonlat))
            return frame, math.hypot((x0 + x1) / 2, (y0 + y1) / 2) > CENTER_SLACK * width
    return None, False


def centered_view(target, s):
    """
    The map at [s] km per pixel centered on the target's main piece, or on all of it when its far
    islands would then fall off the edge.
    """
    proj = Laea(*main_ring(target).latlon())
    pts = target_pts(target, proj)
    for x0, y0, x1, y1 in (box_km(proj.forward(main_ring(target).lonlat)), box_km(pts)):
        cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
        if (np.abs(pts - (cx, cy)) <= (0.47 * W * s, 0.47 * H * s)).all():
            break
    return View(proj, cx, cy, s)


def page_view(target):
    """The target's page of the atlas, shifted onto it when it sits near an edge, else a map of its own."""
    frame, off_center = page_frame(target)
    if frame is None:
        proj = Laea(*main_ring(target).latlon())
        x0, y0, x1, y1 = box_km(target_pts(target, proj))
        return centered_view(
            target, max((x1 - x0) / (MAX_FILL * W), (y1 - y0) / (MAX_FILL * H), OWN_FRAME_MIN_KM / W)
        )
    lat, lon, width = frame
    return centered_view(target, width / W) if off_center else View(Laea(lat, lon), 0, 0, width / W)


def lens_spot(img, center, radius):
    """Where the lens hides the least land, clear of the target, out of the score badge's corner."""
    land = np.any(np.abs(np.asarray(img).astype(int) - SEA) > 6, axis=2)
    pad = 14
    near, mid, far = LENS // 2 + pad, W // 2, W - LENS // 2 - pad
    yy, xx = np.ogrid[0:H, 0:W]
    best = None
    for x, y in ((near, near), (near, far), (far, far), (mid, far), (near, mid), (far, mid), (mid, near)):
        gap = math.hypot(x - center[0], y - center[1]) - LENS / 2 - radius
        covered = (xx - x) ** 2 + (yy - y) ** 2 <= (LENS / 2) ** 2
        # The leaders cross the map, so the nearer of two equal spots wins.
        score = land[covered].mean() + gap / W * 0.25 + (100 if gap < 40 else 0)
        if best is None or score < best[0]:
            best = (score, x, y)
    return best[1], best[2]


def draw_leaders(draw, a, ra, b, rb):
    """The two outer tangents between the circles around [a] and [b]."""
    base = math.atan2(b[1] - a[1], b[0] - a[0])
    offset = math.acos(max(-1, min(1, (ra - rb) / math.dist(a, b))))
    for sign in (1, -1):
        t = base + sign * offset
        cos, sin = math.cos(t), math.sin(t)
        draw.line(
            (a[0] + ra * cos, a[1] + ra * sin, b[0] + rb * cos, b[1] + rb * sin),
            fill=TARGET_EDGE,
            width=SUPERSAMPLE,
        )


def lens_view(target):
    proj = Laea(*main_ring(target).latlon())
    box = box_km(target_pts(target, proj))
    x0, y0, x1, y1 = box
    span = max(max(x1 - x0, y1 - y0) / LENS_FILL, LENS_MIN_KM)
    return View(proj, (x0 + x1) / 2, (y0 + y1) / 2, span / LENS, LENS, LENS), box


def lens_shows_shape(target, view):
    """False for an atoll chain, which the lens would only draw as the same dots spread apart."""
    shown = [view.px(ext) / SUPERSAMPLE for ext, _ in target if view.shows(ext)]
    return len(shown) == 1 or any((pts.max(0) - pts.min(0)).max() >= 6 for pts in shown)


def render_lens(target, data, view, box, point=None):
    red = [] if point is not None else target
    img = draw_map(view, red, data["world"], data["lakes"]).resize((LENS, LENS), Image.LANCZOS)
    if point is not None:
        city_dot(img, view, point, LENS_CITY_DOT)
        return img
    dot_specks(img, view, target)
    ring_circle(img, view, box)
    return img


def disc_mask(diameter):
    mask = Image.new("L", (diameter * SUPERSAMPLE, diameter * SUPERSAMPLE), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, diameter * SUPERSAMPLE - 1, diameter * SUPERSAMPLE - 1), fill=255)
    return mask.resize((diameter, diameter), Image.LANCZOS)


def ring_circle(img, view, box):
    x0, y0, x1, y1 = box
    size = max(x1 - x0, y1 - y0) / view.s
    if size >= TINY_PX:
        return
    cx, cy = view.km_to_px(np.array([[(x0 + x1) / 2, (y0 + y1) / 2]]))[0] / SUPERSAMPLE
    r = size / 2 + 14
    ImageDraw.Draw(img).ellipse((cx - r, cy - r, cx + r, cy + r), outline=TARGET_EDGE, width=3)


def dot_specks(img, view, target):
    """A dot on every island of the target too small to see, so an archipelago shows up."""
    draw = ImageDraw.Draw(img)
    shown = [view.px(ext) / SUPERSAMPLE for ext, _ in target if view.shows(ext)]
    shown = [pts for pts in shown if view.on_canvas(pts * SUPERSAMPLE)]
    big = [(pts.min(0) - 20, pts.max(0) + 20) for pts in shown if (pts.max(0) - pts.min(0)).max() >= 6]
    for pts in shown:
        if (pts.max(0) - pts.min(0)).max() >= 6:
            continue
        x, y = pts.mean(0)
        if any(lo[0] <= x <= hi[0] and lo[1] <= y <= hi[1] for lo, hi in big):
            continue
        draw.ellipse((x - SPECK, y - SPECK, x + SPECK, y + SPECK), fill=TARGET, outline=TARGET_EDGE)


def city_dot(img, view, lonlat, radius=CITY_DOT):
    """A red dot on the city at (lon, lat)."""
    ((x, y),) = view.km_to_px(view.proj.forward(np.array([lonlat]))) / SUPERSAMPLE
    ImageDraw.Draw(img).ellipse(
        (x - radius, y - radius, x + radius, y + radius), fill=TARGET, outline=TARGET_EDGE, width=1
    )


def render_country(target, data, point=None):
    """
    The target on its page of the atlas, with a lens on it when it is too small to read there. With a
    [point], the target stays plain land and a city dot marks the point instead.
    """
    red = [] if point is not None else target
    view = page_view(target)
    big = draw_map(view, red, data["world"], data["lakes"], border=SUPERSAMPLE)
    img = big.resize((W, H), Image.LANCZOS)
    x0, y0, x1, y1 = box_px(view, target_pts(target, view.proj))
    size = max(x1 - x0, y1 - y0)
    lens, lens_box = lens_view(target)
    if size >= READS_PX or (point is None and not lens_shows_shape(target, lens)):
        if point is None:
            dot_specks(img, view, target)
        else:
            city_dot(img, view, point)
        return img

    center = ((x0 + x1) / 2, (y0 + y1) / 2)
    return attach_lens(
        big,
        center,
        size / 2 + 11,
        render_lens(target, data, lens, lens_box, point),
        (lambda img: dot_specks(img, view, target)) if point is None else None,
    )


def attach_lens(big, center, radius, lens_img, mark=None):
    """
    The supersampled map [big] scaled down with [lens_img] in a free corner, a circle of [radius]
    around [center] and leaders joining the two. [mark] draws on the scaled map before the lens goes on.
    """
    x, y = lens_spot(big.resize((W, H), Image.LANCZOS), center, radius)
    draw = ImageDraw.Draw(big)
    scaled = (center[0] * SUPERSAMPLE, center[1] * SUPERSAMPLE)
    draw_leaders(
        draw, scaled, radius * SUPERSAMPLE, (x * SUPERSAMPLE, y * SUPERSAMPLE), LENS / 2 * SUPERSAMPLE
    )
    rx0, ry0 = scaled[0] - radius * SUPERSAMPLE, scaled[1] - radius * SUPERSAMPLE
    draw.ellipse(
        (rx0, ry0, rx0 + 2 * radius * SUPERSAMPLE, ry0 + 2 * radius * SUPERSAMPLE),
        outline=TARGET_EDGE,
        width=SUPERSAMPLE,
    )
    img = big.resize((W, H), Image.LANCZOS)
    if mark is not None:
        mark(img)

    left, top = x - LENS // 2, y - LENS // 2
    edge = 5
    img.paste(
        (255, 255, 255),
        (left - edge, top - edge, left + LENS + edge, top + LENS + edge),
        disc_mask(LENS + 2 * edge),
    )
    img.paste(lens_img, (left, top), disc_mask(LENS))
    return img


def draw_rivers(img, view, rivers):
    draw = ImageDraw.Draw(img)
    for ring in rivers:
        if view.shows(ring):
            draw.line(view.px(ring).ravel().tolist(), fill=RIVER, width=2 * SUPERSAMPLE, joint="curve")


def render_city(target, data, point, borders=True):
    """
    The city's dot on the country's page, with a lens on the land around it, its rivers and coasts,
    since a dot alone on a continent is hard to place.
    """
    view = page_view(target)
    big = draw_map(view, [], data["world"], data["lakes"], border=SUPERSAMPLE, borders=borders)
    proj = Laea(point[1], point[0])
    lens = View(proj, 0, 0, CITY_LENS_KM / LENS, LENS, LENS)
    zoom = draw_map(lens, [], data["world"], data["lakes"], borders=borders)
    draw_rivers(zoom, lens, data["rivers"])
    zoom = zoom.resize((LENS, LENS), Image.LANCZOS)
    city_dot(zoom, lens, point, LENS_CITY_DOT)
    ((x, y),) = view.km_to_px(view.proj.forward(np.array([point]))) / SUPERSAMPLE
    radius = max(CITY_LENS_KM / 2 / view.s, 14)
    return attach_lens(big, (x, y), radius, zoom, lambda img: city_dot(img, view, point, CITY_DOT * 0.6))


def metro_view(depts):
    proj = Laea(46.6, 2.45)
    pts = np.concatenate(
        [proj.forward(ext.lonlat) for code, (_, polys) in depts.items() if len(code) == 2 for ext, _ in polys]
    )
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    s = max((x1 - x0) / (0.96 * W), (y1 - y0) / (0.96 * H))
    return View(proj, (x0 + x1) / 2, (y0 + y1) / 2, s)


def mainland_states(states):
    return {code: polys for code, (_, polys) in states.items() if code not in OWN_MAP_STATES}


def mainland_view(states):
    proj = Laea(39, -96)
    pts = np.concatenate(
        [proj.forward(ext.lonlat) for polys in mainland_states(states).values() for ext, _ in polys]
    )
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    s = max((x1 - x0) / (0.96 * W), (y1 - y0) / (0.96 * H))
    return View(proj, (x0 + x1) / 2, (y0 + y1) / 2, s)


def render_state(code, data):
    """A state on the map of the 48 mainland states, Alaska and Hawaii on their atlas page."""
    target = data["states"][code][1]
    if code in OWN_MAP_STATES:
        return render_country(target, data)
    view = mainland_view(data["states"])
    layer = mainland_states(data["states"])
    img = draw_map(view, target, data["world"], data["lakes"], [layer]).resize((W, H), Image.LANCZOS)
    ring_circle(img, view, box_km(target_pts(target, view.proj)))
    return img


def paris_view(outline_polys):
    """Paris large enough to read its arrondissements, the departments around it cut by the frame."""
    proj = Laea(PARIS[1], PARIS[0])
    pts = np.concatenate([proj.forward(ext.lonlat) for ext, _ in outline_polys])
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    s = (x1 - x0) / (0.76 * W)
    return View(proj, (x0 + x1) / 2, (y0 + y1) / 2, s, W, PARIS_HEIGHT)


def fill(draw, view, polys, color):
    for ext, _ in polys:
        draw.polygon(view.px(ext).ravel().tolist(), fill=color)


def render_arrondissement(number, data):
    """An arrondissement on the map of Paris, the river over everything so it cuts the shapes."""
    features, paris = data["arrondissements"], data["paris"]
    target = features[number]
    view = paris_view(paris)
    img = Image.new("RGB", (view.w * SUPERSAMPLE, view.h * SUPERSAMPLE), SUBURBS)
    draw = ImageDraw.Draw(img)
    for code, (_, polys) in data["depts"].items():
        if code not in OVERSEAS_DEPTS:
            for ext, _ in polys:
                outline(draw, ext, view.px(ext), PARIS_BORDER, 5)
    fill(draw, view, paris, LAND)
    # No line between the other arrondissements, which could be counted from the edge.
    fill(draw, view, target, TARGET)
    for ext, _ in paris:
        outline(draw, ext, view.px(ext), PARIS_EDGE, 10)
    for ext, _ in target:
        outline(draw, ext, view.px(ext), TARGET_EDGE, 7)
    water = Image.new("L", img.size, 0)
    water_draw = ImageDraw.Draw(water)
    for ext, holes in data["paris_water"]:
        water_draw.polygon(view.px(ext).ravel().tolist(), fill=255)
        for hole in holes:
            water_draw.polygon(view.px(hole).ravel().tolist(), fill=0)
    img.paste(RIVER, (0, 0, *img.size), water)
    return img.resize((view.w, view.h), Image.LANCZOS)


def render_french(code, features, overseas, data):
    """A department or region on the map of metropolitan France, an overseas one on its own map."""
    if code in overseas:
        return render_country(data["world"][overseas[code]], data)
    target = features[code][1]
    metro = {c: polys for c, (_, polys) in features.items() if c not in overseas}
    view = metro_view(data["depts"])
    img = draw_map(view, target, data["world"], data["lakes"], [metro]).resize((W, H), Image.LANCZOS)

    tx0, ty0, tx1, ty1 = box_px(view, target_pts(target, view.proj))
    if max(tx1 - tx0, ty1 - ty0) >= PARIS_INSET_PX or not near_paris(
        view, ((tx0 + tx1) / 2, (ty0 + ty1) / 2)
    ):
        return img
    return paris_inset(img, view, target, metro, data)


def near_paris(view, xy):
    ((px, py),) = view.km_to_px(view.proj.forward(np.array([PARIS]))) / SUPERSAMPLE
    return math.hypot(xy[0] - px, xy[1] - py) <= 50


def paris_inset(img, view, target, metro, data, point=None):
    """A zoom on Paris in the corner of the France map, with the city dot when given a [point]."""
    paris = view.proj.forward(np.array([PARIS]))[0]
    zoom = View(view.proj, paris[0], paris[1], 0.95, 170, 170)
    inset = draw_map(zoom, target, data["world"], data["lakes"], [metro]).resize(
        (zoom.w, zoom.h), Image.LANCZOS
    )
    if point is not None:
        city_dot(inset, zoom, point, PARIS_INSET_CITY_DOT)
    half = zoom.w * zoom.s / 2
    (ax, ay), (bx, by) = (
        view.km_to_px(np.array([[paris[0] - half, paris[1] + half], [paris[0] + half, paris[1] - half]]))
        / SUPERSAMPLE
    )
    draw = ImageDraw.Draw(img)
    draw.rectangle((ax, ay, bx, by), outline=INSET_EDGE, width=2)
    # Over the Bay of Biscay and Spain, the one corner no department reaches.
    x, y = 12, H - inset.height - 12
    draw.rectangle((x - 4, y - 4, x + inset.width + 3, y + inset.height + 3), fill=(255, 255, 255))
    img.paste(inset, (x, y))
    draw.rectangle((x - 1, y - 1, x + inset.width, y + inset.height), outline=INSET_EDGE, width=2)
    return img


def country_names():
    cards = json.loads(FLAGS_SEED.read_text())["cards"]
    names = {}
    for card in cards:
        code = card["id"].removeprefix("flag-")
        if code not in SKIPPED_FLAGS:
            names[code] = NAMES.get(code, card["definition"])
    return names


def load_data():
    world = load_world()
    print("world loaded", flush=True)
    arrondissements, paris = load_arrondissements()
    return {
        "world": world,
        "lakes": load_lakes(),
        "rivers": load_rivers(),
        "depts": load_french("departements.geojson"),
        "regions": load_french("regions.geojson"),
        "arrondissements": arrondissements,
        "paris": paris,
        "paris_water": load_paris_water(),
        "states": load_states(),
    }


def is_dept(code):
    return code[:1].isdigit()


def is_region(code):
    """A region is asked for as r plus its code (r53 for Bretagne), its code alone being a department's."""
    return code[:1] == "r" and code[1:].isdigit()


def is_arrondissement(code):
    """An arrondissement is asked for as a plus its number (a7 for the 7th)."""
    return code[:1] == "a" and code[1:].isdigit()


def is_state(code):
    """A US state is asked for in flagcdn's form (us-ca)."""
    return code.startswith("us-")


def arrondissement_name(number):
    return "1er" if number == 1 else f"{number}e"


def card_key(code):
    if is_region(code) or is_arrondissement(code):
        return code[1:]
    if is_state(code):
        return code[3:]
    return code.lower()


def render(code, data):
    if is_state(code):
        return render_state(code, data)
    if is_arrondissement(code):
        return render_arrondissement(int(code[1:]), data)
    if is_dept(code):
        return render_french(code, data["depts"], OVERSEAS_DEPTS, data)
    if is_region(code):
        return render_french(code[1:], data["regions"], OVERSEAS_REGIONS, data)
    return render_country(data["world"][code], data)


def image_name(code):
    if is_dept(code):
        return f"dep-{code.lower()}"
    if is_region(code):
        return f"reg-{code[1:]}"
    if is_arrondissement(code):
        return f"arr-{code[1:]}"
    if is_state(code):
        return f"state-{code[3:]}"
    return code


def encode(img):
    out = io.BytesIO()
    img.convert("RGB").save(out, "WEBP", quality=82, method=6)
    return out.getvalue()


def save(img, code):
    MAPS_DIR.mkdir(parents=True, exist_ok=True)
    (MAPS_DIR / f"{image_name(code)}.webp").write_bytes(encode(img))


def list_changed(data):
    """The cards whose fresh render differs from the shipped picture, the ids RESETS needs."""
    codes = [code for codes in list_codes(data) for code in codes]
    prefixes = (
        ("deptmap", is_dept),
        ("regionmap", is_region),
        ("arrmap", is_arrondissement),
        ("statemap", is_state),
    )
    changed = []
    for i, code in enumerate(codes, 1):
        shipped = MAPS_DIR / f"{image_name(code)}.webp"
        differs = not shipped.exists() or shipped.read_bytes() != encode(render(code, data))
        if differs:
            prefix = next((p for p, test in prefixes if test(code)), "map")
            changed.append(f"{prefix}-{card_key(code)}")
        print(f"{i}/{len(codes)} {code}{' changed' if differs else ''}", flush=True)
    print(" ".join(changed) or "nothing changed", flush=True)


def write_maps(codes, data):
    for i, code in enumerate(codes, 1):
        save(render(code, data), code)
        print(f"{i}/{len(codes)} {code}", flush=True)


def sheet(codes, data):
    cols = 3
    rows = math.ceil(len(codes) / cols)
    out = Image.new("RGB", (cols * (W + 20), rows * (H + 40)), "#888888")
    draw = ImageDraw.Draw(out)
    for i, code in enumerate(codes):
        x, y = (i % cols) * (W + 20) + 10, (i // cols) * (H + 40) + 10
        out.paste(render(code, data), (x, y))
        draw.text((x, y + H + 8), code, fill="black")
        print(f"{i + 1}/{len(codes)} {code}", flush=True)
    SHEET_PATH.parent.mkdir(exist_ok=True)
    out.save(SHEET_PATH)
    print(SHEET_PATH.resolve(), flush=True)


def list_pages(data):
    """
    Every country by the page it lands on, in capitals when it reads there without a lens, with a *
    when the page is shifted onto it.
    """
    pages = {}
    for code in country_names():
        target = data["world"].get(code)
        if target is None:
            continue
        view = page_view(target)
        x0, y0, x1, y1 = box_px(view, target_pts(target, view.proj))
        label = code.upper() if max(x1 - x0, y1 - y0) >= READS_PX else code
        frame, off_center = page_frame(target)
        key = f"{frame[0]},{frame[1]}" if frame else "own map"
        pages.setdefault(key, []).append(label + ("*" if off_center else ""))
    for key, codes in pages.items():
        print(f"{key}: {len(codes)}: {' '.join(codes)}", flush=True)


def card(prefix, list_id, code, name):
    return {
        "id": f"{prefix}-{card_key(code)}",
        "listId": list_id,
        "name": "",
        "definition": name,
        "image": f"asset:maps/{image_name(code)}.webp",
        "lastReview": 0,
        "randomSide": False,
    }


def write_seed(path, list_id, list_name, order, cards):
    bundle = {
        "version": 1,
        "lists": [{"id": list_id, "name": list_name, "order": order, "fixedSide": True}],
        "cards": cards,
    }
    path.write_text(json.dumps(bundle, ensure_ascii=False, indent=1) + "\n")


def list_codes(data):
    """The codes of every map list (countries, departments, regions, arrondissements, US states), in order."""
    names = country_names()
    missing = sorted(code for code in names if code not in data["world"])
    if missing:
        print(f"no shape for {', '.join(missing)}", flush=True)
    codes = [c for c in names if c in data["world"]]
    # An overseas place is asked once, in the first list holding it: Pays, then Départements.
    depts = sorted(c for c in data["depts"] if OVERSEAS_DEPTS.get(c) not in codes)
    regions = [
        f"r{c}"
        for c in sorted(data["regions"], key=lambda c: data["regions"][c][0])
        if c not in OVERSEAS_REGIONS
    ]
    arrondissements = [f"a{n}" for n in sorted(data["arrondissements"])]
    states = sorted((c for c in data["states"] if c != US_DC), key=lambda c: data["states"][c][0])
    return codes, depts, regions, arrondissements, states


def build_all(data):
    write_maps([code for codes in list_codes(data) for code in codes], data)
    write_seeds(data)


def write_seeds(data):
    names = country_names()
    codes, depts, regions, arrondissements, states = list_codes(data)
    country_cards = sorted(
        (card("map", "builtin-maps-v1", c, names[c]) for c in codes), key=lambda c: c["definition"]
    )
    dept_cards = [card("deptmap", "builtin-dept-maps-v1", c, data["depts"][c][0]) for c in depts]
    region_cards = [
        card("regionmap", "builtin-region-maps-v1", c, data["regions"][c[1:]][0]) for c in regions
    ]
    arrondissement_cards = [
        card("arrmap", "builtin-arrondissement-maps-v1", c, arrondissement_name(int(c[1:])))
        for c in arrondissements
    ]
    state_cards = [card("statemap", "builtin-state-maps-v1", c, data["states"][c][0]) for c in states]
    write_seed(COUNTRY_SEED, "builtin-maps-v1", "Pays (carte)", 4, country_cards)
    write_seed(DEPT_SEED, "builtin-dept-maps-v1", "Départements (carte)", 5, dept_cards)
    write_seed(REGION_SEED, "builtin-region-maps-v1", "Régions (carte)", 6, region_cards)
    write_seed(
        ARRONDISSEMENT_SEED,
        "builtin-arrondissement-maps-v1",
        "Arrondissements (carte)",
        7,
        arrondissement_cards,
    )
    write_seed(STATE_SEED, "builtin-state-maps-v1", "États-Unis (carte)", 8, state_cards)
    counts = (
        f"{len(country_cards)} countries, {len(dept_cards)} departments, "
        f"{len(region_cards)} regions, {len(arrondissement_cards)} arrondissements, "
        f"{len(state_cards)} states"
    )
    print(f"{counts} written", flush=True)


def main():
    parser = argparse.ArgumentParser(description="Build the map flashcards lists from Natural Earth.")
    parser.add_argument("--sheet", nargs="+", metavar="CODE", help="only render these maps side by side")
    parser.add_argument("--write", nargs="+", metavar="CODE", help="only write these maps' pictures")
    parser.add_argument("--pages", action="store_true", help="only list the page each country lands on")
    parser.add_argument("--seeds", action="store_true", help="only write the seed files")
    parser.add_argument(
        "--changed", action="store_true", help="only list the cards whose picture would change"
    )
    args = parser.parse_args()
    data = load_data()
    if args.pages:
        list_pages(data)
    elif args.changed:
        list_changed(data)
    elif args.seeds:
        write_seeds(data)
    elif args.sheet:
        sheet(args.sheet, data)
    elif args.write:
        write_maps(args.write, data)
    else:
        build_all(data)


if __name__ == "__main__":
    main()
