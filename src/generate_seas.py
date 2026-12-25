# Builds the Mers et océans (carte) list on top of generate_maps.py: each card a map with one ocean,
# sea, gulf or strait in blue, from Natural Earth's marine polygons.
import argparse
import json
import math
import re

import numpy as np
import shapely
from PIL import Image, ImageDraw, ImageFilter
from shapely.geometry import Polygon
from shapely.ops import unary_union

from generate_maps import (
    ASSETS,
    LENS,
    MAPS_DIR,
    SEA,
    SUPERSAMPLE,
    H,
    Laea,
    Ring,
    View,
    W,
    attach_lens,
    draw_map,
    encode,
    load_data,
    read_shapes,
)

SEED = ASSETS / "seed_sea_maps.json"
LIST_ID = "builtin-sea-maps-v1"
LIST_NAME = "Mers et océans (carte)"
ORDER = 17
SHEET_PATH = "mockups/seas_sheet.png"
# The oceans, merged from their northern and southern halves (and the Sargasso Sea, a hole in the
# Atlantic otherwise), each on a map of its own: (lat, lon, width in km).
OCEANS = {
    "atlantique": (
        "Océan Atlantique",
        ["North Atlantic Ocean", "South Atlantic Ocean", "Sargasso Sea"],
        (8, -32, 17000),
    ),
    "pacifique": ("Océan Pacifique", ["North Pacific Ocean", "South Pacific Ocean"], (2, -165, 22000)),
    "indien": ("Océan Indien", ["INDIAN OCEAN"], (-22, 78, 15000)),
    "arctique": ("Océan Arctique", ["Arctic Ocean"], (90, 0, 12000)),
    "austral": ("Océan Austral", ["SOUTHERN OCEAN"], (-90, 0, 12000)),
}
# Natural Earth cuts the Mediterranean into its smaller seas: its card shows them all.
MEDITERRANEAN = [
    "Mediterranean Sea",
    "Tyrrhenian Sea",
    "Adriatic Sea",
    "Ionian Sea",
    "Aegean Sea",
    "Balearic Sea",
    "Ligurian Sea",
    "Alboran Sea",
    "Sea of Crete",
    "Gulf of Sidra",
    "Gulf of Gabès",
    "Golfe du Lion",
]
SEA_RANK = 4
# How close, in degrees, two pieces of sea must come to count as joined.
TOUCH_DEG = 0.05
# Closed off from the oceans, so part of none.
LANDLOCKED = {"Caspian Sea", "Garabogaz Bay"}
SKIPPED_SEAS = {"Inner Seas", "Inner Sea", "Sargasso Sea", "Sea of Crete", "Ligurian Sea", "Alboran Sea"}
# The gulfs, bays and channels well known enough to ask beside the seas.
GULFS = [
    "Gulf of Mexico",
    "Persian Gulf",
    "Bay of Bengal",
    "Hudson Bay",
    "Baffin Bay",
    "Gulf of Guinea",
    "Bay of Biscay",
    "English Channel",
    "Gulf of Aden",
    "Gulf of Bothnia",
    "Gulf of Alaska",
    "Gulf of Thailand",
    "Mozambique Channel",
    "Gulf of Oman",
    "Golfo de California",
    "Gulf of Finland",
    "Gulf of Tonkin",
    "Gulf of Saint Lawrence",
    "Gulf of Carpentaria",
]
# The straits and passages asked beside them.
STRAITS = [
    "Strait of Malacca",
    "Taiwan Strait",
    "Korea Strait",
    "Bosporus",
    "Dardanelles",
    "Estrecho de Magellanes",
    "Straits of Florida",
]
# The ones Natural Earth has no polygon for, or a sliver: (answer, (lon, lat) outline, cut by the coasts).
OUTLINED_STRAITS = {
    "Strait of Gibraltar": (
        "Détroit de Gibraltar",
        [(-6.03, 36.3), (-5.95, 35.6), (-5.28, 35.6), (-5.34, 36.3)],
    ),
    "Bab el Mandeb": (
        "Bab-el-Mandeb",
        [(43.0, 12.75), (43.25, 13.05), (43.6, 12.85), (43.75, 12.6), (43.35, 12.35), (43.1, 12.45)],
    ),
    "Drake Passage": (
        "Passage de Drake",
        [(-70, -54.8), (-65, -54.8), (-55.5, -61.3), (-61.5, -63), (-66, -64.8)],
    ),
    "Strait of Hormuz": (
        "Détroit d'Ormuz",
        [(55.7, 26.9), (55.9, 26.0), (56.3, 25.8), (57.1, 25.9), (57.2, 27.2), (56.3, 27.4)],
    ),
    "Bering Strait": (
        "Détroit de Béring",
        [(-170.9, 65.5), (-168.3, 64.9), (-166.9, 65.2), (-167.2, 66.2), (-168.6, 66.8), (-170.6, 66.5)],
    ),
}
# Natural Earth's Scotia Sea is a sliver off the South Shetlands: the sea within the Scotia Arc
# instead, (lon, lat) from Cape Horn round South Georgia and the South Sandwich Islands.
OUTLINES = {
    "Scotia Sea": [
        (-65, -55.5),
        (-58, -54.8),
        (-48, -53.6),
        (-38, -53.8),
        (-30, -55.5),
        (-26.5, -57.5),
        (-28, -60),
        (-40, -60.8),
        (-46, -60.5),
        (-55, -61.5),
        (-62, -62.5),
        (-65, -60),
    ]
}
# Every sea and gulf sits in the middle of a map this wide, so its zoom never tells two apart.
SEA_KM = 12000
# A sea centered south of this latitude is shown on the Océan Austral card's map, without a lens.
ANTARCTIC_LAT = -55
# A sea spanning fewer pixels there also gets a lens, of the same span for every one. Kept low, so
# only a sea plainly tiny on the map gets one and the lens never tells two seas of a size apart.
READS_PX = 45
LENS_KM = 2000
# The straits' lens, closer, yet wide enough to hold coasts that tell where it is.
STRAIT_LENS_KM = 800
# The straits about a pixel wide in it, their blue widened over the shores by this many pixels.
NARROW_STRAITS = {"Bosporus", "Dardanelles"}
NARROW_STROKE_PX = 4
HIGHLIGHT = (46, 104, 170)
# How far, in pixels, the blue fades out where the sea ends in open water, at most this share of
# the sea's own size on the map, so a small sea is not washed out.
FADE_PX = 24
FADE_SHARE = 0.12


