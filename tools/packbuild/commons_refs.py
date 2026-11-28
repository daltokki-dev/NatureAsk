"""v07: 위키미디어 공용의 품종·재배 분류 사진으로 참조 사진 폴더를 만든다(ref_collect.py 와 같은 구조).

왜: iNaturalist 에는 한국 율마(Cupressus macrocarpa 'Goldcrest') 재배 관찰이 3건뿐이다. 율마 참조 사진이 야생
몬터레이사이프러스뿐이라 화분 율마를 10~35위로 판별했다. 공용의 'Goldcrest' 분류 사진을 더하면 1~2위.

라이선스: CC0, CC BY(버전 무관), 퍼블릭 도메인만 쓴다. CC BY-SA·GFDL·NC 는 건너뛴다.
출처는 photos.jsonl(촬영자·라이선스·파일 페이지)로 남기고 build_pack --attribution 에 합쳐진다.

예)
  python commons_refs.py --pack <팩> --list data/commons_cultivars.csv \
      --model ../../model_asset_pack/src/main/assets/models/bioclip2_vitl14_int8.onnx --out work/kr-plantae/refs_commons_b2
"""
import argparse
import csv
import io
import json
import os
import re
import sys
import time
import urllib.parse
import urllib.error
import urllib.request

import numpy as np

from common import log

# 위키미디어는 User-Agent 에 연락처가 없으면 요청을 막는다(429). 앱과 같은 스토어 주소를 쓴다.
USER_AGENT = ("NatureAsk-packbuild/1.0 "
              "(https://play.google.com/store/apps/details?id=aromisoft.android.product.speciesid)")

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "poc"))
import natureask_core as core  # noqa: E402

API = "https://commons.wikimedia.org/w/api.php"
OK_LICENSE = re.compile(r"^(cc0|cc[ -]by(?![ -]?(sa|nc|nd))[ -]?[\d.]*|public domain|pd.*)$", re.I)


def fetch(url, tries=4):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code != 429 or i == tries - 1:
                raise
            time.sleep(3 * (i + 1))


def get(params):
    return json.loads(fetch(API + "?" + urllib.parse.urlencode(params)))


def files_in(category, limit=60):
    d = get({"action": "query", "format": "json", "generator": "categorymembers",
             "gcmtitle": "Category:" + category, "gcmtype": "file", "gcmlimit": limit,
             "prop": "imageinfo", "iiprop": "url|extmetadata", "iiurlwidth": 500})   # 위키미디어 표준 썸네일 폭(임의 폭은 429)
    out = []
    for p in (d.get("query", {}).get("pages", {}) or {}).values():
        ii = (p.get("imageinfo") or [{}])[0]
        md = ii.get("extmetadata", {})
        lic = re.sub("<[^>]+>", "", md.get("LicenseShortName", {}).get("value", "")).strip()
        artist = re.sub("<[^>]+>", "", md.get("Artist", {}).get("value", "")).strip()
        out.append({"title": p["title"], "url": ii.get("thumburl") or ii.get("url"), "license": lic,
                    "user": artist[:120], "page": ii.get("descriptionurl")})
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--pack", required=True)
    ap.add_argument("--list", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    sp = {json.loads(l)["scientific"].lower(): json.loads(l)["row"]
          for l in open(os.path.join(args.pack, "species.jsonl"), encoding="utf-8")}
    enc = core.Encoder(args.model, 2)
    os.makedirs(os.path.join(args.out, "emb"), exist_ok=True)
    fs = open(os.path.join(args.out, "status.jsonl"), "w", encoding="utf-8")
    fp = open(os.path.join(args.out, "photos.jsonl"), "w", encoding="utf-8")
    with open(args.list, encoding="utf-8") as f:
        rows = list(csv.DictReader(l for l in f if not l.startswith("#")))
    for r in rows:
        row = sp.get(r["scientific"].lower())
        if row is None:
            log(f"팩에 없는 종: {r['scientific']}")
            continue
        es, metas = [], []
        for x in files_in(r["category"]):
            if not OK_LICENSE.match(x["license"] or "") or not x["url"]:
                continue
            try:
                b = fetch(x["url"])
                from PIL import Image
                es.append(enc.encode(core.preprocess(Image.open(io.BytesIO(b)))))
                metas.append({"photo_id": x["title"], "observation_id": None, "user": x["user"],
                              "license": x["license"], "url": x["url"], "page": x["page"], "row": row,
                              "source": "commons"})
            except Exception as e:
                log(f"  건너뜀 {x['title']}: {e}")
            time.sleep(1.0)
        st = {"row": row, "scientific": r["scientific"], "status": "ok" if es else "none", "n": len(es),
              "source": "commons:" + r["category"]}
        if es:
            np.save(os.path.join(args.out, "emb", f"{row}.npy"), np.stack(es).astype(np.float16))
            for m in metas:
                fp.write(json.dumps(m, ensure_ascii=False) + "\n")
        fs.write(json.dumps(st, ensure_ascii=False) + "\n")
        log(f"{r['scientific']} ← {r['category']}: {len(es)}장")
    fs.close()
    fp.close()


if __name__ == "__main__":
    main()
