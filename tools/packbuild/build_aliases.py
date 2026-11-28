"""v10 다른 이름 목록 만들기.

  data/trade_names.csv      영어 일반명·유통명·품종명(v07)
  data/name_aliases_ko.csv  한국어 별명·다른 표기, 서버 '이름 연결' 결과를 옮겨 적은 것
→ app/src/main/assets/names/aliases.tsv      앱 이름 검색용 (학명<TAB>이름|이름…)
→ server/natureask/inc/species_kr-plantae.json  서버 관리 화면 '이름 연결' 검색용(팩 종 목록 + 다른 이름)

팩에 없는 학명은 건너뛰고 알려 준다. 팩을 다시 만들지 않아도 된다(앱 업데이트·서버 파일 교체로 반영).

  python build_aliases.py --pack ../../app/src/main/assets/packs/kr-plantae
"""
import argparse
import csv
import json
import os
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))


def read_csv(path, col):
    out = {}
    with open(path, encoding="utf-8-sig") as f:
        for row in csv.reader(f):
            if row:
                row[0] = row[0].lstrip("\ufeff")
            if not row or row[0].startswith("#") or row[0] == "scientific" or len(row) <= col:
                continue
            names = [x.strip() for x in row[col].split("|") if x.strip()]
            out.setdefault(row[0].strip(), []).extend(names)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pack", default=os.path.join(ROOT, "app/src/main/assets/packs/kr-plantae"))
    ap.add_argument("--app-out", default=os.path.join(ROOT, "app/src/main/assets/names/aliases.tsv"))
    ap.add_argument("--server-out", default=os.path.join(ROOT, "server/natureask/inc/species_kr-plantae.json"))
    args = ap.parse_args()
    species = [json.loads(l) for l in open(os.path.join(args.pack, "species.jsonl"), encoding="utf-8")]
    by_sci = {s["scientific"].lower(): s for s in species}
    data = os.path.join(os.path.dirname(__file__), "data")
    aliases = {}
    for path, col in ((os.path.join(data, "trade_names.csv"), 1), (os.path.join(data, "name_aliases_ko.csv"), 1)):
        for sci, names in read_csv(path, col).items():
            if sci.lower() not in by_sci:
                print(f"팩에 없는 학명, 건너뜀: {sci}", file=sys.stderr)
                continue
            key = by_sci[sci.lower()]["scientific"]
            cur = aliases.setdefault(key, [])
            for n in names:
                if n not in cur:
                    cur.append(n)
    os.makedirs(os.path.dirname(args.app_out), exist_ok=True)
    with open(args.app_out, "w", encoding="utf-8") as f:
        f.write("# NatureAsk 다른 이름(tools/packbuild/build_aliases.py 가 만든다). 학명<TAB>이름|이름\n")
        for sci in sorted(aliases):
            f.write(sci + "\t" + "|".join(aliases[sci]) + "\n")
    out = []
    for s in species:
        names = s.get("names") or {}
        out.append({"key": s.get("taxon_key") or 0, "sci": s["scientific"], "ko": names.get("ko") or "",
                    "en": names.get("en") or "", "genus": s.get("genus") or "", "genus_key": s.get("genus_key") or 0,
                    "family": s.get("family") or "", "family_key": s.get("family_key") or 0,
                    "alias": aliases.get(s["scientific"], [])})
    os.makedirs(os.path.dirname(args.server_out), exist_ok=True)
    with open(args.server_out, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    print(f"다른 이름 {len(aliases)}종 → {args.app_out}")
    print(f"서버 종 목록 {len(out)}종 → {args.server_out} ({os.path.getsize(args.server_out) // 1024}KB)")


if __name__ == "__main__":
    main()
