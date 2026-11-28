"""4단계: 지역 팩 파일을 조립한다(이름표 fp16, 종 정보, 출현 확률표, 대분류표, 매니페스트).

입력
  --species    species_all.jsonl (gbif_species.py)
  --base-table 기본 이름표 taxa_table.npy (emb_source=base 행)
  --encoded    encode_text.py 결과 .npy (+ .keys.json)  (emb_source=encode 행). 여러 개를 줄 수 있다(v06)
  --counts     counts.npz (gbif_prior.py)
  --coarse     coarse_table.npy (+ .json)
  --model      폰에 넣을 ONNX 파일. sha256 으로 모델 ID 를 만들어 매니페스트에 적는다.
               앱은 자기 모델의 ID 와 팩의 모델 ID 가 다르면 팩을 거부한다.

출력 폴더에 manifest.json 과 파일들을 쓴다. 형식은 docs/PACK_FORMAT.md.
"""
import argparse
import datetime
import json
import os
import struct

import numpy as np

from common import log, read_jsonl, sha256_file, write_f16_matrix, write_jsonl

PRIOR_STEP = 0.1   # 출현 확률 로그값 1단계 = 0.1 nat (uint8 양자화)


def model_id(model_path, name="bioclip-2.5-mobile-fastvit", build="f16w"):
    """앱 ModelInfo.id 와 같은 규칙(이름@빌드:sha256 앞 12자)."""
    """앱 pack/ModelInfo.java 와 같은 규칙. build: f16w = 가중치 fp16 저장, fp32 계산(v02~)."""
    return f"{name}@{build}:{sha256_file(model_path)[:12]}"


def smooth_prior(counts, rows, cols, alpha=0.1, w_month=0.5, w_neigh=0.25,
                 mix=(0.6, 0.3, 0.1)):
    """관찰 수 → log P(종 | 칸, 월).

    관찰 기록은 칸·월마다 성기다. 그래서
      1) 앞뒤 달을 w_month 비중으로 더하고,
      2) 주변 8칸을 w_neigh 비중으로 더한 뒤,
      3) 칸·월 분포, 지역 전체의 같은 달 분포, 지역 전체 연간 분포를 mix 비율로 섞는다.
    각 분포는 alpha 를 더해(라플라스 평활) 0 확률을 없앤다.
    칸·월에 기록이 하나도 없으면(바다 등) has_data=0 으로 표시하고, 앱은 그 칸에서
    보정을 하지 않는다.
    """
    c = counts.astype(np.float64)                      # [cells, 12, N]
    ncell, _, n = c.shape
    m = c + w_month * (np.roll(c, 1, axis=1) + np.roll(c, -1, axis=1))
    grid = m.reshape(rows, cols, 12, n)
    sp = grid.copy()
    for dy in (-1, 0, 1):
        for dx in (-1, 0, 1):
            if dy == 0 and dx == 0:
                continue
            sh = np.zeros_like(grid)
            ys = slice(max(dy, 0), rows + min(dy, 0))
            yd = slice(max(-dy, 0), rows + min(-dy, 0))
            xs = slice(max(dx, 0), cols + min(dx, 0))
            xd = slice(max(-dx, 0), cols + min(-dx, 0))
            sh[yd, xd] = grid[ys, xs]
            sp += w_neigh * sh
    sp = sp.reshape(ncell, 12, n)

    def norm(x):
        return (x + alpha) / (x.sum(axis=-1, keepdims=True) + alpha * n)

    p_cell = norm(sp)
    reg_month = c.sum(axis=0)                          # [12, N]
    p_regm = norm(reg_month)[None]
    p_all = norm(c.sum(axis=(0, 1)))[None, None]
    p = mix[0] * p_cell + mix[1] * p_regm + mix[2] * p_all
    has = (counts.sum(axis=-1) > 0).astype(np.uint8)   # [cells, 12] 원래 기록 기준
    return np.log(p).astype(np.float32), has


