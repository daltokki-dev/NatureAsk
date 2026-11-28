"""참조 벡터를 섞었을 때의 간이 평가(팩 파일을 바꾸지 않고 메모리에서만).

poc/evaluate.py 가 남긴 사진 임베딩(embeddings.npz)과 labels.csv 를 쓴다. 섞는 비율 여러 개를 한 번에 비교한다.

예)
  python ref_eval.py --pack ../../app/src/main/assets/packs/kr-plantae --refs work/kr-plantae/refs \
      --embeddings ../../work/report_smoke/embeddings.npz --labels ../../work/smoke_kr/labels.csv \
      --weights 1.0,0.8,0.7,0.6,0.5
"""
import argparse
import csv
import json
import os
import sys

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "poc"))
import natureask_core as core  # noqa: E402
import refmix  # noqa: E402


def evaluate(pack, cfg, emb, labels):
    res, by = [], {"base": [0, 0, 0], "encode": [0, 0, 0]}
    for l in labels:
        e = emb[l["file"]]
        cell = core.cell_index(pack["prior"], float(l["lat"]), float(l["lon"]))
        r = core.identify(pack, e, cell, int(l["month"] or 0), cfg)
        res.append(r)
        row = pack["by_name"].get(l["scientific"].lower())
        if row is None:
            continue
        b = by[pack["species"][row].get("emb_source", "base")]
        b[0] += r["candidates"][0][0] == row
        b[1] += row in [c[0] for c in r["candidates"][:3]]
        b[2] += 1
    m = core.metrics(pack, res, [l["scientific"] for l in labels])
    return m, by, res


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--pack", required=True)
    ap.add_argument("--refs", required=True)
    ap.add_argument("--embeddings", required=True)
    ap.add_argument("--labels", required=True)
    ap.add_argument("--weights", default="1.0,0.8,0.7,0.6,0.5")
    ap.add_argument("--min", type=int, default=5)
    ap.add_argument("--json")
    args = ap.parse_args()

    pack = core.load_pack(args.pack)
    cfg = core.config_of(pack["manifest"])
    z = np.load(args.embeddings)
    emb = dict(zip(z["files"].tolist(), z["emb"]))
    labels = [r for r in csv.DictReader(open(args.labels, encoding="utf-8-sig")) if r["file"] in emb]
    refs, status = refmix.load_refs(args.refs)
    base_table = pack["table"]
    out = []
    for w in [float(x) for x in args.weights.split(",")]:
        t, used, _ = refmix.mix_table(base_table, pack["species"], refs, w, args.min)
        pack["table"] = t
        m, by, res = evaluate(pack, cfg, emb, labels)
        # 정답 종에 참조 벡터가 있었는지 나눠서 본다
        rec = {"w_text": w, "species_with_refs": int((used > 0).sum()), "top1": m["top1_acc"],
               "top3": m["top3_acc"], "coverage": m["answer_coverage"], "precision": m["answer_precision"],
               "base_top1": by["base"][0] / max(by["base"][2], 1), "encode_top1": by["encode"][0] / max(by["encode"][2], 1),
               "encode_top3": by["encode"][1] / max(by["encode"][2], 1)}
        out.append(rec)
        print(f"w_text={w:.2f} 참조종 {rec['species_with_refs']:5d} | 1순위 {rec['top1']*100:5.1f}% "
              f"3순위 {rec['top3']*100:5.1f}% | 학습종 {rec['base_top1']*100:5.1f}% "
              f"추가종 {rec['encode_top1']*100:5.1f}%/{rec['encode_top3']*100:5.1f}% | "
              f"즉답 {rec['coverage']*100:5.1f}% 정확 {rec['precision']*100:5.1f}%", flush=True)
    pack["table"] = base_table
    if args.json:
        json.dump(out, open(args.json, "w"), indent=1)


if __name__ == "__main__":
    main()
