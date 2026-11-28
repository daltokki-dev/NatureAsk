"""v07: 이미 고른 참조 사진(ref_collect.py 출력)을 다른 모델로 다시 임베딩한다.

참조 사진 원본은 보관하지 않으므로(라이선스·용량) 같은 사진을 다시 받아 계산한다. 사진마다 결과를 --cache 에
저장하므로 끊겨도 이어서 실행된다. 출력 폴더는 ref_collect 와 같은 구조(status.jsonl, photos.jsonl, emb/<row>.npy)라
build_pack.py --refs 에 그대로 줄 수 있다. 받지 못한 사진은 photos.jsonl 에서 빠지고, 남은 사진이 --min 보다 적으면
그 종은 status 'few_reembed' 가 된다(이름표에 섞지 않는다).

예)
  python ref_reembed.py --refs work/kr-plantae/refs --model ../../model_asset_pack/src/main/assets/models/bioclip2_vitl14_int8.onnx \
      --cache cache/b2_photo_emb --out work/kr-plantae/refs_b2 [--limit-seconds 560]
"""
import argparse
import io
import json
import os
import queue
import sys
import threading
import time
import urllib.request

import numpy as np

from common import USER_AGENT, log

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "poc"))
import natureask_core as core  # noqa: E402

S3 = "https://inaturalist-open-data.s3.amazonaws.com/photos/{id}/medium.{ext}"


def fetch(pid, url):
    urls = ([url] if url else []) + [S3.format(id=pid, ext=e) for e in ("jpg", "jpeg", "png")]
    for u in urls:
        try:
            req = urllib.request.Request(u, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=30) as r:
                return r.read()
        except Exception:
            continue
    return None


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--refs", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--min", type=int, default=5)
    ap.add_argument("--workers", type=int, default=4, help="동시 내려받기 수")
    ap.add_argument("--threads", type=int, default=2, help="ONNX 계산 스레드")
    ap.add_argument("--limit-seconds", type=int, default=0, help="이 시간이 지나면 멈춘다(이어서 실행 가능)")
    args = ap.parse_args()
    os.makedirs(args.cache, exist_ok=True)

    status = {}
    for l in open(os.path.join(args.refs, "status.jsonl"), encoding="utf-8"):
        r = json.loads(l)
        status[r["row"]] = r
    photos = [json.loads(l) for l in open(os.path.join(args.refs, "photos.jsonl"), encoding="utf-8")]
    photos = [p for p in photos if status.get(p["row"], {}).get("status") == "ok"]
    todo = [p for p in photos if not os.path.exists(os.path.join(args.cache, f"{p['photo_id']}.npy"))
            and not os.path.exists(os.path.join(args.cache, f"{p['photo_id']}.miss"))]
    log(f"참조 사진 {len(photos)}장, 남은 {len(todo)}장")

    t0 = time.time()
    stop = threading.Event()
    q = queue.Queue(maxsize=64)

    def worker(part):
        for p in part:
            if stop.is_set():
                break
            q.put((p, fetch(p["photo_id"], p.get("url"))))
        q.put(None)

    for k in range(args.workers):
        threading.Thread(target=worker, args=(todo[k::args.workers],), daemon=True).start()
    enc = core.Encoder(args.model, args.threads)
    done = ended = 0
    while ended < args.workers:
        it = q.get()
        if it is None:
            ended += 1
            continue
        p, b = it
        path = os.path.join(args.cache, f"{p['photo_id']}")
        try:
            if not b:
                raise ValueError("받기 실패")
            e = enc.encode(core.preprocess(core_image(b)))
            np.save(path + ".npy", e.astype(np.float16))
            done += 1
        except Exception:
            open(path + ".miss", "w").close()
        if done % 500 == 0 and done:
            log(f"  {done}/{len(todo)} ({time.time() - t0:.0f}s)")
        if args.limit_seconds and time.time() - t0 > args.limit_seconds:
            stop.set()
            log(f"시간 제한으로 멈춤: 이번 {done}장. 다시 실행하면 이어서 한다")
            return

    # 모두 계산했으면 refs 구조로 모은다
    os.makedirs(os.path.join(args.out, "emb"), exist_ok=True)
    by_row = {}
    for p in photos:
        f = os.path.join(args.cache, f"{p['photo_id']}.npy")
        if os.path.exists(f):
            by_row.setdefault(p["row"], []).append((p, np.load(f).astype(np.float32)))
    kept_photos = []
    with open(os.path.join(args.out, "status.jsonl"), "w", encoding="utf-8") as fs:
        for row, st in status.items():
            st = dict(st)
            items = by_row.get(row, [])
            if st.get("status") == "ok":
                if len(items) >= args.min:
                    np.save(os.path.join(args.out, "emb", f"{row}.npy"),
                            np.stack([e for _, e in items]).astype(np.float16))
                    kept_photos += [p for p, _ in items]
                    st["n"] = len(items)
                else:
                    st["status"] = "few_reembed"
            fs.write(json.dumps(st, ensure_ascii=False) + "\n")
    with open(os.path.join(args.out, "photos.jsonl"), "w", encoding="utf-8") as fp:
        for p in kept_photos:
            fp.write(json.dumps(p, ensure_ascii=False) + "\n")
    log(f"완료: 종 {len({p['row'] for p in kept_photos})}, 사진 {len(kept_photos)} → {args.out}")


def core_image(b):
    from PIL import Image
    return Image.open(io.BytesIO(b))


if __name__ == "__main__":
    main()
