"""팩 생성 배치 공용 함수.

GBIF API 호출(디스크 캐시 포함), fp16 저장, sha256 계산을 모은다.
모든 GBIF 응답은 cache/ 아래에 JSON 으로 남긴다. 같은 명령을 다시 돌리면
네트워크 없이 같은 결과가 나온다(재현성). 캐시를 지우면 새로 받는다.
"""
import hashlib
import json
import os
import struct
import sys
import time
import urllib.parse
import urllib.request

GBIF = "https://api.gbif.org/v1"
USER_AGENT = "NatureAsk-packbuild/1.0 (aromisoft)"


def log(*args):
    print(*args, file=sys.stderr, flush=True)


def cache_path(cache_dir, kind, key):
    h = hashlib.sha1(key.encode("utf-8")).hexdigest()
    d = os.path.join(cache_dir, kind, h[:2])
    os.makedirs(d, exist_ok=True)
    return os.path.join(d, h + ".json")


def gbif_get(cache_dir, kind, path, params, retries=10):
    """GBIF GET. 응답을 캐시에 저장하고 dict 로 돌려준다.
    429(요청 제한)·5xx·타임아웃은 Retry-After 또는 지수 대기(최대 120초) 후 다시 시도한다."""
    query = urllib.parse.urlencode(params, doseq=True)
    url = f"{GBIF}{path}?{query}" if query else f"{GBIF}{path}"
    cp = cache_path(cache_dir, kind, url)
    if os.path.exists(cp):
        with open(cp, encoding="utf-8") as f:
            return json.load(f)
    delay = 1.0
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=60) as r:
                data = json.loads(r.read().decode("utf-8"))
            tmp = cp + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False)
            os.replace(tmp, cp)
            return data
        except Exception as e:  # 429·5xx·타임아웃은 기다렸다 다시
            if attempt == retries - 1:
                raise RuntimeError(f"GBIF 요청 실패: {url}: {e}")
            wait = delay
            ra = getattr(e, "headers", None) and e.headers.get("Retry-After")
            if ra and str(ra).isdigit():
                wait = max(wait, int(ra))
            time.sleep(min(wait, 120))
            delay = min(delay * 2, 120)
    return None


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def write_f16_matrix(path, mat):
    """[N, D] 행렬을 리틀엔디언 fp16 으로 행 순서대로 저장한다(헤더 없음).
    크기(N, D)는 매니페스트에 적는다."""
    import numpy as np
    a = np.ascontiguousarray(mat, dtype="<f2")
    with open(path, "wb") as f:
        f.write(a.tobytes())


def read_jsonl(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def write_jsonl(path, rows):
    with open(path, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False, separators=(",", ":")) + "\n")


def pack_header(magic, *ints_and_floats):
    """매직 4바이트 + (형식 문자, 값) 목록을 리틀엔디언으로 묶는다."""
    out = magic.encode("ascii")
    for fmt, v in ints_and_floats:
        out += struct.pack("<" + fmt, v)
    return out
