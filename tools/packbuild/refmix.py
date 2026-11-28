"""참조 사진 임베딩 → 종별 참조 벡터, 그리고 텍스트 이름표와 섞기. build_pack.py 와 ref_eval.py 가 함께 쓴다.

거르기: 종 안에서 평균과의 코사인이 (중앙값 - 3 × MAD) 보다 낮은 사진을 버린다(잘못된 라벨, 사람·배경 위주
사진 등). 한 종에서 최대 30%까지만 버린다. 남은 사진이 min_n 장 미만이면 그 종은 참조 벡터를 쓰지 않는다.
섞기: 행 = normalize(w × 텍스트 이름표 + (1 - w) × 참조 벡터). 섞은 결과가 이름표 행을 대신하므로
팩 형식과 크기는 그대로다.
"""
import json
import os

import numpy as np


def load_refs(refs_dir):
    """{scientific: (임베딩 [n,1024] float64, 사진 메타 목록)}"""
    status = {}
    for l in open(os.path.join(refs_dir, "status.jsonl"), encoding="utf-8"):
        r = json.loads(l)
        status[r["row"]] = r   # 같은 종이 여러 번 있으면 마지막 기록
    photos = {}
    p = os.path.join(refs_dir, "photos.jsonl")
    if os.path.exists(p):
        for l in open(p, encoding="utf-8"):
            r = json.loads(l)
            photos.setdefault(r["row"], []).append(r)
    out = {}
    for row, st in status.items():
        if st["status"] != "ok":
            continue
        f = os.path.join(refs_dir, "emb", f"{row}.npy")
        if not os.path.exists(f):
            continue
        e = np.load(f).astype(np.float64)
        e /= np.linalg.norm(e, axis=1, keepdims=True)
        meta = photos.get(row, [])[-len(e):]       # 이어 실행으로 중복 기록이 있으면 마지막 묶음
        out[st["scientific"]] = (e, meta)
    return out, status


def prototype(e, min_n, max_drop=0.3):
    """(참조 벡터 또는 None, 쓴 사진 번호 목록)"""
    if len(e) < min_n:
        return None, []
    m = e.mean(0)
    m /= np.linalg.norm(m)
    cos = e @ m
    med = np.median(cos)
    mad = np.median(np.abs(cos - med)) + 1e-6
    keep = np.where(cos >= med - 3 * mad)[0]
    if len(keep) < len(e) * (1 - max_drop):          # 너무 많이 버리게 되면 낮은 순으로 30%까지만
        keep = np.argsort(-cos)[: int(np.ceil(len(e) * (1 - max_drop)))]
    keep = np.sort(keep)
    if len(keep) < min_n:
        return None, []
    p = e[keep].mean(0)
    return p / np.linalg.norm(p), keep.tolist()


def mix_table(table, species, refs, weight, min_n):
    """table [N,D] float(행마다 길이 1), species 목록(scientific 필드). 섞은 새 표와 종별 사용 사진 수."""
    t = np.array(table, dtype=np.float64, copy=True)
    used = np.zeros(len(species), dtype=np.int32)
    kept = {}
    for i, s in enumerate(species):
        r = refs.get(s["scientific"])
        if r is None:
            continue
        p, k = prototype(r[0], min_n)
        if p is None:
            continue
        v = weight * t[i] + (1 - weight) * p
        t[i] = v / np.linalg.norm(v)
        used[i] = len(k)
        kept[s["scientific"]] = [r[1][j] for j in k if j < len(r[1])]
    return t, used, kept


def mix_table_multi(table, species, refs_list, weight, min_n):
    """v07: 여러 참조 폴더를 종별로 합쳐 섞는다(야생 + 재배 + 품종 사진).

    걸러내기(prototype)는 폴더마다 따로 한다. 한꺼번에 거르면 수가 적은 쪽(예: 율마 화분 사진)이
    '이상치'로 빠질 수 있기 때문이다. 폴더별로 min_n 보다 적으면 거르지 않고 그대로 쓴다.
    합친 사진이 min_n 이상이면 평균을 이름표에 섞는다.
    반환: (새 표, 종별 사용 사진 수, {학명: 사진 메타 목록}, {학명: 임베딩 [n,D]})
    """
    t = np.array(table, dtype=np.float64, copy=True)
    used = np.zeros(len(species), dtype=np.int32)
    kept_meta, kept_vec = {}, {}
    for i, s in enumerate(species):
        vs, ms = [], []
        for refs in refs_list:
            r = refs.get(s["scientific"])
            if r is None:
                continue
            e, meta = r
            if len(e) >= min_n:
                _, k = prototype(e, min_n)
                k = list(k) if k else list(range(len(e)))
            else:
                k = list(range(len(e)))
            vs.append(e[k])
            ms += [meta[j] for j in k if j < len(meta)]
        if not vs:
            continue
        allv = np.vstack(vs)
        if len(allv) < min_n:
            continue
        p = allv.mean(0)
        p /= np.linalg.norm(p)
        v = weight * t[i] + (1 - weight) * p
        t[i] = v / np.linalg.norm(v)
        used[i] = len(allv)
        kept_meta[s["scientific"]] = ms
        kept_vec[s["scientific"]] = allv
    return t, used, kept_meta, kept_vec
