# Builds the Villes (satellite) list: each card a satellite picture of a famous city, all at the same
# span, from EOX's Sentinel-2 cloudless mosaic (s2cloudless, CC BY-NC-SA 4.0).
import argparse
import io
import json
import math
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from PIL import Image, ImageDraw

from generate_maps import ASSETS, MAPS_DIR, H, W, encode

SEED = ASSETS / "seed_satellite_cities.json"
LIST_ID = "builtin-satellite-cities-v1"
LIST_NAME = "Villes (satellite)"
ORDER = 24
SHEET_PATH = "mockups/satellite_sheet.png"
TILES = Path("data/maps/satellite")
TILE_URL = "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2024_3857/default/g/{z}/{y}/{x}.jpg"
TILE = 256
EQUATOR_M_PER_PX = 156543.03392
# The width of every card on the ground, the same for all so the zoom never tells two cities apart.
SPAN_KM = 15
# key: (answer, lat, lon), the center of the picture.
CITIES = {
    "paris": ("Paris", 48.8566, 2.3400),
    "londres": ("Londres", 51.5074, -0.1100),
    "rome": ("Rome", 41.8986, 12.4769),
    "venise": ("Venise", 45.4380, 12.3358),
    "barcelone": ("Barcelone", 41.3874, 2.1686),
    "madrid": ("Madrid", 40.4168, -3.7038),
    "amsterdam": ("Amsterdam", 52.3728, 4.8936),
    "berlin": ("Berlin", 52.5200, 13.4050),
    "moscou": ("Moscou", 55.7520, 37.6175),
    "saint-petersbourg": ("Saint-Pétersbourg", 59.9390, 30.3158),
    "istanbul": ("Istanbul", 41.0250, 28.9900),
    "athenes": ("Athènes", 37.9755, 23.7348),
    "prague": ("Prague", 50.0875, 14.4213),
    "vienne": ("Vienne", 48.2085, 16.3721),
    "budapest": ("Budapest", 47.4979, 19.0402),
    "lisbonne": ("Lisbonne", 38.7139, -9.1394),
    "dublin": ("Dublin", 53.3498, -6.2603),
    "edimbourg": ("Édimbourg", 55.9533, -3.1883),
    "copenhague": ("Copenhague", 55.6761, 12.5683),
    "stockholm": ("Stockholm", 59.3293, 18.0686),
    "oslo": ("Oslo", 59.9139, 10.7522),
    "helsinki": ("Helsinki", 60.1699, 24.9384),
    "bruxelles": ("Bruxelles", 50.8467, 4.3525),
    "munich": ("Munich", 48.1374, 11.5755),
    "milan": ("Milan", 45.4642, 9.1900),
    "florence": ("Florence", 43.7696, 11.2558),
    "naples": ("Naples", 40.8518, 14.2681),
    "marseille": ("Marseille", 43.2965, 5.3698),
    "monaco": ("Monaco", 43.7384, 7.4246),
    "geneve": ("Genève", 46.2044, 6.1432),
    "zurich": ("Zurich", 47.3769, 8.5417),
    "varsovie": ("Varsovie", 52.2297, 21.0122),
    "seville": ("Séville", 37.3891, -5.9845),
    "dubrovnik": ("Dubrovnik", 42.6507, 18.0944),
    "reykjavik": ("Reykjavik", 64.1466, -21.9426),
    "kiev": ("Kiev", 50.4501, 30.5234),
    "new-york": ("New York", 40.7380, -73.9900),
    "los-angeles": ("Los Angeles", 34.0522, -118.2437),
    "san-francisco": ("San Francisco", 37.7749, -122.4194),
    "chicago": ("Chicago", 41.8781, -87.6298),
    "las-vegas": ("Las Vegas", 36.1147, -115.1728),
    "miami": ("Miami", 25.7900, -80.1600),
    "washington": ("Washington D.C.", 38.8899, -77.0091),
    "boston": ("Boston", 42.3601, -71.0589),
    "seattle": ("Seattle", 47.6062, -122.3321),
    "nouvelle-orleans": ("La Nouvelle-Orléans", 29.9511, -90.0715),
    "philadelphie": ("Philadelphie", 39.9526, -75.1652),
    "houston": ("Houston", 29.7604, -95.3698),
    "toronto": ("Toronto", 43.6532, -79.3832),
    "montreal": ("Montréal", 45.5017, -73.5673),
    "vancouver": ("Vancouver", 49.2827, -123.1207),
    "mexico": ("Mexico", 19.4326, -99.1332),
    "la-havane": ("La Havane", 23.1136, -82.3666),
    "cancun": ("Cancún", 21.1619, -86.8515),
    "panama": ("Panama City", 8.9824, -79.5199),
    "rio": ("Rio de Janeiro", -22.9300, -43.2000),
    "sao-paulo": ("São Paulo", -23.5505, -46.6333),
    "brasilia": ("Brasilia", -15.7939, -47.8828),
    "buenos-aires": ("Buenos Aires", -34.6037, -58.3816),
    "lima": ("Lima", -12.0464, -77.0428),
    "bogota": ("Bogotá", 4.7110, -74.0721),
    "santiago": ("Santiago", -33.4489, -70.6693),
    "le-caire": ("Le Caire", 30.0444, 31.2357),
    "dubai": ("Dubaï", 25.1600, 55.2100),
    "abou-dabi": ("Abou Dabi", 24.4539, 54.3773),
    "doha": ("Doha", 25.2854, 51.5310),
    "la-mecque": ("La Mecque", 21.4225, 39.8262),
    "jerusalem": ("Jérusalem", 31.7780, 35.2354),
    "tel-aviv": ("Tel Aviv", 32.0853, 34.7818),
    "teheran": ("Téhéran", 35.6892, 51.3890),
    "le-cap": ("Le Cap", -33.9249, 18.4241),
    "johannesbourg": ("Johannesbourg", -26.2041, 28.0473),
    "nairobi": ("Nairobi", -1.2864, 36.8172),
    "lagos": ("Lagos", 6.4550, 3.3941),
    "marrakech": ("Marrakech", 31.6295, -7.9811),
    "casablanca": ("Casablanca", 33.5731, -7.5898),
    "alger": ("Alger", 36.7538, 3.0588),
    "tunis": ("Tunis", 36.8065, 10.1815),
    "tokyo": ("Tokyo", 35.6812, 139.7671),
    "kyoto": ("Kyoto", 35.0116, 135.7681),
    "osaka": ("Osaka", 34.6937, 135.5023),
    "seoul": ("Séoul", 37.5665, 126.9780),
    "pekin": ("Pékin", 39.9042, 116.4074),
    "shanghai": ("Shanghai", 31.2304, 121.4737),
    "hong-kong": ("Hong Kong", 22.2950, 114.1700),
    "shenzhen": ("Shenzhen", 22.5431, 114.0579),
    "taipei": ("Taipei", 25.0330, 121.5654),
    "singapour": ("Singapour", 1.2900, 103.8520),
    "bangkok": ("Bangkok", 13.7563, 100.5018),
    "kuala-lumpur": ("Kuala Lumpur", 3.1390, 101.6869),
    "jakarta": ("Jakarta", -6.2088, 106.8456),
    "manille": ("Manille", 14.5995, 120.9842),
    "hanoi": ("Hanoï", 21.0285, 105.8542),
    "ho-chi-minh": ("Hô Chi Minh-Ville", 10.7769, 106.7009),
    "bombay": ("Bombay", 18.9750, 72.8258),
    "new-delhi": ("New Delhi", 28.6139, 77.2090),
    "calcutta": ("Calcutta", 22.5726, 88.3639),
    "sydney": ("Sydney", -33.8688, 151.2093),
    "melbourne": ("Melbourne", -37.8136, 144.9631),
    "auckland": ("Auckland", -36.8485, 174.7633),
}


