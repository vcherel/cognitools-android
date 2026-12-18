# Builds the Communes (petite couronne) list, each commune of Hauts-de-Seine, Seine-Saint-Denis and
# Val-de-Marne in red on the map of Paris and its three departments, and the Portes et places de Paris
# list, a red dot on the map of the arrondissements, from OpenStreetMap through Overpass.
import argparse
import json
import math
import re
import unicodedata
import urllib.parse

import numpy as np
from PIL import Image, ImageDraw
from shapely.geometry import Point, Polygon, shape
from shapely.ops import unary_union

from generate_maps import (
    ASSETS,
    LAND,
    MAPS_DIR,
    PARIS,
    PARIS_EDGE,
    RIVER,
    SOURCES,
    SUBURBS,
    SUPERSAMPLE,
    TARGET,
    TARGET_EDGE,
    H,
    Laea,
    View,
    W,
    city_dot,
    encode,
    fill,
    load_arrondissements,
    load_paris_water,
    outline,
    paris_view,
    polygons,
    source,
)

SHEET_PATH = "mockups/paris_sheet.png"
DEPTS = ("92", "93", "94")
for code in DEPTS:
    SOURCES[f"communes_{code}.geojson"] = (
        f"https://geo.api.gouv.fr/departements/{code}/communes?fields=nom,code&format=geojson&geometry=contour"
    )
PARIS_BOX = "(48.80,2.20,48.92,2.48)"
# The squares asked, (answer, the OpenStreetMap name it is found by).
PLACES = [
    ("Place de la Concorde", "Place de la Concorde"),
    ("Place de l'Étoile", "Place Charles-de-Gaulle"),
    ("Place de la Bastille", "Place de la Bastille"),
    ("Place de la Nation", "Place de la Nation"),
    ("Place de la République", "Place de la République"),
    ("Place d'Italie", "Place d'Italie"),
    ("Place Vendôme", "Place Vendôme"),
    ("Place des Vosges", "Place des Vosges"),
    ("Place du Trocadéro", "Place du Trocadéro-et-du-11-Novembre"),
    ("Place de la Madeleine", "Place de la Madeleine"),
    ("Place Denfert-Rochereau", "Place Denfert-Rochereau"),
    ("Place de Clichy", "Place de Clichy"),
    ("Place Pigalle", "Place Pigalle"),
    ("Place du Châtelet", "Place du Châtelet"),
    ("Place de l'Opéra", "Place de l'Opéra"),
    ("Place Saint-Michel", "Place Saint-Michel"),
    ("Place du Panthéon", "Place du Panthéon"),
    ("Place de la Bourse", "Place de la Bourse"),
    ("Place Saint-Sulpice", "Place Saint-Sulpice"),
    ("Place de l'Hôtel-de-Ville", "Place de l'Hôtel-de-Ville"),
    ("Place du Tertre", "Place du Tertre"),
    ("Place de Stalingrad", "Place de la Bataille-de-Stalingrad"),
    ("Place Gambetta", "Place Gambetta"),
    ("Place des Ternes", "Place des Ternes"),
    ("Place du Colonel-Fabien", "Place du Colonel-Fabien"),
]


def loose(name):
    """The name with hyphens as spaces, since OpenStreetMap writes some squares either way."""
    return re.sub(r"[- ]+", " ", name).lower()


PLACE_NAMES = "|".join(re.escape(loose(osm)).replace(r"\ ", " ").replace(" ", "[- ]") for _, osm in PLACES)


def overpass(query):
    return "https://overpass-api.de/api/interpreter?data=" + urllib.parse.quote(
        f"[out:json][timeout:180];{query}out center;"
    )


# The périphérique's exits, and the metro and tram stations, since some portes have no exit.
SOURCES["paris_portes.json"] = overpass(
    f'(node["highway"="motorway_junction"]["name"~"Porte"]{PARIS_BOX};'
    f'node["railway"~"^(station|tram_stop)$"]["name"~"^Porte "]{PARIS_BOX};);'
)
# A second name after " - " is allowed (Place de l'Hôtel-de-Ville - Esplanade de la Libération).
SOURCES["paris_places.json"] = overpass(f'nwr["name"~"^({PLACE_NAMES})( - .*)?$",i]{PARIS_BOX};')

