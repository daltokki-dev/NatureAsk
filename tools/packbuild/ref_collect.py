"""참조 사진 수집: 종마다 상업 이용 가능한(CC0·CC BY) 관찰 사진을 골라 받고, 앱과 같은 모델로 임베딩을 만든다.

인수인계서 6장 '참조 사진 임베딩(선택)'. 사진은 앱에 넣지 않는다. 임베딩만 남기고 사진은 계산 직후 버린다.

세 일을 동시에 돌린다(시간을 절반 가까이 줄인다).
  고르기(1개 스레드): iNaturalist API 를 종마다 한 번, 1초 간격(권장 한도 분당 60회).
  받기(--fetchers 개 스레드): 공개 데이터 서버(inaturalist-open-data)에서 medium(약 500px) 사진.
  임베딩(주 스레드): poc/natureask_core 의 preprocess + Encoder. 앱과 같은 계산.

고르는 규칙
  - 연구 등급, --before 이전 관찰만(평가셋과 겹치지 않게. 간이 세트는 2026-03-01 이후).
  - 사진 라이선스 cc0 / cc-by 만. 관찰당 1장, 촬영자당 --per-user 장까지, 투표 많은 관찰부터.
  - 종당 최대 --max 장. 고른 사진이 --min 장 미만이면 받지 않고 'few' 로 기록한다(직접 확보 대상).
  - iNaturalist 의 이름이 다른 종(이명 등)으로 나오면, 가장 많이 나온 하나의 종만 쓴다. 종보다 위 계급은 버린다.

대상 종: 팩 species.jsonl 에서 --scope 로 고른다.
  korea = 텍스트로만 추가한 종 전부 + 기본 종 중 지역 기록이 있는 종. 지역 기록 많은 순.
  cultivated (v06) = 재배·실내 식물(cultivated=true) 가운데 --skip-refs 폴더에 참조 사진이 없는 종.
    --captive 를 함께 쓴다. 재배 관찰은 iNaturalist 규칙상 연구 등급이 될 수 없으므로, 대신
    '다른 사람의 동정이 관찰자 동정과 일치'(identifications=most_agree)한 관찰만 쓴다.
    --before 는 2025-06-30 으로 둔다(재배 시험 세트는 2025-07-01 이후 관찰).

출력(--out 폴더, 이어서 실행 가능)
  status.jsonl   종마다 {row, scientific, status: ok/few/none/error, found, inat_taxon}
  photos.jsonl   사진마다 {row, photo_id, observation_id, user, license, inat_taxon, observed_on}
  emb/<row>.npy  float16 [사진 수, 1024] (photos.jsonl 에서 그 종의 순서와 같다)

예)
  python ref_collect.py --pack ../../app/src/main/assets/packs/kr-plantae \
      --model ../../app/src/main/assets/models/flora_student_fp16.onnx \
      --out work/kr-plantae/refs --scope korea --max 10 --min 5
"""
import argparse
import collections
import io
import json
import os
import queue
import sys
import threading
import time
import urllib.parse
import urllib.request

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "poc"))
import natureask_core as core  # noqa: E402

API = "https://api.inaturalist.org/v1/observations"
UA = {"User-Agent": "NatureAsk-packbuild/1.0 (aromisoft)"}
OK_LICENSES = {"cc0", "cc-by"}


def http_get(url, timeout=60, tries=6):
    delay = 2
    for a in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=timeout) as r:
                return r.read()
        except Exception as e:  # 429·5xx·끊김은 기다렸다 다시
            code = getattr(e, "code", None)
            if code == 404:
                return None
            if a == tries - 1:
                raise
            time.sleep(delay)
            delay = min(delay * 2, 60)


def ok_scientific(refs_dirs):
    """다른 참조 사진 폴더에서 이미 'ok' 인 학명."""
    out = set()
    for d in refs_dirs or []:
        p = os.path.join(d, "status.jsonl")
        if os.path.exists(p):
            for l in open(p, encoding="utf-8"):
                r = json.loads(l)
                if r["status"] == "ok":
                    out.add(r["scientific"].lower())
    return out


