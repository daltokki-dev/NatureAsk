"""1단계: 팩에 넣을 종 목록을 만든다.

두 출처를 합친다.
  (가) 모델 기본 이름표(taxa_labels.json, 4,271종). 이 종들은 기본 이름표의
       임베딩을 그대로 쓴다(emb_source = "base").
  (나) 지역 GBIF 관찰 기록이 --min-records 건 이상인 종. (가)에 없는 종은
       텍스트 인코더로 새로 계산해야 한다(emb_source = "encode").

모든 종을 GBIF Backbone 의 정명(accepted) speciesKey 로 맞춘다. 이명은 정명으로
합쳐지므로 같은 종이 두 번 들어가지 않는다. 속·과 키와 한국어·영어 일반명도 붙인다.

예)
  python gbif_species.py --labels ../../models/taxa_labels.json \
      --country KR --kingdom-key 6 --min-records 10 \
      --out work/kr-plantae/species_all.jsonl
"""
import argparse
import collections
import concurrent.futures as cf
import json
import os

from common import gbif_get, log, write_jsonl

LANGS = {"kor": "ko", "eng": "en"}


def match_name(cache, name, kingdom):
    d = gbif_get(cache, "match", "/species/match",
                 {"name": name, "kingdom": kingdom, "strict": "false"})
    return d


def species_by_key(cache, key):
    return gbif_get(cache, "species", f"/species/{key}", {})


def vernaculars(cache, key, max_pages=5):
    out = collections.defaultdict(list)
    offset = 0
    for _ in range(max_pages):
        d = gbif_get(cache, "vern", f"/species/{key}/vernacularNames",
                     {"limit": 100, "offset": offset})
        for r in d.get("results", []):
            lang = LANGS.get(r.get("language"))
            name = (r.get("vernacularName") or "").strip()
            if lang and name:
                out[lang].append(name)
        if d.get("endOfRecords", True):
            break
        offset += 100
    return out


def pick_name(cands, lang):
    """여러 출처의 일반명 가운데 가장 많이 나온 것을 고른다.
    한국어는 한글이 들어간 이름만 쓴다(로마자 표기 'Sonamoo' 등 제외)."""
    if lang == "ko":
        cands = [c for c in cands if any("가" <= ch <= "힣" for ch in c)]
    if not cands:
        return None
    cnt = collections.Counter(c.strip() for c in cands)
    # 같은 이름의 대소문자 변형을 합친다.
    lower = collections.Counter()
    first = {}
    for n, c in cnt.items():
        k = n.lower()
        lower[k] += c
        first.setdefault(k, n)
    best = max(lower.items(), key=lambda kv: (kv[1], -len(kv[0])))[0]
    name = first[best]
    if lang == "en":
        name = name[0].upper() + name[1:]
    return name


