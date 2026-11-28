"""Build the species list for the US plant pack (hackathon build).

Inputs
  --kr-pack    the Korea pack folder (species.jsonl, text_table.f16.bin, details.jsonl)
  --us         species_all.jsonl from gbif_species.py --country US (all rows emb_source=encode)

What it does
  1) Keeps the global base species of the Korea pack (emb_source=base, popular species from the
     model's own label set) and gives them their US record counts.
  2) Adds US regional species that are not already there.
  3) Writes the reusable label vectors: every species already in the Korea pack keeps its vector
     (text label, mixed with reference photos where the Korea pack had them). Only the rest must be
     encoded with encode_text.py.
  4) Writes details.jsonl: Korea-pack links where known, otherwise the English Wikipedia title is the
     scientific name (Wikipedia redirects most scientific names).

Outputs (in --out)
  species_all.jsonl      merged list (all rows emb_source=encode, so build_pack reads vectors by taxon_key)
  to_encode.jsonl        rows that still need a text label vector
  kr_reuse.npy (+ .keys.json)
  details_src.jsonl      for build_pack --details

Example
  python us_merge.py --kr-pack ../../app/src/main/assets/packs/kr-plantae \
      --us work/us-plantae/species_all.jsonl --out work/us-plantae/merged
"""
import argparse
import json
import os

import numpy as np

from common import log, read_jsonl, write_jsonl


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--kr-pack", required=True)
    ap.add_argument("--us", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)

    kr = read_jsonl(os.path.join(args.kr_pack, "species.jsonl"))
    with open(os.path.join(args.kr_pack, "manifest.json"), encoding="utf-8") as f:
        dim = json.load(f)["model"]["embedding_dim"]
    tab = np.fromfile(os.path.join(args.kr_pack, "text_table.f16.bin"), dtype="<f2").reshape(len(kr), dim)
    us = read_jsonl(args.us)
    us_by_key = {r["taxon_key"]: r for r in us if r.get("taxon_key")}

    rows, keys = [], set()
    # 1) global base species
    for r in kr:
        if r.get("emb_source") != "base":
            continue
        k = r.get("taxon_key")
        if not k or k in keys:
            continue
        u = us_by_key.get(k)
        row = {kk: r.get(kk) for kk in ("taxon_key", "scientific", "rank", "genus_key", "genus",
                                       "family_key", "family", "order")}
        row.update({"names": {"en": (r.get("names") or {}).get("en")} if (r.get("names") or {}).get("en") else {},
                    "region_records": int(u.get("region_records", 0)) if u else 0,
                    "protected": False, "emb_source": "encode", "kingdom": "Plantae"})
        if u and u.get("names", {}).get("en") and not row["names"].get("en"):
            row["names"]["en"] = u["names"]["en"]
        rows.append(row)
        keys.add(k)
    n_base = len(rows)
    # 2) US regional species
    for r in us:
        k = r.get("taxon_key")
        if not k or k in keys:
            continue
        row = dict(r)
        row["names"] = {"en": r["names"]["en"]} if r.get("names", {}).get("en") else {}
        row["emb_source"] = "encode"
        row.pop("base_index", None)
        rows.append(row)
        keys.add(k)
    write_jsonl(os.path.join(args.out, "species_all.jsonl"), rows)

    # 3) reusable vectors
    kr_vec = {}
    for i, r in enumerate(kr):
        k = r.get("taxon_key")
        if k and k not in kr_vec:
            kr_vec[k] = tab[i].astype(np.float32)
    reuse_keys = [r["taxon_key"] for r in rows if r["taxon_key"] in kr_vec]
    np.save(os.path.join(args.out, "kr_reuse.npy"), np.stack([kr_vec[k] for k in reuse_keys]))
    with open(os.path.join(args.out, "kr_reuse.npy.keys.json"), "w") as f:
        json.dump(reuse_keys, f)
    to_encode = [r for r in rows if r["taxon_key"] not in kr_vec]
    write_jsonl(os.path.join(args.out, "to_encode.jsonl"), to_encode)

    # 4) details
    kr_det = {}
    p = os.path.join(args.kr_pack, "details.jsonl")
    if os.path.exists(p):
        for d in read_jsonl(p):
            kr_det[kr[d["row"]]["scientific"].lower()] = d
    n_kr_det = 0
    with open(os.path.join(args.out, "details_src.jsonl"), "w", encoding="utf-8") as f:
        for r in rows:
            d = kr_det.get(r["scientific"].lower())
            if d:
                n_kr_det += 1
                rec = {"scientific": r["scientific"], "wd": d.get("wd"),
                       "wiki": {"en": (d.get("wiki") or {}).get("en") or r["scientific"]},
                       "photos": d.get("photos", [])}
            else:
                rec = {"scientific": r["scientific"], "wd": None, "wiki": {"en": r["scientific"]}, "photos": []}
            f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")
    log(f"merged {len(rows)} species (base {n_base}, US regional {len(rows) - n_base}); "
        f"reuse Korea-pack vectors {len(reuse_keys)}, to encode {len(to_encode)}; Korea-pack details {n_kr_det}")


if __name__ == "__main__":
    main()
