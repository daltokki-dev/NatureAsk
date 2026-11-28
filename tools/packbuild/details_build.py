"""상세 화면용 연결 자료(details.jsonl)를 만든다. v04, 1차 온라인판.

앱은 판별 후 후보를 누르면 이 자료로 위키백과 글과 같은 종 사진을 인터넷에서 불러온다.
팩에는 글과 사진이 아니라 '어디서 불러올지'만 들어간다(종당 수백 바이트).

  1) 위키데이터 SPARQL: GBIF taxonKey(P846) → 위키데이터 항목, 한국어·영어 위키백과 문서 제목, 대표 사진(P18)
  2) 참조 사진(ref_collect.py 결과 중 거르기를 통과한 사진) → iNaturalist API 로 사진 주소 확인(관찰 200개씩)
  3) 참조 사진이 없는 종은 위키미디어 공용 대표 사진으로 보충. 라이선스·작성자를 Commons API 로 받는다.
     비상업(NC) 조건 사진은 쓰지 않는다(공용에는 원래 없지만 확인한다).

출력 한 줄 예:
  {"row": 4253, "wd": "Q1044186", "wiki": {"ko": "소나무", "en": "Pinus densiflora"},
   "photos": [{"url": "...", "by": "re_nebel", "license": "CC BY", "src": "inaturalist", "page": "..."}]}

예)
  python details_build.py --pack ../../app/src/main/assets/packs/kr-plantae --refs work/kr-plantae/refs \
      --out work/kr-plantae/details.jsonl
"""
import argparse
import html
import json
import os
import re
import sys
import time
import urllib.parse
import urllib.request

import refmix

UA = {"User-Agent": "NatureAsk-packbuild/1.0 (aromisoft)"}
MAX_PHOTOS = 5


def http_json(url, data=None, headers=None, tries=6):
    h = dict(UA)
    if headers:
        h.update(headers)
    delay = 3
    for a in range(tries):
        try:
            req = urllib.request.Request(url, data=data, headers=h)
            with urllib.request.urlopen(req, timeout=120) as r:
                return json.loads(r.read())
        except Exception as e:
            if a == tries - 1:
                raise
            ra = getattr(e, "headers", None) and e.headers.get("Retry-After")
            time.sleep(int(ra) if ra and str(ra).isdigit() else delay)
            delay = min(delay * 2, 120)


def sparql(keys):
    q = ("SELECT ?gbif ?item ?ko ?en ?img WHERE { VALUES ?gbif {" + " ".join(f'"{k}"' for k in keys) + "} "
         "?item wdt:P846 ?gbif . "
         "OPTIONAL{?ko schema:about ?item; schema:isPartOf <https://ko.wikipedia.org/>} "
         "OPTIONAL{?en schema:about ?item; schema:isPartOf <https://en.wikipedia.org/>} "
         "OPTIONAL{?item wdt:P18 ?img} }")
    d = http_json("https://query.wikidata.org/sparql", data=urllib.parse.urlencode({"query": q}).encode(),
                  headers={"Accept": "application/sparql-results+json",
                           "Content-Type": "application/x-www-form-urlencoded"})
    out = {}
    for b in d["results"]["bindings"]:
        k = int(b["gbif"]["value"])
        if k in out:          # 같은 GBIF 키에 항목이 여럿이면 첫 항목
            continue
        def title(u):
            return urllib.parse.unquote(u.rsplit("/wiki/", 1)[1]).replace("_", " ") if u else None
        img = b.get("img", {}).get("value")
        out[k] = {"wd": b["item"]["value"].rsplit("/", 1)[1],
                  "ko": title(b.get("ko", {}).get("value")), "en": title(b.get("en", {}).get("value")),
                  "img": urllib.parse.unquote(img.rsplit("/", 1)[1]) if img and img.startswith("http") else None}
    return out


