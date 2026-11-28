"""Build the NatureAsk benchmark photo set (held-out, reproducible).

Source: iNaturalist Research-grade observations, via the GBIF occurrence API.
Rules (so the numbers are honest):
  * observed in 2026 only            -> after the on-device model's training data
  * not used for the learning-gate calibration (tools/learncalib)  -> --exclude
  * one photo per observation, at most 2 observations per observer -> diversity
  * photo licence CC0 or CC BY only  -> credits.csv lists creator + licence for every photo
Photos are NOT committed to the repo; run this script to get the same set.

Usage:
  python fetch_eval.py --pack ../../app/src/main/assets/packs/us-plantae/species.jsonl \
      --out eval_out [--per 15] [--exclude calib_occ_ids.txt]
Output: eval_out/eval/<Genus species>/<occurrence>.jpg, eval_out/credits.csv, eval_out/ids.txt
Copy to the phone, then in the app: menu > Benchmark > Choose folder > NatureAskEval:
  adb push eval_out/eval /sdcard/Download/NatureAskEval
"""
import argparse
import concurrent.futures as cf
import csv
import json
import os
import sys
import urllib.parse
import urllib.request

SPECIES = [
    # house plants
    "Zamioculcas zamiifolia", "Ficus benjamina", "Ficus elastica", "Epipremnum aureum",
    "Philodendron hederaceum", "Monstera deliciosa", "Dracaena trifasciata", "Chlorophytum comosum",
    "Crassula ovata", "Schefflera arboricola", "Carissa macrocarpa",
    # outdoor, including look-alike pairs (oaks, maples, poison ivy vs Virginia creeper)
    "Taraxacum officinale", "Acer rubrum", "Acer saccharum", "Quercus rubra", "Quercus velutina",
    "Toxicodendron radicans", "Parthenocissus quinquefolia", "Rudbeckia hirta", "Echinacea purpurea",
]
INAT = "50c9509d-22c7-4a22-a47d-8c48425ef4a7"
OK_LICENSES = ("creativecommons.org/publicdomain/zero", "creativecommons.org/licenses/by/")
API = "https://api.gbif.org/v1/occurrence/search"


def get_json(url):
    with urllib.request.urlopen(url, timeout=60) as r:
        return json.load(r)


def pick(taxon_key, per, exclude, year, pairs=False):
    chosen, observers, offset = [], {}, 0
    while len(chosen) < (2 * per if pairs else per) and offset < 1200:
        q = urllib.parse.urlencode([
            ("taxonKey", taxon_key), ("datasetKey", INAT), ("mediaType", "StillImage"),
            ("year", year), ("license", "CC0_1_0"), ("license", "CC_BY_4_0"),
            ("limit", 300), ("offset", offset)])
        d = get_json(API + "?" + q)
        for r in d["results"]:
            if r["key"] in exclude:
                continue
            who = r.get("recordedBy") or "?"
            if observers.get(who, 0) >= 2:
                continue
            media = [m for m in r.get("media", [])
                     if m.get("identifier", "").startswith("http")
                     and any(s in (m.get("license") or "") for s in OK_LICENSES)]
            if not media or (pairs and len(media) < 2):
                continue
            if pairs and media[0]["identifier"] == media[1]["identifier"]:
                continue
            m = media[0]
            item = {
                "occurrence": r["key"],
                "observation": r.get("references", ""),
                "date": (r.get("eventDate") or "")[:10],
                "photo": m.get("references", ""),
                "url": m["identifier"].replace("/original.", "/large."),
                "creator": m.get("creator") or m.get("rightsHolder") or who,
                "license": m.get("license", ""),
            }
            if pairs:
                # learning benchmark: photo 1 teaches the phone, photo 2 of the same plant tests it
                m2 = media[1]
                item2 = dict(item, photo=m2.get("references", ""),
                             url=m2["identifier"].replace("/original.", "/large."),
                             creator=m2.get("creator") or m2.get("rightsHolder") or who,
                             license=m2.get("license", ""))
                item["part"], item2["part"] = "a", "b"
                chosen.append(item)
                chosen.append(item2)
            else:
                chosen.append(item)
            observers[who] = observers.get(who, 0) + 1
            if len(chosen) >= (2 * per if pairs else per):
                break
        if d.get("endOfRecords"):
            break
        offset += 300
    return chosen


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pack", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--per", type=int, default=15)
    ap.add_argument("--year", default="2026")
    ap.add_argument("--exclude", help="text file, one GBIF occurrence id per line")
    ap.add_argument("--pairs", action="store_true",
                    help="learning benchmark: two photos of the same plant (<occ>_a.jpg teaches, <occ>_b.jpg tests)")
    a = ap.parse_args()

    exclude = set()
    if a.exclude:
        exclude = {int(x) for x in open(a.exclude).read().split() if x.strip()}
    keys = {}
    for line in open(a.pack, encoding="utf-8"):
        o = json.loads(line)
        if o["scientific"] in SPECIES:
            keys[o["scientific"]] = o["taxon_key"]

    rows = []
    for name in SPECIES:
        if name not in keys:
            print("skip (not in pack):", name, file=sys.stderr)
            continue
        got = pick(keys[name], a.per, exclude, a.year, a.pairs)
        print("%-28s %d" % (name, len(got)), file=sys.stderr)
        for g in got:
            g["species"] = name
            fname = "%d_%s.jpg" % (g["occurrence"], g["part"]) if a.pairs else "%d.jpg" % g["occurrence"]
            g["file"] = os.path.join("learn" if a.pairs else "eval", name, fname)
            rows.append(g)

    def fetch(g):
        path = os.path.join(a.out, g["file"])
        os.makedirs(os.path.dirname(path), exist_ok=True)
        if not os.path.exists(path):
            try:
                with urllib.request.urlopen(g["url"], timeout=60) as r:
                    data = r.read()
                with open(path, "wb") as f:
                    f.write(data)
            except Exception as e:  # noqa: BLE001
                print("fail", g["url"], e, file=sys.stderr)
                return None
        return g

    with cf.ThreadPoolExecutor(12) as ex:
        ok = [g for g in ex.map(fetch, rows) if g]

    cols = ["species", "occurrence", "date", "creator", "license", "photo", "observation", "file"]
    if a.pairs:
        cols.insert(2, "part")
    with open(os.path.join(a.out, "credits.csv"), "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=cols, extrasaction="ignore")
        w.writeheader()
        w.writerows(ok)
    with open(os.path.join(a.out, "ids.txt"), "w") as f:
        f.write("\n".join(sorted({str(g["occurrence"]) for g in ok})) + "\n")
    print(len(ok), "photos,", len({g["species"] for g in ok}), "species")


if __name__ == "__main__":
    main()