def write_prior(path, logp, has, lat0, lon0, deg, rows, cols):
    ncell, months, n = logp.shape
    q = np.clip(np.rint(-logp / PRIOR_STEP), 0, 254).astype(np.uint8)
    with open(path, "wb") as f:
        f.write(b"NAPR")
        f.write(struct.pack("<IIIII", 1, rows, cols, months, n))
        f.write(struct.pack("<ffff", lat0, lon0, deg, PRIOR_STEP))
        f.write(has.reshape(-1).tobytes())
        pad = (-f.tell()) % 4
        f.write(b"\0" * pad)
        f.write(q.tobytes())


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--species", required=True)
    ap.add_argument("--base-table", help="모델 기본 이름표(.npy). --table-npy 를 쓰면 필요 없다")
    ap.add_argument("--encoded", nargs="+", default=[])
    ap.add_argument("--counts")
    ap.add_argument("--coarse")
    ap.add_argument("--model", required=True)
    ap.add_argument("--pack-id", required=True)
    ap.add_argument("--region", required=True)
    ap.add_argument("--taxon-group", default="plantae")
    ap.add_argument("--version", default=datetime.date.today().strftime("%Y.%m.%d"))
    ap.add_argument("--table-npy", help="v07: 종 목록 순서의 이름표(.npy + .keys.json, taxon_key). "
                                        "주면 --base-table/--encoded 대신 쓴다(BioCLIP 2 용)")
    ap.add_argument("--model-name", default="bioclip-2.5-mobile-fastvit")
    ap.add_argument("--model-build", default="f16w")
    ap.add_argument("--refs-merge", action="store_true",
                    help="v07: 여러 --refs 폴더의 사진을 종별로 합친다(없으면 앞 폴더 우선)")
    ap.add_argument("--knn", nargs=3, type=float, metavar=("K", "LAMBDA", "BASE"),
                    help="v07: 사진 직접 비교. 종마다 가장 비슷한 참조 사진 K장 평균 유사도에서 BASE 를 빼고 "
                         "LAMBDA 를 곱해 이름표 유사도에 더한다. 참조 사진 임베딩을 8비트로 팩에 넣는다")
    ap.add_argument("--min-region-records", type=int, default=0,
                    help="기본 이름표 종 가운데 지역 기록이 이보다 적은 종을 뺀다(0=전부 유지)")
    ap.add_argument("--temperature", type=float, default=0.03)
    ap.add_argument("--beta", type=float, default=0.5)
    ap.add_argument("--th-species", type=float, default=0.85)  # v05: 0.70 → 0.85(틀린 종을 확신 있게 말하는 경우 줄임)
    ap.add_argument("--th-genus", type=float, default=0.60)
    ap.add_argument("--th-family", type=float, default=0.50)
    ap.add_argument("--refs", nargs="+", default=[],
                    help="참조 사진 폴더(ref_collect.py 출력). 여러 개 가능. 주면 참조 벡터를 이름표에 섞는다")
    ap.add_argument("--ref-weight", type=float, default=0.7, help="섞을 때 텍스트 이름표 비중")
    ap.add_argument("--ref-min", type=int, default=5, help="거른 뒤 이 장수 이상인 종만 섞는다")
    ap.add_argument("--attribution", help="참조 사진 출처 표기 CSV 를 쓸 경로(팩 밖)")
    ap.add_argument("--cultivated-logp", type=float, default=None,
                    help="v06: 재배·실내 식물(cultivated=true)의 출현 확률 하한(log, 모든 칸·월). "
                         "야생 기록이 없어도 이만큼은 준다. 없으면 재배 보정 안 함")
    ap.add_argument("--cultivated-max-wild", type=int, default=10**9,
                    help="v06: 지역 야생 기록이 이보다 적은 재배 종에만 --cultivated-logp 를 준다")
    ap.add_argument("--crops", type=int, default=1, choices=(1, 3),
                    help="v06: 판별 때 사진을 몇 부분으로 잘라 볼지(1 = 가운데, 3 = 가운데 + 긴 축 양 끝)")
    ap.add_argument("--details", help="상세 화면 연결 자료(details_build.py 출력). 학명으로 행을 맞춰 팩에 넣는다")
    ap.add_argument("--tuned", action="store_true",
                    help="0단계 PoC 로 정한 값이면 켠다. 끄면 앱이 '임시 값' 문구를 보여 준다")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    species = read_jsonl(args.species)
    base = np.load(args.base_table) if args.base_table else None
    tab_keys = {}
    if args.table_npy:
        tn = np.load(args.table_npy)
        with open(args.table_npy + ".keys.json") as f:
            for i, k in enumerate(json.load(f)):
                tab_keys.setdefault(k, tn[i])
    enc_keys = {}     # taxon_key → 이름표 벡터. 여러 파일이면 뒤 파일이 앞 파일을 덮는다
    for path in args.encoded:
        e = np.load(path)
        with open(path + ".keys.json") as f:
            for i, k in enumerate(json.load(f)):
                enc_keys[k] = e[i]

    keep, vecs = [], []
    merged_into = {}          # 같은 학명 중복 행(old) → 남기는 행의 keep 위치
    seen_sci = {}
    for old, r in enumerate(species):
        # v03: 같은 학명이 두 번 들어오면(기본 이름표 행과 GBIF 지역 목록의 다른 키) 한 행으로 합친다.
        # 둘로 나뉘면 확률이 쪼개지고 평가도 틀리게 센다. 먼저 나온 행(기본 이름표)을 남긴다.
        k_sci = r["scientific"].lower()
        if k_sci in seen_sci:
            merged_into[old] = seen_sci[k_sci]
            first = species[keep[seen_sci[k_sci]]]
            first["region_records"] = first.get("region_records", 0) + r.get("region_records", 0)
            continue
        if args.table_npy:
            if r["emb_source"] == "base" and r.get("region_records", 0) < args.min_region_records:
                continue
            v = tab_keys.get(r.get("taxon_key"))
            if v is None:
                continue
        elif r["emb_source"] == "base":
            if r.get("region_records", 0) < args.min_region_records:
                continue
            v = base[r["base_index"]]
        else:
            v = enc_keys.get(r["taxon_key"])
            if v is None:
                continue
        seen_sci[k_sci] = len(keep)
        keep.append(old)
        vecs.append(v)
    table = np.stack(vecs).astype(np.float32)
    table /= np.linalg.norm(table, axis=1, keepdims=True)
    n, d = table.shape
    log(f"팩 종 수 {n} (원본 {len(species)}, 같은 학명 합침 {len(merged_into)})")

    ref_used = np.zeros(n, dtype=np.int32)
    refs_meta = None
    if args.refs:
        import refmix
        refs = {}
        for rd in args.refs:            # 같은 학명이면 앞 폴더(기존 연구 등급 사진)를 남긴다
            r_d, _ = refmix.load_refs(rd)
            for k, v in r_d.items():
                refs.setdefault(k, v)
        rows_sp = [species[old] for old in keep]
        kept_vec = {}
        if args.refs_merge:
            refs_list = [refmix.load_refs(rd)[0] for rd in args.refs]
            mixed, ref_used, kept, kept_vec = refmix.mix_table_multi(table, rows_sp, refs_list,
                                                                     args.ref_weight, args.ref_min)
        else:
            mixed, ref_used, kept = refmix.mix_table(table, rows_sp, refs, args.ref_weight, args.ref_min)
        table = mixed.astype(np.float32)
        n_photos = int(ref_used.sum())
        refs_meta = {"weight_text": args.ref_weight, "min_photos": args.ref_min,
                     "species_with_refs": int((ref_used > 0).sum()), "photos": n_photos,
                     "source": "iNaturalist observations (research grade; cultivated species: captive "
                               "observations with agreeing IDs), photo licenses CC0 / CC BY"}
        log(f"참조 벡터 섞음: {refs_meta['species_with_refs']}종, 사진 {n_photos}장, 텍스트 비중 {args.ref_weight}")
        if args.attribution:
            import csv as _csv
            with open(args.attribution, "w", newline="", encoding="utf-8") as f:
                w = _csv.writer(f)
                w.writerow(["scientific", "photo_id", "observation_id", "observer", "license",
                            "photo_url", "observation_url"])
                for sci, photos in sorted(kept.items()):
                    for p in photos:
                        if p.get("source") == "feedback":    # v08 앱 사용자가 보낸 사진(이름 없이 표기)
                            w.writerow([sci, p["photo_id"], "", p["user"], p["license"], "", ""])
                            continue
                        if p.get("source") == "commons":     # v07 위키미디어 공용 품종 사진
                            w.writerow([sci, p["photo_id"], "", p["user"], p["license"], p.get("page") or "", ""])
                            continue
                        w.writerow([sci, p["photo_id"], p["observation_id"], p["user"], p["license"],
                                    f"https://www.inaturalist.org/photos/{p['photo_id']}",
                                    f"https://www.inaturalist.org/observations/{p['observation_id']}"])
            log(f"출처 표기 목록 → {args.attribution}")

    os.makedirs(args.out, exist_ok=True)
    files = {}

    write_f16_matrix(os.path.join(args.out, "text_table.f16.bin"), table)
    files["text_table"] = "text_table.f16.bin"

    knn_meta = None
    if args.knn and args.refs:
        # v07 사진 직접 비교 자료. 종 행 순서대로 묶어 8비트로 저장한다.
        #  ref_emb.i8.bin : N×D int8 (값 = round(임베딩 × scale))
        #  ref_index.bin  : "NARI", int32 버전 1, 묶음 수 G, 사진 수 N, 차원 D, float32 scale,
        #                   이어서 G×(종 행, 시작 번호, 장수) int32. 모두 little-endian.
        groups, mats, start = [], [], 0
        for new, old in enumerate(keep):
            v = kept_vec.get(species[old]["scientific"]) if args.refs_merge else None
            if v is None:
                continue
            groups.append((new, start, len(v)))
            mats.append(v.astype(np.float32))
            start += len(v)
        if mats:
            E = np.vstack(mats)
            scale = float(127.0 / np.abs(E).max())
            Q = np.clip(np.rint(E * scale), -127, 127).astype(np.int8)
            Q.tofile(os.path.join(args.out, "ref_emb.i8.bin"))
            import struct
            with open(os.path.join(args.out, "ref_index.bin"), "wb") as f:
                f.write(b"NARI")
                f.write(struct.pack("<iiiif", 1, len(groups), Q.shape[0], Q.shape[1], scale))
                for g in groups:
                    f.write(struct.pack("<iii", *g))
            files["ref_emb"] = "ref_emb.i8.bin"
            files["ref_index"] = "ref_index.bin"
            knn_meta = {"k": int(args.knn[0]), "lambda": float(args.knn[1]), "base": float(args.knn[2])}
            log(f"사진 직접 비교 자료: {len(groups)}종, 사진 {Q.shape[0]}장, scale {scale:.1f} "
                f"({Q.nbytes / 1e6:.1f}MB)")

    out_rows = []
    for new, old in enumerate(keep):
        r = species[old]
        out_rows.append({
            "row": new, "taxon_key": r.get("taxon_key"), "scientific": r["scientific"],
            "rank": "species", "genus_key": r.get("genus_key"), "genus": r.get("genus"),
            "family_key": r.get("family_key"), "family": r.get("family"),
            "order": r.get("order"), "names": r.get("names", {}),
            "protected": bool(r.get("protected", False)),
            "region_records": int(r.get("region_records", 0)),
            # base = 기본 이름표(모델 학습 종), encode = 텍스트 인코더로 새로 계산한 종. 진단용.
            "emb_source": r.get("emb_source", "base"),
            # 이름표에 섞은 참조 사진 수(0 = 텍스트 이름표만). 진단·출처 표기용.
            "ref_count": int(ref_used[new]),
        })
        if r.get("cultivated"):
            # v06: 재배·실내 식물. 앱은 야생 기록 대신 '재배 식물'로 안내한다.
            out_rows[-1]["cultivated"] = True
            out_rows[-1]["cultivated_records"] = int(r.get("cultivated_records", 0))
    write_jsonl(os.path.join(args.out, "species.jsonl"), out_rows)
    files["species"] = "species.jsonl"

    if args.details:
        by_sci = {}
        for l in open(args.details, encoding="utf-8"):
            det = json.loads(l)
            by_sci[det["scientific"].lower()] = det
        n_det = 0
        with open(os.path.join(args.out, "details.jsonl"), "w", encoding="utf-8") as f:
            for r in out_rows:
                det = by_sci.get(r["scientific"].lower())   # 이름 d 는 임베딩 차원이라 쓰지 않는다
                if not det or (not det.get("wiki") and not det.get("photos")):
                    continue
                rec = {"row": r["row"], "wd": det.get("wd"), "wiki": det.get("wiki", {}),
                       "photos": det.get("photos", [])}
                f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")
                n_det += 1
        files["details"] = "details.jsonl"
        log(f"상세 연결 자료 {n_det}종")

    prior_meta = None
    if args.counts:
        z = np.load(args.counts)
        zc = z["counts"]
        n_cnt = zc.shape[2]                       # counts.npz 를 만든 목록의 종 수. 뒤에 붙인 재배 종은 기록 0
        in_cnt = np.array([old < n_cnt for old in keep])
        counts = np.zeros((zc.shape[0], zc.shape[1], n), dtype=zc.dtype)
        counts[:, :, in_cnt] = zc[:, :, [old for old in keep if old < n_cnt]]
        for old, pos in merged_into.items():      # 합친 행의 관찰 수도 더한다
            if old < n_cnt:
                counts[:, :, pos] += zc[:, :, old]
        lat0, lon0, deg, rows, cols = z["grid"].tolist()
        rows, cols = int(rows), int(cols)
        # 평활은 기록 목록에 있던 종끼리만 한다(v06 재배 종을 더해도 기존 종 확률이 바뀌지 않게).
        logp_w, has = smooth_prior(counts[:, :, in_cnt], rows, cols)
        logp = np.full((counts.shape[0], counts.shape[1], n), -1e9, dtype=np.float32)
        logp[:, :, in_cnt] = logp_w
        n_cult = 0
        if args.cultivated_logp is not None:
            cult = np.array([bool(species[old].get("cultivated"))
                             and species[old].get("region_records", 0) < args.cultivated_max_wild for old in keep])
            logp[:, :, cult] = np.maximum(logp[:, :, cult], args.cultivated_logp)
            n_cult = int(cult.sum())
        write_prior(os.path.join(args.out, "prior_cell_month.bin"), logp, has,
                    lat0, lon0, deg, rows, cols)
        files["prior"] = "prior_cell_month.bin"
        prior_meta = {"lat0": lat0, "lon0": lon0, "grid_deg": deg, "rows": rows,
                      "cols": cols, "step": PRIOR_STEP,
                      "cells_with_data": int(has.any(axis=1).sum())}
        if args.cultivated_logp is not None:
            prior_meta["cultivated_logp"] = args.cultivated_logp
            prior_meta["cultivated_species"] = n_cult
            prior_meta["cultivated_max_wild"] = args.cultivated_max_wild if args.cultivated_max_wild < 10**9 else None
        log(f"출현 확률표 {rows}x{cols}칸 × 12개월, 기록 있는 칸·월 {int(has.sum())}")

    coarse_meta = None
    if args.coarse:
        ct = np.load(args.coarse)
        with open(os.path.splitext(args.coarse)[0] + ".json") as f:
            classes = json.load(f)
        write_f16_matrix(os.path.join(args.out, "coarse_table.f16.bin"), ct)
        files["coarse_table"] = "coarse_table.f16.bin"
        coarse_meta = {"classes": classes, "target": "plant"}

    manifest = {
        "format": 1,
        "pack_id": args.pack_id,
        "version": args.version,
        "region": args.region,
        "taxon_group": args.taxon_group,
        "model": {
            "id": model_id(args.model, args.model_name, args.model_build),
            "embedding_dim": d,
            "input": {"size": 224, "resize_short": 255, "layout": "NCHW", "range": "0..1"},
        },
        "species_count": n,
        "files": files,
        "prior": prior_meta,
        "coarse": coarse_meta,
        # 아래 값은 임시 값이다. 2026-11-09 간이 시험 세트(iNaturalist 한국 식물 300장)로 고른
        # 출발점이며, 0단계 PoC(직접 찍은 평가셋, poc/evaluate.py) 결과로 바꾼다. tuned=false 유지.
        #  - temperature 0.03: 0.01(CLIP 기본)은 확신도가 크게 부풀려졌다(ECE 0.47 → 0.07).
        #  - coarse_min_prob 0.7 + coarse_temperature 0.03: 식물 사진을 잘못 거르는 비율 약 1%.
        #    이 모델은 새·버섯을 식물과 구별하지 못한다(docs/HANDOFF.md 'PoC 간이 결과').
        #  - min_top_sim 0: 유사도로는 팩 밖 사진을 가려낼 수 없어 끈다.
        "scoring": {"top_k": 25, "temperature": args.temperature, "coarse_temperature": 0.03,
                    "beta": args.beta, "prior_floor": -12.0, "crops": args.crops, "knn": knn_meta},
        "thresholds": {"species": args.th_species, "genus": args.th_genus, "family": args.th_family},
        "ood": {"min_top_sim": 0.0, "coarse_min_prob": 0.7},
        "refs": refs_meta,
        "tuned": bool(args.tuned),
        "sources": {
            "taxonomy": "GBIF Backbone Taxonomy",
            "occurrences": f"GBIF.org occurrence search, country={args.region}, built {datetime.date.today()}",
            "names": "GBIF vernacular names",
            "text_encoder": ("imageomics/bioclip-2 (MIT)" if args.model_name.startswith("bioclip-2-")
                             else "imageomics/bioclip-2.5-vith14 (MIT)"),
            "reference_photos": "iNaturalist observers, CC0 / CC BY (list: refs_attribution.csv)" if refs_meta else None,
        },
    }
    manifest["sha256"] = {fn: sha256_file(os.path.join(args.out, fn)) for fn in files.values()}
    with open(os.path.join(args.out, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    total = sum(os.path.getsize(os.path.join(args.out, fn)) for fn in files.values())
    log(f"완료 → {args.out} ({total / 1e6:.1f} MB)")


if __name__ == "__main__":
    main()