LISTS = {
    "commune": ("seed_suburb_maps.json", "builtin-suburb-maps-v1", "Communes (petite couronne)", 22),
    "place": ("seed_paris_places.json", "builtin-paris-places-v1", "Portes et places de Paris", 23),
}
# A porte's exits and stations lie within this many degrees of the city's edge.
EDGE_DEG = 0.01
COMMUNE_EDGE = (205, 199, 188)
DEPT_EDGE = (150, 143, 132)
ARRONDISSEMENT_EDGE = (200, 193, 180)


def slug(name):

    plain = unicodedata.normalize("NFD", name).encode("ascii", "ignore").decode().lower()
    return re.sub(r"[^a-z0-9]+", "-", plain).strip("-")


def load_communes():
    """{card key: (name, polygons)} and {dept: polygons} of the petite couronne."""
    communes, depts = {}, {}
    for code in DEPTS:
        features = json.loads(source(f"communes_{code}.geojson").read_text())["features"]
        shapes = []
        for f in features:
            geom = shape(f["geometry"])
            shapes.append(geom.buffer(1e-5))
            communes[f"commune-{f['properties']['code']}"] = (f["properties"]["nom"], polygons(geom))
        depts[code] = polygons(unary_union(shapes))
    return dict(sorted(communes.items(), key=lambda kv: kv[1][0])), depts


def element_point(el):
    c = el.get("center") or el
    return c["lon"], c["lat"]


def load_places(paris):
    """{card key: (answer, (lon, lat))} of the portes and the squares."""
    city = unary_union([p.buffer(0) for p in paris_shapes(paris)])
    edge = city.boundary
    portes = {}
    for el in json.loads(source("paris_portes.json").read_text())["elements"]:
        # "Porte de Versailles - Parc des Expositions" is the Porte de Versailles.
        m = re.search(r"Porte [^;,()/]+", el["tags"]["name"].split(" - ")[0])
        lon, lat = element_point(el)
        if m and edge.distance(Point(lon, lat)) < EDGE_DEG:
            portes.setdefault(m.group(0).strip(), []).append((lon, lat))
    places = {
        f"porte-{slug(name.removeprefix('Porte '))}": (name, tuple(np.mean(pts, axis=0)))
        for name, pts in sorted(portes.items())
    }
    found = {}
    for el in json.loads(source("paris_places.json").read_text())["elements"]:
        # The suburbs have squares of the same name, their own Place de l'Hôtel de Ville.
        if city.contains(Point(element_point(el))):
            found.setdefault(loose(el["tags"]["name"].split(" - ")[0]), []).append(element_point(el))
    for answer, osm in PLACES:
        if loose(osm) in found:
            places[f"place-{slug(answer.removeprefix('Place '))}"] = (
                answer,
                tuple(np.mean(found[loose(osm)], axis=0)),
            )
        else:
            print(f"no square found for {answer}", flush=True)
    return places


def paris_shapes(paris):

    return [Polygon(ext.lonlat) for ext, _ in paris]


def load_data():
    arrondissements, paris = load_arrondissements()
    communes, depts = load_communes()
    return {
        "arrondissements": arrondissements,
        "paris": paris,
        "paris_water": load_paris_water(),
        "commune": communes,
        "depts": depts,
        "place": load_places(paris),
    }


def suburbs_view(depts):
    proj = Laea(PARIS[1], PARIS[0])
    pts = np.concatenate([proj.forward(ext.lonlat) for polys in depts.values() for ext, _ in polys])
    (x0, y0), (x1, y1) = pts.min(0), pts.max(0)
    s = max(x1 - x0, y1 - y0) / (0.94 * W)
    return View(proj, (x0 + x1) / 2, (y0 + y1) / 2, s, W, H)


def paste_water(img, view, data):
    water = Image.new("L", img.size, 0)
    draw = ImageDraw.Draw(water)
    for ext, holes in data["paris_water"]:
        draw.polygon(view.px(ext).ravel().tolist(), fill=255)
        for hole in holes:
            draw.polygon(view.px(hole).ravel().tolist(), fill=0)
    img.paste(RIVER, (0, 0, *img.size), water)