def slug(name):
    return re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")


def french(name):
    return name[:1].upper() + name[1:]


def catalog():
    """{card key: (answer, geometry, frame or None, lens span, narrow)} of every card asked."""
    shapes = read_shapes("ne_10m_geography_marine_polys.zip")
    marine = {}
    for rec, geom in shapes:
        if rec["name"]:
            marine.setdefault(rec["name"], []).append((rec, geom))

    def merged(names):
        return unary_union([g.buffer(0) for n in names for _, g in marine[n]])

    bases = {key: merged(names) for key, (_, names, _) in OCEANS.items()}
    taken = {n for _, names, _ in OCEANS.values() for n in names} | LANDLOCKED
    # Natural Earth's oceans leave their marginal seas out, which would end them in open water
    # anywhere: each other piece of sea joins the ocean it opens onto, through its neighbours (the
    # Black Sea through the Mediterranean), the one it shares the most water with when it touches two.
    parts = {key: [geom] for key, geom in bases.items()}
    left = [geom.buffer(0) for rec, geom in shapes if rec["name"] not in taken]
    while left:
        groups = {key: unary_union(pieces) for key, pieces in parts.items()}
        joined = []
        for geom in left:
            reach = geom.buffer(TOUCH_DEG)
            shared = {key: reach.intersection(group).area for key, group in groups.items()}
            best = max(shared, key=shared.get)
            if shared[best] > 0:
                joined.append((best, geom))
        if not joined:
            break
        for key, geom in joined:
            parts[key].append(geom)
        left = [g for g in left if all(g is not j for _, j in joined)]
    for geom in left:
        point = geom.representative_point()
        parts[min(bases, key=lambda k: bases[k].distance(point))].append(geom)
    cards = {
        key: (name, unary_union(parts[key]), frame, LENS_KM, False)
        for key, (name, _, frame) in OCEANS.items()
    }

    def answer(name):
        return french(marine[name][0][0]["name_fr"])

    seas = [n for n, entries in marine.items() if any(r["featurecla"] == "sea" for r, _ in entries)]
    for name in sorted(seas) + GULFS:
        if name in SKIPPED_SEAS or marine[name][0][0]["scalerank"] > SEA_RANK:
            continue
        parts = MEDITERRANEAN if name == "Mediterranean Sea" else [name]
        geom = Polygon(OUTLINES[name]) if name in OUTLINES else merged(parts)
        cards[slug(name)] = (answer(name), geom, None, LENS_KM, False)
    straits = {name: (answer(name), merged([name])) for name in STRAITS}
    straits |= {name: (label, Polygon(outline)) for name, (label, outline) in OUTLINED_STRAITS.items()}
    for name, (label, geom) in straits.items():
        cards[slug(name)] = (label, geom, None, STRAIT_LENS_KM, name in NARROW_STRAITS)
    return cards


