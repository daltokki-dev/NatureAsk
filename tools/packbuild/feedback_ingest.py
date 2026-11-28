"""v08: 앱에서 내보낸 학습 자료(natureask-feedback zip)를 팩 만들기·평가 자료로 바꾼다.

앱 메뉴 '학습 자료 내보내기'로 받은 zip 들을 모아 실행한다. 같은 기록이 여러 zip 에 있으면 나중 것을 쓴다
(사용자가 답을 바꿨을 수 있으므로).

출력(--out):
  labels_all.csv   모든 기록 한 줄씩(사용자 정답, AI 답, 두 후보 답, 팩에 있는지)
  report.md        사용자 정답 기준 AI 정답률, 두 후보 답 적중률, 자주 헷갈린 쌍, 목록에 없는 이름(유통명 후보)
  eval/            평가용(poc/evaluate.py --data): labels.csv(file,scientific,lat,lon,month,label_source) + photos/
  refs/            --model 을 주면 참조 사진 폴더(ref_collect 와 같은 구조). build_pack.py --refs ... --refs-merge 에 더한다

학습·평가 분리: 기록 ID 의 해시로 --holdout 비율만큼을 평가(eval)로만 보내고, 나머지만 refs 로 보낸다.
같은 사진이 참조와 평가에 함께 들어가면 정확도가 부풀려지기 때문이다. 같은 설치본(install)의 기록은
한쪽으로만 가게 할 수도 있다(--split-by install): 한 사람이 같은 화분을 여러 번 찍는 경우.

사용자 정답의 신뢰도: 기본은 pair·detail·search·confirm·community 를 쓰고, text(목록에 없는 이름)·none(모름)은
보고서에만 남긴다. --sources 로 바꾼다.
v09: 서버 관리 화면 '내보내기'로 받은 zip 도 같은 형식이다. 해결된 질문은 community(서로 다른 두 사람 이상 일치),
정답 선택 업로드는 앱의 출처 그대로 들어 있다.

예)
  python feedback_ingest.py --in inbox/*.zip --pack ../../app/src/main/assets/packs/kr-plantae --out work/feedback
  python feedback_ingest.py --in inbox/*.zip --pack ../../model_asset_pack/src/main/assets/packs_large/kr-plantae \\
      --model ../../model_asset_pack/src/main/assets/models/bioclip2_vitl14_int8.onnx --out work/feedback_b2
  # 팩에 더하기: build_pack.py ... --refs work/kr-plantae/refs_b2 ... work/feedback_b2/refs --refs-merge
"""
import argparse
import collections
import csv
import glob
import hashlib
import io
import json
import os
import sys
import zipfile

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "poc"))
import natureask_core as core  # noqa: E402

FORMAT = "natureask-feedback"
DEFAULT_SOURCES = ("pair", "detail", "search", "confirm", "community")


def log(*a):
    print(*a, file=sys.stderr, flush=True)


def read_zips(paths):
    """{기록 id: (기록, zip 경로, manifest)}. 나중 export 가 앞의 것을 덮는다."""
    recs = {}
    order = []
    for p in paths:
        with zipfile.ZipFile(p) as z:
            names = set(z.namelist())
            if "manifest.json" not in names or "labels.jsonl" not in names:
                log(f"건너뜀(형식 아님): {p}")
                continue
            m = json.loads(z.read("manifest.json").decode("utf-8"))
            if m.get("format") != FORMAT or int(m.get("format_version", 0)) > 1:
                log(f"건너뜀(모르는 형식 {m.get('format')} {m.get('format_version')}): {p}")
                continue
            order.append((m.get("exported_at", 0), p, m))
    for _, p, m in sorted(order, key=lambda t: t[0]):
        with zipfile.ZipFile(p) as z:
            for line in z.read("labels.jsonl").decode("utf-8").splitlines():
                if line.strip():
                    r = json.loads(line)
                    recs[r["id"]] = (r, p, m)
    return recs


def cell_center(prior, cell):
    if prior is None or cell is None or cell < 0:
        return "", ""
    ry, cx = divmod(int(cell), prior["cols"])
    lat = prior["lat0"] + (ry + 0.5) * prior["deg"]
    lon = prior["lon0"] + (cx + 0.5) * prior["deg"]
    return f"{lat:.4f}", f"{lon:.4f}"


