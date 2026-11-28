"""Tune the learning-loop match gate (engine/PersonalMemory.java) on real photos.

1. Downloads up to 10 iNaturalist observations with 2+ photos per species via the GBIF API
   (the two photos of one observation stand in for "the same plant photographed again").
2. Embeds every photo with the app's on-device model, using the app's preprocessing
   (short side 255, center 224 crop, 3 crops averaged, RGB 0..1).
3. For each threshold pair (MIN_SIM, MIN_GAP) it reports:
   - recall / precision when a confirmed photo of the same plant is in memory
     (memory also holds one photo of every other species)
   - wrong-fire rate when the plant's species is NOT in memory

Usage:
  python calibrate.py --model ../../app/src/main/assets/models/flora_student_fp16.onnx \
      --pack ../../app/src/main/assets/packs/us-plantae --work work

Result on 2026-11-16 (380 photos, 19 species): MIN_SIM 0.85 / MIN_GAP 0.05 →
same plant: recall 0.41, precision 0.96; species not learned: wrong fire 0.039.
(Two photos of one iNaturalist observation are often different organs, e.g. flower vs leaf,
so recall for a real re-shot of the same plant is higher.)
"""
import argparse
import concurrent.futures as cf
import json
import os
import urllib.request

import numpy as np
import onnxruntime as ort
from PIL import Image

SPECIES = ["Zamioculcas zamiifolia", "Ficus benjamina", "Ficus elastica", "Epipremnum aureum",
           "Philodendron hederaceum", "Monstera deliciosa", "Dracaena trifasciata", "Chlorophytum comosum",
           "Crassula ovata", "Schefflera arboricola", "Taraxacum officinale", "Acer rubrum", "Acer saccharum",
           "Quercus rubra", "Quercus velutina", "Toxicodendron radicans", "Parthenocissus quinquefolia",
           "Rudbeckia hirta", "Echinacea purpurea", "Carissa macrocarpa"]
INAT_DATASET = "50c9509d-22c7-4a22-a47d-8c48425ef4a7"


def fetch(pack, work):
    rows = {}
    for line in open(os.path.join(pack, "species.jsonl"), encoding="utf-8"):
        o = json.loads(line)
        if o["scientific"] in SPECIES:
            rows[o["scientific"]] = o
    jobs = []
    for name in SPECIES:
        if name not in rows:
            continue
        o = rows[name]
        url = ("https://api.gbif.org/v1/occurrence/search?taxonKey=%d&mediaType=StillImage&datasetKey=%s&limit=60"
               % (o["taxon_key"], INAT_DATASET))
        d = json.load(urllib.request.urlopen(url, timeout=60))
        n = 0
        for r in d["results"]:
            imgs = [m["identifier"] for m in r.get("media", []) if m.get("identifier", "").startswith("http")]
            if len(imgs) < 2:
                continue
            for k, u in enumerate(imgs[:2]):
                jobs.append((o["row"], r["key"], k, u.replace("/original.", "/medium.")))
            n += 1
            if n >= 10:
                break
    os.makedirs(os.path.join(work, "img"), exist_ok=True)

    def get(j):
        row, occ, k, u = j
        fn = os.path.join(work, "img", "%d_%d_%d.jpg" % (row, occ, k))
        if not os.path.exists(fn):
            try:
                open(fn, "wb").write(urllib.request.urlopen(u, timeout=60).read())
            except Exception:
                return None
        return {"row": row, "occ": occ, "file": fn}

    with cf.ThreadPoolExecutor(16) as ex:
        return [x for x in ex.map(get, jobs) if x]


def _resize_crop(im):
    w, h = im.size
    if w <= h:
        nw, nh = 255, 255 * h // w
    else:
        nh, nw = 255, 255 * w // h
    im = im.resize((nw, nh), Image.BILINEAR)
    left, top = round((nw - 224) / 2), round((nh - 224) / 2)
    return np.asarray(im.crop((left, top, left + 224, top + 224)), dtype=np.float32).transpose(2, 0, 1) / 255


def _crops(im):
    w, h = im.size
    if w == h:
        return [_resize_crop(im)]
    s, span = min(w, h), max(w, h) - min(w, h)
    out = [_resize_crop(im)]
    for off in (0, span):
        box = (0, off, s, off + s) if w < h else (off, 0, off + s, s)
        out.append(_resize_crop(im.crop(box)))
    return out


def embed(model, items):
    sess = ort.InferenceSession(model, providers=["CPUExecutionProvider"])
    name = sess.get_inputs()[0].name
    out = []
    for it in items:
        im = Image.open(it["file"]).convert("RGB")
        es = []
        for x in _crops(im):
            e = sess.run(None, {name: x[None]})[0][0].astype(np.float64)
            es.append(e / np.linalg.norm(e))
        m = np.mean(es, 0)
        out.append(m / np.linalg.norm(m))
    return np.array(out)


def evaluate(items, emb):
    rows = np.array([i["row"] for i in items])
    occ = np.array([i["occ"] for i in items])
    sims = emb @ emb.T
    n = len(items)
    first = {}
    for j in range(n):
        first.setdefault(rows[j], j)
    for tau in (0.80, 0.85, 0.90):
        for gap in (0.0, 0.05, 0.10):
            fired = good = wrong = 0
            for i in range(n):
                for own in (True, False):
                    mem = [j for r, j in first.items() if r != rows[i]]
                    if own:
                        mem += [j for j in range(n) if occ[j] == occ[i] and j != i]
                    best = {}
                    for j in mem:
                        best[rows[j]] = max(best.get(rows[j], -1.0), sims[i, j])
                    ranked = sorted(best.items(), key=lambda x: -x[1])
                    c1, c2 = ranked[0][1], ranked[1][1] if len(ranked) > 1 else -1.0
                    if c1 >= tau and c1 - c2 >= gap:
                        if own:
                            fired += 1
                            good += ranked[0][0] == rows[i]
                        else:
                            wrong += 1
            print("MIN_SIM %.2f MIN_GAP %.2f | same plant: recall %.2f precision %.2f | not learned: wrong fire %.3f"
                  % (tau, gap, fired / n, good / max(fired, 1), wrong / n))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--pack", required=True)
    ap.add_argument("--work", default="work")
    a = ap.parse_args()
    items = fetch(a.pack, a.work)
    print(len(items), "photos")
    evaluate(items, embed(a.model, items))


if __name__ == "__main__":
    main()