def sea_coords(geom):
    return np.concatenate(
        [np.asarray(p.exterior.coords) for p in getattr(geom, "geoms", [geom]) if not p.is_empty]
    )


def sea_views(geom, frame, lens_km):
    """The map's view, and the lens's when the sea is too small to read on the map."""
    coords = sea_coords(geom)
    lat, lon = Ring(coords).latlon()
    # One map for every sea of Antarctica: facing north on each would turn it a different way each time.
    if frame is None and lat < ANTARCTIC_LAT:
        frame = OCEANS["austral"][2]
    if frame is not None:
        lat, lon, width = frame
        return View(Laea(lat, lon), 0, 0, width / W), None
    proj = Laea(lat, lon)
    pts = proj.forward(coords)
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    view = View(proj, cx, cy, SEA_KM / W)
    if max(x1 - x0, y1 - y0) / view.s >= READS_PX:
        return view, None
    return view, View(proj, cx, cy, lens_km / LENS, LENS, LENS)


def fade_px(geom, view):
    """How far the blue fades, in pixels."""
    pts = view.proj.forward(sea_coords(geom))
    extent_px = float(min(np.ptp(pts[:, 0]), np.ptp(pts[:, 1])) / view.s)
    return min(FADE_PX, FADE_SHARE * extent_px)


def water_mask(view, geom):
    """The pixels of the supersampled view inside [geom], tested at the view's own resolution."""
    xs = view.cx + (np.arange(view.w) + 0.5 - view.w / 2) * view.s
    ys = view.cy + (view.h / 2 - np.arange(view.h) - 0.5) * view.s
    gx, gy = np.meshgrid(xs, ys)
    km = np.column_stack([gx.ravel(), gy.ravel()])
    lonlat = view.proj.inverse(km)
    # Past the far side of the globe the projection folds back onto itself.
    inside = np.hypot(km[:, 0], km[:, 1]) < 1.99 * 6371
    shapely.prepare(geom)
    inside &= shapely.contains_xy(geom, lonlat[:, 0], lonlat[:, 1])
    mask = Image.fromarray((inside.reshape(view.h, view.w) * 255).astype(np.uint8))
    size = (view.w * SUPERSAMPLE, view.h * SUPERSAMPLE)
    return np.asarray(mask.resize(size, Image.BILINEAR)) >= 128


def render(geom, frame, lens_km, narrow, data):
    """The sea on its map, with a lens on it when it is too small to read there."""
    view, lens = sea_views(geom, frame, lens_km)
    big = render_view(geom, view, data)
    if lens is None:
        return big.resize((W, H), Image.LANCZOS)
    pts = view.px(Ring(sea_coords(geom))) / SUPERSAMPLE
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    radius = max(x1 - x0, y1 - y0) / 2 + 11
    zoom = render_view(geom, lens, data)
    if narrow:
        widen(zoom, geom, lens)
    zoom = zoom.resize((LENS, LENS), Image.LANCZOS)
    return attach_lens(big, ((x0 + x1) / 2, (y0 + y1) / 2), radius, zoom)