def accepted_info(cache, rec):
    """match 결과나 species 레코드에서 정명 종 정보를 뽑는다. 종이 아니면 None."""
    key = rec.get("speciesKey")
    if not key:
        return None
    sp = species_by_key(cache, key)
    if sp.get("taxonomicStatus") not in (None, "ACCEPTED", "DOUBTFUL"):
        acc = sp.get("acceptedKey")
        if acc:
            sp = species_by_key(cache, acc)
    if sp.get("rank") != "SPECIES":
        return None
    return {
        "taxon_key": sp["key"],
        "scientific": sp.get("canonicalName") or sp.get("species"),
        "rank": "species",
        "genus_key": sp.get("genusKey"),
        "genus": sp.get("genus"),
        "family_key": sp.get("familyKey"),
        "family": sp.get("family"),
        "order": sp.get("order"),
        "kingdom": sp.get("kingdom"),
    }


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--labels", required=True, help="기본 이름표 taxa_labels.json")
    ap.add_argument("--country", required=True, help="ISO 국가 코드, 예: KR")
    ap.add_argument("--kingdom-key", type=int, default=6, help="GBIF 계 키(식물=6)")
    ap.add_argument("--kingdom", default="Plantae")
    ap.add_argument("--min-records", type=int, default=10)
    ap.add_argument("--max-new", type=int, default=0,
                    help="새로 계산할 종 수 상한(관찰 많은 순). 0 = 제한 없음")
    ap.add_argument("--cache", default="cache")
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    with open(args.labels, encoding="utf-8") as f:
        base = json.load(f)
    log(f"기본 이름표 {len(base)}종")

    # (가) 기본 이름표 학명 → GBIF 정명
    def do_base(i_lab):
        i, lab = i_lab
        m = match_name(args.cache, lab["scientific"], args.kingdom)
        info = accepted_info(args.cache, m) if m.get("matchType") != "NONE" else None
        return i, lab, m, info

    rows = {}
    unmatched = []
    with cf.ThreadPoolExecutor(args.workers) as ex:
        for n, (i, lab, m, info) in enumerate(ex.map(do_base, enumerate(base))):
            if n % 500 == 0:
                log(f"  기본 매칭 {n}/{len(base)}")
            if not info:
                unmatched.append(lab["scientific"])
                info = {"taxon_key": None, "scientific": lab["scientific"], "rank": "species",
                        "genus_key": None, "genus": lab["scientific"].split()[0],
                        "family_key": None, "family": None, "order": None,
                        "kingdom": args.kingdom}
            info["base_index"] = i
            info["emb_source"] = "base"
            info["match_type"] = m.get("matchType")
            k = info["taxon_key"] or f"unmatched:{i}"
            if k in rows:
                # 두 학명이 같은 정명으로 합쳐짐(이명). 첫 행만 남기고 기록한다.
                rows[k].setdefault("merged_base_index", []).append(i)
                continue
            rows[k] = info
    log(f"기본 이름표 매칭 실패 {len(unmatched)}종")

    # (나) 지역 관찰 기록 종
    facet = gbif_get(args.cache, "facet", "/occurrence/search",
                     {"country": args.country, "kingdomKey": args.kingdom_key,
                      "hasCoordinate": "true", "occurrenceStatus": "PRESENT",
                      "facet": "speciesKey", "facetLimit": 50000, "limit": 0})
    counts = {int(c["name"]): c["count"] for c in facet["facets"][0]["counts"]}
    regional = sorted((k for k, c in counts.items() if c >= args.min_records),
                      key=lambda k: -counts[k])
    log(f"{args.country} 관찰 {args.min_records}건 이상 {len(regional)}종")

    def do_reg(key):
        return key, accepted_info(args.cache, {"speciesKey": key})

    new = 0
    with cf.ThreadPoolExecutor(args.workers) as ex:
        for n, (key, info) in enumerate(ex.map(do_reg, regional)):
            if n % 500 == 0:
                log(f"  지역 종 {n}/{len(regional)}")
            if not info:
                continue
            k = info["taxon_key"]
            if k in rows:
                rows[k]["region_records"] = rows[k].get("region_records", 0) + counts[key]
                continue
            if args.max_new and new >= args.max_new:
                continue
            info["emb_source"] = "encode"
            info["region_records"] = counts[key]
            rows[k] = info
            new += 1
    log(f"새로 계산할 종 {new}종")

    # 기본 이름표 종의 지역 기록 수(정명 기준)
    for r in rows.values():
        if r["emb_source"] == "base" and r.get("taxon_key") in counts:
            r["region_records"] = max(r.get("region_records", 0), counts[r["taxon_key"]])

    # 일반명
    keys = [r["taxon_key"] for r in rows.values() if r.get("taxon_key")]

    def do_vern(key):
        return key, vernaculars(args.cache, key)

    names = {}
    with cf.ThreadPoolExecutor(args.workers) as ex:
        for n, (key, v) in enumerate(ex.map(do_vern, keys)):
            if n % 1000 == 0:
                log(f"  일반명 {n}/{len(keys)}")
            names[key] = {lang: pick_name(v.get(lang, []), lang) for lang in ("ko", "en")}

    out = []
    for r in rows.values():
        nm = names.get(r.get("taxon_key"), {})
        r["names"] = {k: v for k, v in nm.items() if v}
        r.setdefault("region_records", 0)
        r["protected"] = False   # 보호종 목록 연동 전(HANDOFF 참조)
        out.append(r)
    # 기본 이름표 순서를 먼저, 그다음 지역 종(관찰 많은 순)
    out.sort(key=lambda r: (0, r["base_index"]) if r["emb_source"] == "base"
             else (1, -r["region_records"]))
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    write_jsonl(args.out, out)
    with open(args.out + ".unmatched.txt", "w", encoding="utf-8") as f:
        f.write("\n".join(unmatched))
    ko = sum(1 for r in out if r["names"].get("ko"))
    log(f"완료: {len(out)}종 (base {sum(r['emb_source']=='base' for r in out)}, "
        f"encode {sum(r['emb_source']=='encode' for r in out)}), 한국어 이름 {ko}종 → {args.out}")


if __name__ == "__main__":
    main()
