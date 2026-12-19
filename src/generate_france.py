# Builds the Autoroutes (carte) and Fleuves et rivières (carte) lists on top of generate_maps.py, each
# card the map of metropolitan France with one autoroute or river in red over the others in gray or
# blue, from OpenStreetMap through Overpass, and the Départements (région) text list.
import argparse
import json
import math
import re
import unicodedata
import urllib.parse

import numpy as np
from PIL import Image, ImageDraw

from generate_maps import (
    ASSETS,
    LENS,
    MAPS_DIR,
    OVERSEAS_DEPTS,
    OVERSEAS_REGIONS,
    RIVER,
    SOURCES,
    SUPERSAMPLE,
    TARGET,
    H,
    Ring,
    View,
    W,
    attach_lens,
    draw_map,
    encode,
    load_french,
    load_lakes,
    load_world,
    metro_view,
    source,
)

SHEET_PATH = "mockups/france_sheet.png"
# A line shorter than this many pixels on France gets a lens on it, spanning at least LENS_MIN_KM.
READS_PX = 70
LENS_MIN_KM = 60
LENS_FILL = 0.6
FRANCE = 'area["ISO3166-1"="FR"]["admin_level"="2"]->.fr;'
NETWORK = (150, 150, 150)
RIVERS = [
    "La Loire",
    "La Seine",
    "Le Rhône",
    "La Garonne",
    "La Dordogne",
    "Le Rhin",
    "La Meuse",
    "La Moselle",
    "La Saône",
    "La Marne",
    "L'Oise",
    "L'Aisne",
    "L'Yonne",
    "L'Allier",
    "Le Cher",
    "La Vienne",
    "La Creuse",
    "Le Lot",
    "Le Tarn",
    "L'Adour",
    "La Charente",
    "La Vilaine",
    "La Somme",
    "L'Escaut",
    "Le Doubs",
    "L'Isère",
    "La Durance",
    "La Sarthe",
    "Le Loir",
    "L'Aude",
    "L'Hérault",
    "Le Var",
    "L'Orne",
]


def stem(name):
    return re.sub(r"^(La |Le |L')", "", name)


STEMS = "|".join(stem(n) for n in RIVERS)
RIVER_NAME = f"^(La |Le |L'|L’)?({STEMS})$"


def overpass(query):
    return "https://overpass-api.de/api/interpreter?data=" + urllib.parse.quote(
        f"[out:json][timeout:600];{FRANCE}{query}out geom;"
    )


SOURCES["autoroutes.json"] = overpass('way["highway"="motorway"]["ref"~"(^|;) ?A ?[0-9]"](area.fr);')
SOURCES["rivers.json"] = overpass(
    f'(relation["waterway"="river"]["name"~"{RIVER_NAME}"](area.fr);'
    f'relation["waterway"="river"]["name:fr"~"{RIVER_NAME}"](area.fr););'
)
SOURCES["departements.json"] = "https://geo.api.gouv.fr/departements?fields=nom,code,codeRegion"
SOURCES["regions.json"] = "https://geo.api.gouv.fr/regions?fields=nom,code"

LISTS = {
    "autoroute": ("seed_autoroute_maps.json", "builtin-autoroute-maps-v1", "Autoroutes (carte)", 19),
    "river": ("seed_river_maps.json", "builtin-river-maps-v1", "Fleuves et rivières (carte)", 20),
}
DEPT_REGIONS = ("seed_dept_regions.json", "builtin-dept-regions-v1", "Départements (région)", 21)


def autoroute_ref(token):
    """A6a from "A 6a", None for anything that is not an autoroute number."""
    m = re.fullmatch(r"A ?(\d+[a-z]?)", token.strip())
    return f"A{m.group(1)}" if m else None


def load_autoroutes():
    """{card key: (answer, [Ring])}, a way shared by several autoroutes drawn in each."""
    lines = {}
    for way in json.loads(source("autoroutes.json").read_text())["elements"]:
        coords = [(p["lon"], p["lat"]) for p in way.get("geometry", [])]
        if len(coords) < 2:
            continue
        for ref in filter(None, map(autoroute_ref, way["tags"].get("ref", "").split(";"))):
            lines.setdefault(f"autoroute-{ref.lower()}", (ref, []))[1].append(Ring(coords))
    return dict(sorted(lines.items(), key=lambda kv: natural(kv[1][0])))


def natural(ref):
    m = re.fullmatch(r"A(\d+)(.*)", ref)
    return (int(m.group(1)), m.group(2))


def relation_rings(rel):
    rings = []
    for member in rel["members"]:
        if member["type"] == "way" and member.get("role", "") in ("", "main_stream") and "geometry" in member:
            coords = [(p["lon"], p["lat"]) for p in member["geometry"]]
            if len(coords) > 1:
                rings.append(Ring(coords))
    return rings


def length(rings):
    return sum(np.abs(np.diff(r.lonlat, axis=0)).sum() for r in rings)


def load_rivers_fr():
    """{card key: (answer, [Ring])}: of the relations a name matches, the longest is the river."""
    best = {}
    for rel in json.loads(source("rivers.json").read_text())["elements"]:
        tags = rel.get("tags", {})
        for name in (tags.get("name:fr", ""), tags.get("name", "")):
            m = re.fullmatch(RIVER_NAME, name)
            if m:
                rings = relation_rings(rel)
                key = m.group(2)
                if rings and (key not in best or length(rings) > length(best[key])):
                    best[key] = rings
                break
    lines = {}
    for answer in RIVERS:
        key = stem(answer)
        if key in best:
            lines[f"river-{slug(key)}"] = (answer, best[key])
        else:
            print(f"no river found for {answer}", flush=True)
    return lines


