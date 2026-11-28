"""직접 확보 대상 목록: 참조 사진이 부족해 참조 벡터를 만들지 못한 종(지역 기록 많은 순).

시드 답변자·동호회에 사진을 부탁할 우선순위로 쓴다(인수인계서 7장 초기 답변자 확보).

예)
  python ref_shortage.py --pack ../../app/src/main/assets/packs/kr-plantae --refs work/kr-plantae/refs \
      --out ../../docs/refs_shortage_kr.csv
"""
import argparse
import csv
import json
import os


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--pack", required=True)
    ap.add_argument("--refs", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    sp = [json.loads(l) for l in open(os.path.join(args.pack, "species.jsonl"), encoding="utf-8")]
    st = {}
    for l in open(os.path.join(args.refs, "status.jsonl"), encoding="utf-8"):
        r = json.loads(l)
        st[r["scientific"]] = r
    rows = []
    for s in sp:
        if s.get("ref_count", 0) > 0:
            continue
        r = st.get(s["scientific"])
        if r is None:
            continue                       # 이번 범위 밖(한국 기록 없는 외국 종)
        rows.append([s["scientific"], (s.get("names") or {}).get("ko") or "", s.get("family") or "",
                     s.get("region_records", 0), r.get("found", 0), r["status"], s.get("emb_source")])
    rows.sort(key=lambda x: -x[3])
    with open(args.out, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.writer(f)
        w.writerow(["학명", "한국어 이름", "과", "한국 관찰 기록 수", "확보한 CC0·CC BY 사진 수", "상태", "이름표 출처"])
        w.writerows(rows)
    print(f"직접 확보 대상 {len(rows)}종 → {args.out}")


if __name__ == "__main__":
    main()