def widen(img, geom, view):
    """Paints the strait and a stroke along its shores, on the supersampled view."""
    draw = ImageDraw.Draw(img)
    for piece in getattr(geom, "geoms", [geom]):
        pts = view.px(Ring(np.asarray(piece.exterior.coords))).ravel().tolist()
        draw.polygon(pts, fill=HIGHLIGHT)
        draw.line(pts, fill=HIGHLIGHT, width=NARROW_STROKE_PX * SUPERSAMPLE, joint="curve")


def render_view(geom, view, data):
    """
    The sea in deep blue on a supersampled map of coasts only. Natural Earth closes a sea with straight
    lines across open water, so the blue fades out there, while the coasts cut it sharp.
    """
    img = draw_map(view, [], data["world"], data["lakes"], border=SUPERSAMPLE, borders=False)
    sea = np.all(np.asarray(img) == SEA, axis=2)
    # Land counts as inside, so the blue runs right up to the coasts and fades only into open water.
    polygon = water_mask(view, geom)
    blur = ImageFilter.GaussianBlur(fade_px(geom, view) * SUPERSAMPLE)
    fade = np.asarray(Image.fromarray(((polygon | ~sea) * 255).astype(np.uint8)).filter(blur), dtype=float)
    # The lakes and seas away from this one stay plain, though land surrounds them too.
    own = np.asarray(Image.fromarray((polygon * 255).astype(np.uint8)).filter(blur), dtype=float)
    near = np.clip(own / 255 * 3, 0, 1)
    t = np.clip(fade / 255 * 1.4 - 0.4, 0, 1) * near
    alpha = np.where(sea, t * t * (3 - 2 * t) * 255, 0).astype(np.uint8)
    img.paste(HIGHLIGHT, (0, 0, *img.size), Image.fromarray(alpha))
    return img


def write_seed(cards):
    seed = [
        {
            "id": f"seamap-{key}",
            "listId": LIST_ID,
            "name": "",
            "definition": answer,
            "image": f"asset:maps/sea-{key}.webp",
            "lastReview": 0,
            "randomSide": False,
        }
        for key, (answer, *_) in cards.items()
    ]
    bundle = {
        "version": 1,
        "lists": [{"id": LIST_ID, "name": LIST_NAME, "order": ORDER, "fixedSide": True}],
        "cards": sorted(seed, key=lambda c: c["definition"]),
    }
    SEED.write_text(json.dumps(bundle, ensure_ascii=False, indent=1) + "\n")
    print(f"{len(seed)} seas written", flush=True)


def sheet(keys, cards, data):
    cols = 3
    rows = math.ceil(len(keys) / cols)
    out = Image.new("RGB", (cols * (W + 20), rows * (H + 40)), "#888888")
    for i, key in enumerate(keys):
        answer, *spec = cards[key]
        x, y = (i % cols) * (W + 20) + 10, (i // cols) * (H + 40) + 10
        out.paste(render(*spec, data), (x, y))
        ImageDraw.Draw(out).text((x, y + H + 8), f"{key} {answer}", fill="black")
        print(f"{i + 1}/{len(keys)} {key}", flush=True)
    out.save(SHEET_PATH)
    print(SHEET_PATH, flush=True)


def main():
    parser = argparse.ArgumentParser(description="Build the Mers et océans (carte) list.")
    parser.add_argument("--sheet", nargs="+", metavar="KEY", help="only render these cards side by side")
    parser.add_argument("--list", action="store_true", help="only print every card key and answer")
    parser.add_argument(
        "--write", nargs="+", metavar="KEY", help="only write these cards' pictures, and the seed"
    )
    args = parser.parse_args()
    cards = catalog()
    if args.list:
        print(" ".join(f"{k}={a}" for k, (a, *_) in cards.items()), flush=True)
        return
    data = load_data()
    if args.sheet:
        sheet(args.sheet, cards, data)
        return
    MAPS_DIR.mkdir(parents=True, exist_ok=True)
    keys = args.write or list(cards)
    for i, key in enumerate(keys, 1):
        _, *spec = cards[key]
        (MAPS_DIR / f"sea-{key}.webp").write_bytes(encode(render(*spec, data)))
        print(f"{i}/{len(keys)} {key}", flush=True)
    write_seed(cards)


if __name__ == "__main__":
    main()