def slug(name):
    plain = unicodedata.normalize("NFD", name).encode("ascii", "ignore").decode().lower()
    return re.sub(r"[^a-z0-9]+", "-", plain).strip("-")


def load_data():
    depts = load_french("departements.geojson")
    regions = load_french("regions.geojson")
    return {
        "world": load_world(),
        "lakes": load_lakes(),
        "depts": depts,
        "regions": {c: polys for c, (_, polys) in regions.items() if c not in OVERSEAS_REGIONS},
        "autoroute": load_autoroutes(),
        "river": load_rivers_fr(),
    }


def draw_lines(draw, view, rings, color, width):
    for ring in rings:
        if view.shows(ring):
            draw.line(view.px(ring).ravel().tolist(), fill=color, width=width, joint="curve")


def draw_frame(kind, key, data, view, layer):
    """The view supersampled, every line of the kind thin, this one thick and red."""
    img = draw_map(view, [], data["world"], data["lakes"], [layer], border=SUPERSAMPLE)
    draw = ImageDraw.Draw(img)
    other = NETWORK if kind == "autoroute" else RIVER
    for k, (_, rings) in data[kind].items():
        if k != key:
            draw_lines(draw, view, rings, other, 2 * SUPERSAMPLE)
    draw_lines(draw, view, data[kind][key][1], TARGET, 4 * SUPERSAMPLE)
    return img


def render(kind, key, data):
    """France with its regions, with a lens on the departments around a line too short to read there."""
    view = metro_view(data["depts"])
    big = draw_frame(kind, key, data, view, data["regions"])
    pts = np.concatenate([view.proj.forward(r.lonlat) for r in data[kind][key][1]])
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    size = max(x1 - x0, y1 - y0) / view.s
    if size >= READS_PX:
        return big.resize((W, H), Image.LANCZOS)
    span = max(max(x1 - x0, y1 - y0) / LENS_FILL, LENS_MIN_KM)
    lens = View(view.proj, (x0 + x1) / 2, (y0 + y1) / 2, span / LENS, LENS, LENS)
    depts = {c: polys for c, (_, polys) in data["depts"].items() if c not in OVERSEAS_DEPTS}
    zoom = draw_frame(kind, key, data, lens, depts).resize((LENS, LENS), Image.LANCZOS)
    ((cx, cy),) = view.km_to_px(np.array([[(x0 + x1) / 2, (y0 + y1) / 2]])) / SUPERSAMPLE
    return attach_lens(big, (cx, cy), size / 2 + 11, zoom)


def card(list_id, key, answer, image=True):
    return {
        "id": key,
        "listId": list_id,
        "name": "",
        "definition": answer,
        **({"image": f"asset:maps/{key}.webp"} if image else {}),
        "lastReview": 0,
        "randomSide": False,
    }


def write_bundle(spec, cards):
    filename, list_id, name, order = spec
    bundle = {
        "version": 1,
        "lists": [{"id": list_id, "name": name, "order": order, "fixedSide": True}],
        "cards": cards,
    }
    (ASSETS / filename).write_text(json.dumps(bundle, ensure_ascii=False, indent=1) + "\n")
    print(f"{len(cards)} {name} written", flush=True)


def write_dept_regions():
    regions = {r["code"]: r["nom"] for r in json.loads(source("regions.json").read_text())}
    _, list_id, _, _ = DEPT_REGIONS
    cards = [
        {
            **card(list_id, f"deptregion-{d['code'].lower()}", regions[d["codeRegion"]], image=False),
            "name": f"{d['nom']} (R)",
        }
        for d in json.loads(source("departements.json").read_text())
        if d["code"] not in OVERSEAS_DEPTS and d["codeRegion"] in regions
    ]
    write_bundle(DEPT_REGIONS, cards)


def sheet(keys, data):
    cols = 4
    rows = math.ceil(len(keys) / cols)
    out = Image.new("RGB", (cols * (W + 20), rows * (H + 40)), "#888888")
    for i, key in enumerate(keys):
        kind = key.split("-")[0]
        x, y = (i % cols) * (W + 20) + 10, (i // cols) * (H + 40) + 10
        out.paste(render(kind, key, data), (x, y))
        ImageDraw.Draw(out).text((x, y + H + 8), f"{key} {data[kind][key][0]}", fill="black")
        print(f"{i + 1}/{len(keys)} {key}", flush=True)
    out.save(SHEET_PATH)
    print(SHEET_PATH, flush=True)


def main():
    parser = argparse.ArgumentParser(description="Build the autoroute, river and department region lists.")
    parser.add_argument("--sheet", nargs="+", metavar="KEY", help="only render these cards (autoroute-a6)")
    parser.add_argument("--list", action="store_true", help="only print every card key and answer")
    args = parser.parse_args()
    write_dept_regions()
    data = load_data()
    if args.list:
        for kind in LISTS:
            print(" ".join(f"{k}={a}" for k, (a, _) in data[kind].items()), flush=True)
        return
    if args.sheet:
        sheet(args.sheet, data)
        return
    MAPS_DIR.mkdir(parents=True, exist_ok=True)
    for kind, (_, list_id, _, _) in LISTS.items():
        lines = data[kind]
        for i, key in enumerate(lines, 1):
            (MAPS_DIR / f"{key}.webp").write_bytes(encode(render(kind, key, data)))
            print(f"{kind} {i}/{len(lines)} {key}", flush=True)
        write_bundle(LISTS[kind], [card(list_id, key, answer) for key, (answer, _) in lines.items()])


if __name__ == "__main__":
    main()