def targets(pack, scope, skip=frozenset()):
    sp = pack["species"]
    if scope == "cultivated":
        t = [s for s in sp if s.get("cultivated") and s["scientific"].lower() not in skip]
        return sorted(t, key=lambda s: (-s.get("cultivated_records", 0), s["row"]))
    if scope == "korea":
        t = [s for s in sp if s.get("emb_source") == "encode" or s.get("region_records", 0) > 0]
    elif scope == "all":
        t = list(sp)
    else:
        raise SystemExit("scope 는 korea, cultivated, all")
    return sorted(t, key=lambda s: (-s.get("region_records", 0), s["row"]))


def select(species, before, per_user, max_n, per_page=60, captive=False):
    q = {"taxon_name": species["scientific"], "quality_grade": "research", "photos": "true",
         "photo_license": "cc0,cc-by", "d2": before, "per_page": per_page, "order_by": "votes"}
    if captive:
        # 재배 관찰은 연구 등급이 될 수 없다. 동정 일치가 있는 재배 관찰만, 종 계급만.
        q.pop("quality_grade")
        q.update({"captive": "true", "identifications": "most_agree", "rank": "species"})
    raw = http_get(API + "?" + urllib.parse.urlencode(q))
    obs = json.loads(raw)["results"] if raw else []
    # 종 이하 계급만, 그리고 가장 많이 나온 iNaturalist 종 하나만
    def species_name(o):
        t = o.get("taxon") or {}
        if t.get("rank_level", 99) > 10:
            return None
        return " ".join(t.get("name", "").split()[:2])
    names = collections.Counter(n for n in (species_name(o) for o in obs) if n)
    if not names:
        return None, []
    inat = names.most_common(1)[0][0]
    users = collections.Counter()
    picked = []
    for o in obs:
        if species_name(o) != inat:
            continue
        login = (o.get("user") or {}).get("login", "")
        if users[login] >= per_user:
            continue
        ph = next((p for p in o.get("photos", []) if (p.get("license_code") or "") in OK_LICENSES), None)
        if not ph or not ph.get("url"):
            continue
        users[login] += 1
        picked.append({"photo_id": ph["id"], "observation_id": o["id"], "user": login,
                       "license": ph["license_code"], "observed_on": o.get("observed_on"),
                       "url": ph["url"].replace("/square.", "/medium.")})
        if len(picked) >= max_n:
            break
    return inat, picked


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--pack", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--scope", default="korea")
    ap.add_argument("--max", type=int, default=10)
    ap.add_argument("--min", type=int, default=5)
    ap.add_argument("--per-user", type=int, default=3)
    ap.add_argument("--before", default="2026-02-28")
    ap.add_argument("--limit", type=int, default=0, help="처리할 종 수 상한(시험용). 0 = 전부")
    ap.add_argument("--captive", action="store_true", help="v06: 재배 관찰(동정 일치)에서 고른다")
    ap.add_argument("--skip-refs", nargs="*", default=[], help="이 폴더들에서 이미 ok 인 종은 건너뛴다")
    ap.add_argument("--only", help="v07: 이 파일(csv 첫 열 또는 줄마다 학명)에 있는 종만 대상으로 한다")
    ap.add_argument("--fetchers", type=int, default=4)
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--api-interval", type=float, default=1.0)
    args = ap.parse_args()

    os.makedirs(os.path.join(args.out, "emb"), exist_ok=True)
    pack = core.load_pack(args.pack)
    todo = targets(pack, args.scope, ok_scientific(args.skip_refs))
    if args.only:
        names = set()
        for l in open(args.only, encoding="utf-8"):
            l = l.strip()
            if l and not l.startswith("#"):
                names.add(l.split(",")[0].strip().lower())
        # 목록 학명이 GBIF 정명과 다를 수 있어 팩 이름으로 맞춘다(정확히 같은 것만)
        todo = [s for s in todo if s["scientific"].lower() in names]
    status_path = os.path.join(args.out, "status.jsonl")
    done = set()
    if os.path.exists(status_path):
        for l in open(status_path, encoding="utf-8"):
            r = json.loads(l)
            if r["status"] != "error":
                done.add(r["row"])
    todo = [s for s in todo if s["row"] not in done]
    if args.limit:
        todo = todo[: args.limit]
    print(f"대상 {len(todo)}종 (이미 끝난 종 {len(done)})", file=sys.stderr, flush=True)

    enc = core.Encoder(args.model, args.threads)
    q_fetch = queue.Queue(maxsize=40)
    q_embed = queue.Queue(maxsize=20)
    lock = threading.Lock()
    status_f = open(status_path, "a", encoding="utf-8")
    photos_f = open(os.path.join(args.out, "photos.jsonl"), "a", encoding="utf-8")

    def write_status(rec):
        with lock:
            status_f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            status_f.flush()

    def selector():
        for s in todo:
            t0 = time.time()
            try:
                inat, picked = select(s, args.before, args.per_user, args.max, captive=args.captive)
            except Exception as e:
                write_status({"row": s["row"], "scientific": s["scientific"], "status": "error", "error": str(e)})
                continue
            if inat is None:
                write_status({"row": s["row"], "scientific": s["scientific"], "status": "none", "found": 0})
            elif len(picked) < args.min:
                write_status({"row": s["row"], "scientific": s["scientific"], "status": "few",
                              "found": len(picked), "inat_taxon": inat})
            else:
                q_fetch.put((s, inat, picked))
            time.sleep(max(0.0, args.api_interval - (time.time() - t0)))
        for _ in range(args.fetchers):
            q_fetch.put(None)

    def fetcher():
        while True:
            job = q_fetch.get()
            if job is None:
                q_embed.put(None)
                return
            s, inat, picked = job
            got = []
            for p in picked:
                try:
                    b = http_get(p["url"], timeout=60, tries=4)
                except Exception:
                    b = None
                if b:
                    got.append((p, b))
            q_embed.put((s, inat, got))

    threading.Thread(target=selector, daemon=True).start()
    for _ in range(args.fetchers):
        threading.Thread(target=fetcher, daemon=True).start()

    from PIL import Image
    ended = 0
    n_sp = n_ph = 0
    t_start = time.time()
    while ended < args.fetchers:
        job = q_embed.get()
        if job is None:
            ended += 1
            continue
        s, inat, got = job
        embs, metas = [], []
        for p, b in got:
            try:
                img = Image.open(io.BytesIO(b))
                embs.append(enc.encode(core.preprocess(img)))
                metas.append(p)
            except Exception:
                continue
        if len(embs) < args.min:
            write_status({"row": s["row"], "scientific": s["scientific"], "status": "few",
                          "found": len(embs), "inat_taxon": inat})
            continue
        np.save(os.path.join(args.out, "emb", f"{s['row']}.npy"), np.stack(embs).astype(np.float16))
        with lock:
            for p in metas:
                rec = {k: p[k] for k in ("photo_id", "observation_id", "user", "license", "observed_on", "url")}
                rec.update({"row": s["row"], "inat_taxon": inat})
                photos_f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            photos_f.flush()
        write_status({"row": s["row"], "scientific": s["scientific"], "status": "ok",
                      "found": len(embs), "inat_taxon": inat})
        n_sp += 1
        n_ph += len(embs)
        if n_sp % 50 == 0:
            el = time.time() - t_start
            print(f"  ok {n_sp}종 / 사진 {n_ph}장 / {el / 60:.1f}분", file=sys.stderr, flush=True)
    status_f.close()
    photos_f.close()
    print(f"완료: ok {n_sp}종, 사진 {n_ph}장, {(time.time() - t_start) / 60:.1f}분", file=sys.stderr)


if __name__ == "__main__":
    main()