def strip_html(s):
    return html.unescape(re.sub(r"<[^>]+>", "", s or "")).strip()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--pack", required=True)
    ap.add_argument("--refs", required=True, nargs="+", help="참조 사진 폴더(여러 개 가능, 앞 폴더 우선)")
    ap.add_argument("--existing", help="v06: 이미 만든 details.jsonl. 여기 있는 학명은 다시 받지 않고 그대로 합친다")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    sp = [json.loads(l) for l in open(os.path.join(args.pack, "species.jsonl"), encoding="utf-8")]
    old = {}
    if args.existing:
        for l in open(args.existing, encoding="utf-8"):
            r = json.loads(l)
            old[r["scientific"].lower()] = r
        sp = [s for s in sp if s["scientific"].lower() not in old]
        print(f"  기존 자료 {len(old)}종은 그대로, 새로 받을 종 {len(sp)}", file=sys.stderr, flush=True)
    keys = [s["taxon_key"] for s in sp if s.get("taxon_key")]

    # 1) 위키데이터
    wd = {}
    for i in range(0, len(keys), 300):
        wd.update(sparql(keys[i:i + 300]))
        print(f"  위키데이터 {min(i + 300, len(keys))}/{len(keys)}", file=sys.stderr, flush=True)
        time.sleep(1.5)

    # 2) 참조 사진(거르기 통과분)
    refs = {}
    for rd in args.refs:
        r_d, _ = refmix.load_refs(rd)
        for k, v in r_d.items():
            refs.setdefault(k, v)
    photos = {}
    obs_ids = []
    for s in sp:
        r = refs.get(s["scientific"])
        if r is None:
            continue
        p, kept = refmix.prototype(r[0], 5)
        if p is None:
            continue
        sel = [r[1][j] for j in kept if j < len(r[1])][:MAX_PHOTOS]
        photos[s["row"]] = sel
        obs_ids += [m["observation_id"] for m in sel]
    urls = {}
    for i in range(0, len(obs_ids), 200):
        d = http_json("https://api.inaturalist.org/v1/observations?" + urllib.parse.urlencode(
            {"id": ",".join(str(x) for x in obs_ids[i:i + 200]), "per_page": 200}))
        for o in d.get("results", []):
            for ph in o.get("photos", []):
                if ph.get("url"):
                    urls[ph["id"]] = ph["url"].replace("/square.", "/medium.")
        print(f"  iNaturalist 사진 주소 {min(i + 200, len(obs_ids))}/{len(obs_ids)}", file=sys.stderr, flush=True)
        time.sleep(1.0)

    # 3) Commons 대표 사진(참조 사진이 없는 종)
    need = {s["row"]: wd[s["taxon_key"]]["img"] for s in sp
            if s["row"] not in photos and s.get("taxon_key") in wd and wd[s["taxon_key"]]["img"]}
    commons = {}
    files = sorted(set(need.values()))
    for i in range(0, len(files), 50):
        d = http_json("https://commons.wikimedia.org/w/api.php?" + urllib.parse.urlencode({
            "action": "query", "titles": "|".join("File:" + f for f in files[i:i + 50]), "prop": "imageinfo",
            "iiprop": "url|extmetadata", "iiurlwidth": 500, "format": "json", "formatversion": 2}))
        norm = {n["to"]: n["from"] for n in d.get("query", {}).get("normalized", [])}
        for pg in d.get("query", {}).get("pages", []):
            ii = (pg.get("imageinfo") or [None])[0]
            if not ii:
                continue
            md = ii.get("extmetadata", {})
            lic = strip_html(md.get("LicenseShortName", {}).get("value"))
            if "NC" in lic.upper().replace("-", " ").split():
                continue
            name = norm.get(pg["title"], pg["title"])[5:]
            commons[name] = {"url": ii.get("thumburl") or ii.get("url"), "license": lic or "see page",
                             "by": strip_html(md.get("Artist", {}).get("value"))[:80] or "Wikimedia Commons",
                             "src": "commons", "page": ii.get("descriptionurl")}
        print(f"  Commons {min(i + 50, len(files))}/{len(files)}", file=sys.stderr, flush=True)
        time.sleep(0.5)

    n_wiki = n_ph = 0
    with open(args.out, "w", encoding="utf-8") as f:
        for r in old.values():
            f.write(json.dumps(r, ensure_ascii=False, separators=(",", ":")) + "\n")
        for s in sp:
            w = wd.get(s.get("taxon_key")) or {}
            rec = {"row": s["row"], "scientific": s["scientific"], "wd": w.get("wd"), "wiki": {k: w.get(k) for k in ("ko", "en") if w.get(k)},
                   "photos": []}
            for m in photos.get(s["row"], []):
                u = urls.get(m["photo_id"])
                if u:
                    rec["photos"].append({"url": u, "by": m["user"], "license": m["license"].upper().replace("CC-", "CC "),
                                          "src": "inaturalist",
                                          "page": f"https://www.inaturalist.org/photos/{m['photo_id']}"})
            if not rec["photos"] and s["row"] in need and need[s["row"]] in commons:
                rec["photos"].append(commons[need[s["row"]]])
            n_wiki += bool(rec["wiki"])
            n_ph += bool(rec["photos"])
            f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")
    print(f"완료: {len(sp)}종 중 위키백과 연결 {n_wiki}, 사진 {n_ph} → {args.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
