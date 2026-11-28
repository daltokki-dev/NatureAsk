"""1-2단계(v06): 재배·실내 식물을 종 목록에 더한다.

왜: 팩의 종 목록(gbif_species.py)은 한국 '야생' 관찰 기록으로 만들었다. 그래서 벤자민·고무나무·다육 같은
실내·재배 식물이 빠져 있었고, 율마처럼 목록에 있어도 야생 기록이 0건이라 출현 확률에서 크게 깎였다.

두 출처를 합친다.
  (가) iNaturalist 한국 '재배(captive)' 관찰 종(약 2,100종, 관찰 수 포함). 응답은 cache/inat_captive 에 남긴다.
  (나) 국내 유통 실내·재배 식물 목록 data/cultivated_kr_curated.csv (학명, 한글 유통명).
학명은 모두 GBIF Backbone 정명으로 맞춘다(gbif_species.py 와 같은 규칙).

출력
  --out           species_all.jsonl 에 재배 표시를 더한 새 목록
                  - 이미 있는 종: cultivated=true, cultivated_records, 한글 이름이 없으면 유통명을 넣는다
                  - 새 종: emb_source="encode", cultivated=true. 기존 행 뒤에 붙인다(기존 행 번호가 바뀌지 않게)
  --out-encode    이름표를 새로 계산할 종만 모은 목록(encode_text.py --species 입력)

예)
  python cultivated_species.py --species work/kr-plantae/species_all.jsonl \
      --curated data/cultivated_kr_curated.csv --cache cache \
      --out work/kr-plantae/species_all_v06.jsonl --out-encode work/kr-plantae/cultivated_encode.jsonl
"""
import argparse
import concurrent.futures as cf
import csv
import json
import os
import time
import urllib.parse
import urllib.request

from common import USER_AGENT, log, read_jsonl, write_jsonl
from gbif_species import accepted_info, match_name, pick_name, vernaculars

INAT = "https://api.inaturalist.org/v1/observations/species_counts"
KOREA_PLACE_ID = 6891   # iNaturalist 'South Korea'


def inat_captive(cache_dir, place_id, max_pages=10):
    """[(학명, 관찰 수)] — 한국 재배 관찰 종(종 계급만)."""
    os.makedirs(os.path.join(cache_dir, "inat_captive"), exist_ok=True)
    out = []
    for page in range(1, max_pages + 1):
        p = os.path.join(cache_dir, "inat_captive", f"{place_id}_{page}.json")
        if os.path.exists(p):
            d = json.load(open(p, encoding="utf-8"))
        else:
            q = {"place_id": place_id, "captive": "true", "iconic_taxa": "Plantae",
                 "per_page": 500, "page": page}
            req = urllib.request.Request(INAT + "?" + urllib.parse.urlencode(q),
                                         headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=60) as r:
                d = json.loads(r.read())
            json.dump(d, open(p, "w", encoding="utf-8"))
            time.sleep(1.0)
        res = d.get("results", [])
        out += [(r["taxon"]["name"], r["count"]) for r in res if r["taxon"].get("rank") == "species"]
        if len(res) < 500:
            break
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--species", required=True)
    ap.add_argument("--curated", required=True)
    ap.add_argument("--cache", default="cache")
    ap.add_argument("--place-id", type=int, default=KOREA_PLACE_ID)
    ap.add_argument("--min-inat", type=int, default=1, help="iNaturalist 재배 관찰이 이 수 이상인 종만")
    ap.add_argument("--kingdom", default="Plantae")
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--out", required=True)
    ap.add_argument("--out-encode", required=True)
    args = ap.parse_args()

    rows = read_jsonl(args.species)
    by_key = {r["taxon_key"]: r for r in rows if r.get("taxon_key")}
    by_sci = {r["scientific"].lower(): r for r in rows}

    src = {}   # 원래 학명 → {"inat": n, "ko": 유통명, "group": ...}
    for name, n in inat_captive(args.cache, args.place_id):
        if n >= args.min_inat:
            src.setdefault(name, {})["inat"] = n
    n_inat = len(src)
    with open(args.curated, encoding="utf-8") as f:
        for r in csv.DictReader(l for l in f if not l.startswith("#")):
            s = src.setdefault(r["scientific"].strip(), {})
            s["ko"] = r["ko"].strip()
            s["group"] = r.get("group", "").strip()
            s["curated"] = True
    log(f"iNaturalist 한국 재배 {n_inat}종 + 유통 목록 → 후보 {len(src)}개")

    def do(name):
        m = match_name(args.cache, name, args.kingdom)
        info = accepted_info(args.cache, m) if m.get("matchType") != "NONE" else None
        return name, info

    matched, failed = {}, []
    with cf.ThreadPoolExecutor(args.workers) as ex:
        for name, info in ex.map(do, sorted(src)):
            if not info or info.get("kingdom") not in (None, args.kingdom):
                failed.append(name)
                continue
            k = info["taxon_key"]
            m = matched.setdefault(k, {"info": info, "inat": 0, "ko": None, "curated": False, "from": []})
            m["inat"] += src[name].get("inat", 0)
            m["from"].append(name)
            if src[name].get("ko") and not m["ko"]:
                m["ko"] = src[name]["ko"]
            m["curated"] |= bool(src[name].get("curated"))
    log(f"GBIF 정명 {len(matched)}종, 맞추지 못함 {len(failed)}: {failed[:20]}")

    flagged = added = ko_added = 0
    new_rows = []
    for k, m in matched.items():
        info = m["info"]
        r = by_key.get(k) or by_sci.get(info["scientific"].lower())
        if r is not None:
            r["cultivated"] = True
            r["cultivated_records"] = int(m["inat"])
            if m["ko"] and not r.get("names", {}).get("ko"):
                r.setdefault("names", {})["ko"] = m["ko"]
                ko_added += 1
            flagged += 1
            continue
        info = dict(info)
        info.update({"emb_source": "encode", "region_records": 0, "protected": False,
                     "cultivated": True, "cultivated_records": int(m["inat"]),
                     "cultivated_source": "curated" if m["curated"] else "inat_captive"})
        new_rows.append((info, m["ko"]))
        added += 1

    # 새 종 일반명: 유통명 우선, 없으면 GBIF 일반명
    def do_vern(item):
        info, ko = item
        v = vernaculars(args.cache, info["taxon_key"])
        names = {lang: pick_name(v.get(lang, []), lang) for lang in ("ko", "en")}
        if ko:
            names["ko"] = ko
        info["names"] = {a: b for a, b in names.items() if b}
        return info

    with cf.ThreadPoolExecutor(args.workers) as ex:
        new_infos = list(ex.map(do_vern, new_rows))
    new_infos.sort(key=lambda r: (-r["cultivated_records"], r["scientific"]))

    out = rows + new_infos
    write_jsonl(args.out, out)
    write_jsonl(args.out_encode, new_infos)
    with open(args.out + ".unmatched_cultivated.txt", "w", encoding="utf-8") as f:
        f.write("\n".join(failed))
    ko_new = sum(1 for r in new_infos if r["names"].get("ko"))
    log(f"완료: 기존 종에 재배 표시 {flagged}종(한글 이름 보충 {ko_added}), 새 종 {added}종"
        f"(한글 이름 {ko_new}) → {args.out}")


if __name__ == "__main__":
    main()
