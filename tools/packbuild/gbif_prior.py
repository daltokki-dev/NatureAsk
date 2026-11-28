"""3단계: 출현 확률표의 원재료(격자 칸 × 월 × 종 관찰 수)를 GBIF 에서 모은다.

학습이 아니라 집계다. GBIF occurrence 검색의 speciesKey 패싯을 칸·월마다 한 번씩
호출한다(1도 격자 한국 = 48칸 × 12개월 = 576회).

결과: counts.npz
  counts   int32 [rows*cols, 12, n_species]   (species_all.jsonl 행 순서)
  grid     [lat0, lon0, grid_deg, rows, cols]

예)
  python gbif_prior.py --species work/kr-plantae/species_all.jsonl --country KR \
      --kingdom-key 6 --lat0 33 --lon0 124 --rows 6 --cols 8 --grid-deg 1.0 \
      --out work/kr-plantae/counts.npz
"""
import argparse
import concurrent.futures as cf

import numpy as np

from common import gbif_get, log, read_jsonl


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--species", required=True)
    ap.add_argument("--country", required=True)
    ap.add_argument("--kingdom-key", type=int, default=6)
    ap.add_argument("--lat0", type=float, required=True, help="격자 남쪽 경계")
    ap.add_argument("--lon0", type=float, required=True, help="격자 서쪽 경계")
    ap.add_argument("--rows", type=int, required=True)
    ap.add_argument("--cols", type=int, required=True)
    ap.add_argument("--grid-deg", type=float, default=1.0)
    ap.add_argument("--cache", default="cache")
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    rows = read_jsonl(args.species)
    key_to_row = {}
    for i, r in enumerate(rows):
        if r.get("taxon_key"):
            key_to_row[r["taxon_key"]] = i
    n = len(rows)
    ncell = args.rows * args.cols
    counts = np.zeros((ncell, 12, n), dtype=np.int32)

    jobs = [(c, m) for c in range(ncell) for m in range(12)]

    def fetch(job):
        c, m = job
        ry, cx = divmod(c, args.cols)
        la = args.lat0 + ry * args.grid_deg
        lo = args.lon0 + cx * args.grid_deg
        d = gbif_get(args.cache, "prior", "/occurrence/search", {
            "country": args.country, "kingdomKey": args.kingdom_key,
            "hasCoordinate": "true", "occurrenceStatus": "PRESENT",
            "decimalLatitude": f"{la},{la + args.grid_deg}",
            "decimalLongitude": f"{lo},{lo + args.grid_deg}",
            "month": m + 1, "facet": "speciesKey", "facetLimit": 50000, "limit": 0})
        fc = d.get("facets") or [{"counts": []}]
        return c, m, fc[0]["counts"], d.get("count", 0)

    total = 0
    unknown = 0
    with cf.ThreadPoolExecutor(args.workers) as ex:
        for k, (c, m, cs, cnt) in enumerate(ex.map(fetch, jobs)):
            if k % 48 == 0:
                log(f"  {k}/{len(jobs)}")
            total += cnt
            for e in cs:
                i = key_to_row.get(int(e["name"]))
                if i is None:
                    unknown += e["count"]
                    continue
                counts[c, m, i] += e["count"]
    log(f"관찰 {total:,}건 중 팩에 없는 종 {unknown:,}건")
    np.savez_compressed(args.out, counts=counts,
                        grid=np.array([args.lat0, args.lon0, args.grid_deg, args.rows, args.cols]))
    log(f"저장 → {args.out}")


if __name__ == "__main__":
    main()