def zoom_for(lat):
    """The coarsest tile zoom still at least as sharp as the card."""
    card_m_per_px = SPAN_KM * 1000 / W
    z = 0
    while EQUATOR_M_PER_PX * math.cos(math.radians(lat)) / 2**z > card_m_per_px:
        z += 1
    return z


def tile(z, x, y):
    path = TILES / f"{z}/{x}/{y}.jpg"
    if not path.exists():
        request = urllib.request.Request(
            TILE_URL.format(z=z, x=x, y=y), headers={"User-Agent": "flashcard-generator"}
        )
        with urllib.request.urlopen(request, timeout=30) as response:
            body = response.read()
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(body)
    return Image.open(io.BytesIO(path.read_bytes())).convert("RGB")


def render(lat, lon):
    z = zoom_for(lat)
    world = TILE * 2**z
    cx = (lon + 180) / 360 * world
    s = math.sin(math.radians(lat))
    cy = (0.5 - math.log((1 + s) / (1 - s)) / (4 * math.pi)) * world
    half = SPAN_KM * 1000 / 2 / (EQUATOR_M_PER_PX * math.cos(math.radians(lat)) / 2**z)
    left, top, right, bottom = cx - half, cy - half, cx + half, cy + half
    xs = range(int(left // TILE), int(right // TILE) + 1)
    ys = range(int(top // TILE), int(bottom // TILE) + 1)
    mosaic = Image.new("RGB", (len(xs) * TILE, len(ys) * TILE))
    with ThreadPoolExecutor(4) as pool:
        jobs = {(x, y): pool.submit(tile, z, x, y) for x in xs for y in ys}
    for (x, y), job in jobs.items():
        mosaic.paste(job.result(), ((x - xs[0]) * TILE, (y - ys[0]) * TILE))
    ox, oy = xs[0] * TILE, ys[0] * TILE
    crop = mosaic.crop((round(left - ox), round(top - oy), round(right - ox), round(bottom - oy)))
    return crop.resize((W, H), Image.LANCZOS)


def write_seed():
    cards = [
        {
            "id": f"satcity-{key}",
            "listId": LIST_ID,
            "name": "",
            "definition": answer,
            "image": f"asset:maps/sat-{key}.webp",
            "lastReview": 0,
            "randomSide": False,
        }
        for key, (answer, _, _) in CITIES.items()
    ]
    bundle = {
        "version": 1,
        "lists": [{"id": LIST_ID, "name": LIST_NAME, "order": ORDER, "fixedSide": True}],
        "cards": sorted(cards, key=lambda c: c["definition"]),
    }
    SEED.write_text(json.dumps(bundle, ensure_ascii=False, indent=1) + "\n")
    print(f"{len(cards)} cities written", flush=True)


def sheet(keys):
    cols = 3
    rows = math.ceil(len(keys) / cols)
    out = Image.new("RGB", (cols * (W + 20), rows * (H + 40)), "#888888")
    for i, key in enumerate(keys):
        answer, lat, lon = CITIES[key]
        x, y = (i % cols) * (W + 20) + 10, (i // cols) * (H + 40) + 10
        out.paste(render(lat, lon), (x, y))
        ImageDraw.Draw(out).text((x, y + H + 8), f"{key} {answer}", fill="black")
        print(f"{i + 1}/{len(keys)} {key}", flush=True)
    out.save(SHEET_PATH)
    print(SHEET_PATH, flush=True)


def main():
    parser = argparse.ArgumentParser(description="Build the Villes (satellite) list.")
    parser.add_argument("--sheet", nargs="+", metavar="KEY", help="only render these cards side by side")
    parser.add_argument("--list", action="store_true", help="only print every card key and answer")
    parser.add_argument("--write", nargs="+", metavar="KEY", help="only write these cards' pictures")
    args = parser.parse_args()
    if args.list:
        print(" ".join(f"{k}={a}" for k, (a, _, _) in CITIES.items()), flush=True)
        return
    if args.sheet:
        sheet(args.sheet)
        return
    MAPS_DIR.mkdir(parents=True, exist_ok=True)
    keys = args.write or list(CITIES)
    for i, key in enumerate(keys, 1):
        _, lat, lon = CITIES[key]
        (MAPS_DIR / f"sat-{key}.webp").write_bytes(encode(render(lat, lon)))
        print(f"{i}/{len(keys)} {key}", flush=True)
    if not args.write:
        write_seed()


if __name__ == "__main__":
    main()