def render_commune(key, data):
    """The commune in red among the others, Paris plain in the middle, the Seine and Marne over all."""
    view = suburbs_view(data["depts"])
    img = Image.new("RGB", (view.w * SUPERSAMPLE, view.h * SUPERSAMPLE), SUBURBS)
    draw = ImageDraw.Draw(img)
    for _, polys in data["commune"].values():
        fill(draw, view, polys, LAND)
    target = data["commune"][key][1]
    fill(draw, view, target, TARGET)
    for k, (_, polys) in data["commune"].items():
        if k != key:
            for ext, _ in polys:
                outline(draw, ext, view.px(ext), COMMUNE_EDGE, 4)
    for polys in data["depts"].values():
        for ext, _ in polys:
            outline(draw, ext, view.px(ext), DEPT_EDGE, 7)
    fill(draw, view, data["paris"], LAND)
    for ext, _ in data["paris"]:
        outline(draw, ext, view.px(ext), PARIS_EDGE, 9)
    for ext, _ in target:
        outline(draw, ext, view.px(ext), TARGET_EDGE, 6)
    paste_water(img, view, data)
    return img.resize((view.w, view.h), Image.LANCZOS)


def render_place(key, data):
    """A red dot on the map of the arrondissements, the Seine over them."""
    view = paris_view(data["paris"])
    img = Image.new("RGB", (view.w * SUPERSAMPLE, view.h * SUPERSAMPLE), SUBURBS)
    draw = ImageDraw.Draw(img)
    fill(draw, view, data["paris"], LAND)
    for polys in data["arrondissements"].values():
        for ext, _ in polys:
            outline(draw, ext, view.px(ext), ARRONDISSEMENT_EDGE, 4)
    for ext, _ in data["paris"]:
        outline(draw, ext, view.px(ext), PARIS_EDGE, 10)
    paste_water(img, view, data)
    img = img.resize((view.w, view.h), Image.LANCZOS)
    city_dot(img, view, data["place"][key][1], 4.5)
    return img


def render(kind, key, data):
    return render_commune(key, data) if kind == "commune" else render_place(key, data)


def write_bundle(kind, items):
    filename, list_id, name, order = LISTS[kind]
    cards = [
        {
            "id": key,
            "listId": list_id,
            "name": "",
            "definition": answer,
            "image": f"asset:maps/{key}.webp",
            "lastReview": 0,
            "randomSide": False,
        }
        for key, (answer, _) in items.items()
    ]
    bundle = {
        "version": 1,
        "lists": [{"id": list_id, "name": name, "order": order, "fixedSide": True}],
        "cards": cards,
    }
    (ASSETS / filename).write_text(json.dumps(bundle, ensure_ascii=False, indent=1) + "\n")
    print(f"{len(cards)} {name} written", flush=True)


def kind_of(key):
    return "commune" if key.startswith("commune-") else "place"


def sheet(keys, data):
    cols = 4
    rows = math.ceil(len(keys) / cols)
    out = Image.new("RGB", (cols * (W + 20), rows * (H + 40)), "#888888")
    for i, key in enumerate(keys):
        kind = kind_of(key)
        x, y = (i % cols) * (W + 20) + 10, (i // cols) * (H + 40) + 10
        out.paste(render(kind, key, data), (x, y))
        ImageDraw.Draw(out).text((x, y + H + 8), f"{key} {data[kind][key][0]}", fill="black")
        print(f"{i + 1}/{len(keys)} {key}", flush=True)
    out.save(SHEET_PATH)
    print(SHEET_PATH, flush=True)


def main():
    parser = argparse.ArgumentParser(description="Build the petite couronne and Paris places lists.")
    parser.add_argument("--sheet", nargs="+", metavar="KEY", help="only render these cards (commune-92012)")
    parser.add_argument("--list", action="store_true", help="only print every card key and answer")
    args = parser.parse_args()
    data = load_data()
    if args.list:
        for kind in LISTS:
            print(" ".join(f"{k}={a}" for k, (a, _) in data[kind].items()), flush=True)
        return
    if args.sheet:
        sheet(args.sheet, data)
        return
    MAPS_DIR.mkdir(parents=True, exist_ok=True)
    for kind in LISTS:
        items = data[kind]
        for i, key in enumerate(items, 1):
            (MAPS_DIR / f"{key}.webp").write_bytes(encode(render(kind, key, data)))
            print(f"{kind} {i}/{len(items)} {key}", flush=True)
        write_bundle(kind, items)


if __name__ == "__main__":
    main()