def is_holdout(key, frac):
    h = int(hashlib.sha1(key.encode("utf-8")).hexdigest()[:8], 16) / 0xFFFFFFFF
    return h < frac


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--in", dest="inputs", nargs="+", required=True, help="내보낸 zip 들(glob 가능)")
    ap.add_argument("--pack", required=True, help="학명·행을 맞출 팩(지역·월 칸 중심 좌표도 여기서)")
    ap.add_argument("--out", required=True)
    ap.add_argument("--model", help="주면 refs/ 를 만든다(이 모델로 사진 임베딩)")
    ap.add_argument("--threads", type=int, default=0)
    ap.add_argument("--holdout", type=float, default=0.2, help="평가로만 보낼 비율(0~1)")
    ap.add_argument("--split-by", choices=("record", "install"), default="record")
    ap.add_argument("--sources", default=",".join(DEFAULT_SOURCES),
                    help="정답으로 믿을 출처(pair,detail,search,confirm,text)")
    args = ap.parse_args()

    paths = sorted({p for g in args.inputs for p in glob.glob(g)})
    recs = read_zips(paths)
    log(f"zip {len(paths)}개, 기록 {len(recs)}건")
    pack = core.load_pack(args.pack)
    by_name = pack["by_name"]
    sources = {s.strip() for s in args.sources.split(",") if s.strip()}
    crops = pack["manifest"].get("scoring", {}).get("crops", 1)

    os.makedirs(os.path.join(args.out, "eval", "photos"), exist_ok=True)
    rows = []
    stats = collections.Counter()
    confused = collections.Counter()
    free_text = collections.Counter()
    not_in_pack = collections.Counter()
    train = []       # (기록 id, 학명, [(zip, 사진 경로)])
    eval_rows = []
    pair_n = pair_hit = 0
    ai_n = ai_ok = 0

    for rid, (r, zp, m) in sorted(recs.items()):
        label = r.get("label") or {}
        src = label.get("source")
        sci = label.get("scientific")
        ai = r.get("ai") or {}
        cands = ai.get("candidates") or []
        top1 = cands[0].get("scientific") if cands else None
        pair = ai.get("pair")
        stats[f"source:{src or 'disputed_only'}"] += 1
        # v10 서버: community_text = 목록 밖 이름으로 확정, community_group = 속·과로 확정(label.rank).
        #           연결된 이름으로 확정된 community 는 label.text 에 적힌 이름이 함께 온다.
        if src in ("text", "community_text") and label.get("text"):
            free_text[label["text"].strip()] += 1
        in_pack = bool(sci) and sci.lower() in by_name and not label.get("rank")
        if sci and not in_pack and not label.get("rank"):
            not_in_pack[sci] += 1
        trusted = src in sources and in_pack
        if trusted:
            # AI 1위가 사용자 정답과 같은가(같은 팩 버전의 기록만 학명이 있다)
            if top1:
                ai_n += 1
                ai_ok += int(top1.lower() == sci.lower())
                if top1.lower() != sci.lower():
                    confused[(top1, sci)] += 1
            if pair:
                pair_n += 1
                pair_hit += int(sci.lower() in {p.lower() for p in pair})
        rows.append({"id": rid, "install": m.get("install", ""), "zip": os.path.basename(zp),
                     "label_source": src or "", "label_scientific": sci or "", "label_text": label.get("text") or "",
                     "in_pack": int(in_pack), "trusted": int(trusted), "disputed": int(bool(r.get("disputed"))),
                     "ai_level": ai.get("level", ""), "ai_answer": ai.get("answer") or "",
                     "ai_top1": top1 or "", "ai_pair": " | ".join(pair) if pair else "",
                     "model": r.get("model") or "", "pack": f"{(r.get('pack') or {}).get('id')} {(r.get('pack') or {}).get('version')}",
                     "photos": " ".join(r.get("photos") or [])})
        if not trusted:
            continue
        key = rid if args.split_by == "record" else (m.get("install") or rid)
        photos = [(zp, p) for p in (r.get("photos") or [])]
        if is_holdout(key, args.holdout):
            lat, lon = cell_center(pack["prior"], r.get("grid_cell"))
            with zipfile.ZipFile(zp) as z:
                for k, (_, p) in enumerate(photos[:1]):       # 평가는 첫 사진 한 장(앱의 첫 판별과 같게)
                    fn = f"{rid}_{k}.jpg"
                    with open(os.path.join(args.out, "eval", "photos", fn), "wb") as f:
                        f.write(z.read(p))
                    eval_rows.append({"file": "photos/" + fn, "scientific": sci, "lat": lat, "lon": lon,
                                      "month": r.get("month") or "", "label_source": src})
        else:
            train.append((rid, sci, photos))

    with open(os.path.join(args.out, "labels_all.csv"), "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()) if rows else ["id"])
        w.writeheader()
        w.writerows(rows)
    with open(os.path.join(args.out, "eval", "labels.csv"), "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=["file", "scientific", "lat", "lon", "month", "label_source"])
        w.writeheader()
        w.writerows(eval_rows)

    n_ref = 0
    if args.model and train:
        enc = core.Encoder(args.model, args.threads)
        rd = os.path.join(args.out, "refs")
        os.makedirs(os.path.join(rd, "emb"), exist_ok=True)
        groups = collections.OrderedDict()
        for rid, sci, photos in train:
            groups.setdefault(sci, []).append((rid, photos))
        with open(os.path.join(rd, "status.jsonl"), "w", encoding="utf-8") as fs, \
                open(os.path.join(rd, "photos.jsonl"), "w", encoding="utf-8") as fp:
            for gi, (sci, items) in enumerate(groups.items()):
                embs = []
                for rid, photos in items:
                    for k, (zp, p) in enumerate(photos):
                        from PIL import Image
                        with zipfile.ZipFile(zp) as z:
                            img = Image.open(io.BytesIO(z.read(p))).convert("RGB")
                        embs.append(core.embed(enc, img, crops))
                        fp.write(json.dumps({"photo_id": f"{rid}#{k}", "observation_id": rid, "row": gi,
                                             "user": "NatureAsk user (contributed)", "license": "contributed",
                                             "source": "feedback", "inat_taxon": sci}, ensure_ascii=False) + "\n")
                np.save(os.path.join(rd, "emb", f"{gi}.npy"), np.stack(embs).astype(np.float16))
                fs.write(json.dumps({"row": gi, "scientific": sci, "status": "ok", "found": len(embs),
                                     "n": len(embs), "source": "feedback"}, ensure_ascii=False) + "\n")
                n_ref += len(embs)
        log(f"refs: 종 {len(groups)}, 사진 {n_ref} → {rd}")

    def pct(a, b):
        return f"{a / b:.0%}" if b else "-"

    L = ["# 학습 자료(사용자 정답) 보고서", "",
         f"- zip {len(paths)}개, 기록 {len(recs)}건, 설치본 {len({r['install'] for r in rows})}개",
         f"- 정답으로 쓴 출처: {', '.join(sorted(sources))}",
         f"- 평가로 뺀 기록 {len(eval_rows)}건(--holdout {args.holdout}, {args.split_by} 단위), "
         f"참조로 보낸 기록 {len(train)}건" + (f"(사진 {n_ref}장 임베딩)" if args.model else "(--model 없어 임베딩 안 함)"),
         "", "## 출처별 기록 수", "", "| 출처 | 건수 |", "| --- | --- |"]
    L += [f"| {k.split(':', 1)[1]} | {v} |" for k, v in sorted(stats.items())]
    L += ["", "## AI 성적(사용자 정답 기준, 같은 팩 버전 기록만)", "",
          f"- AI 1위 = 사용자 정답: {pct(ai_ok, ai_n)} ({ai_ok}/{ai_n})",
          f"- 두 후보 답에서 정답이 두 후보 안: {pct(pair_hit, pair_n)} ({pair_hit}/{pair_n})",
          "- 주의: confirm(AI 답이 맞아요)은 AI가 맞힌 경우에만 생기므로 1위 정답률을 높여 보이게 한다.",
          "", "## 자주 헷갈린 쌍(AI 1위 → 사용자 정답)", "", "| AI 1위 | 사용자 정답 | 건수 |", "| --- | --- | --- |"]
    L += [f"| {a} | {b} | {n} |" for (a, b), n in confused.most_common(30)]
    L += ["", "## 목록에 없는 이름(직접 적은 이름) — 유통명 목록·종 추가 후보", "", "| 이름 | 건수 |", "| --- | --- |"]
    L += [f"| {t} | {n} |" for t, n in free_text.most_common(50)]
    if not_in_pack:
        L += ["", "## 팩에 없는 학명(다른 팩 버전에서 고른 것)", ""]
        L += [f"- {s}: {n}" for s, n in not_in_pack.most_common(30)]
    with open(os.path.join(args.out, "report.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(L) + "\n")
    log(f"완료 → {args.out} (report.md, labels_all.csv, eval/)")


if __name__ == "__main__":
    main()
