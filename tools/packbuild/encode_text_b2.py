"""v07: BioCLIP 2(ViT-L/14) 텍스트 인코더로 이름표·거름망 표를 만든다. 폰의 큰 모델(BioCLIP 2 8비트) 전용.

기존 encode_text.py 는 BioCLIP 2.5 Huge 텍스트(앱 소형 모델 FastViT 의 이름표 공간)용이다. 두 모델은 임베딩 공간이
달라 이름표를 따로 만든다. 문장 틀은 encode_text.PROMPT_TEMPLATES 와 같다.

유통명 이름표(data/trade_names.csv): 실내·재배 식물은 학명만으로는 화분·원예 품종 모습을 잘 못 맞힌다
(율마 = Cupressus macrocarpa 'Goldcrest' 은 학명 이름표로 10~35위, 유통명 문장을 더하면 1위).
해당 종은 row = normalize(학명 이름표 + 유통명 문장 평균).

출력
  --out          (종 수 × 768) float32, 입력 --species 순서. 같은 이름 + .keys.json (taxon_key 목록)
  --coarse-out   거름망 표(encode_text.COARSE_CLASSES 순서). + .classes.json

예)
  python encode_text_b2.py --ckpt-dir <bioclip-2 폴더> --species work/kr-plantae/species_all_v06.jsonl \
      --trade data/trade_names.csv --out work/kr-plantae/b2_text.npy --coarse-out work/coarse_table_b2.npy
"""
import argparse
import csv
import json
import os
import time

import numpy as np

from common import log, read_jsonl
from encode_text import COARSE_CLASSES, PROMPT_TEMPLATES

POT_TEMPLATE = "a photo of {name}, a potted houseplant."


def load_b2_text(ckpt_dir, threads):
    import open_clip
    import torch
    from safetensors.torch import load_file
    torch.set_num_threads(threads)
    cfg = json.load(open(os.path.join(ckpt_dir, "open_clip_config.json")))
    m = open_clip.model.CLIP(**cfg["model_cfg"])
    sd = load_file(os.path.join(ckpt_dir, "open_clip_model.safetensors"))
    m.load_state_dict({k: v for k, v in sd.items() if not k.startswith("visual.")}, strict=False)
    m.eval()
    return m, open_clip.get_tokenizer("ViT-B-16")


def encode(m, tok, prompts, batch=64):
    """문장 → 정규화 임베딩. 인과 마스크라 EOT 뒤를 잘라 계산을 줄인다(결과는 같다)."""
    import torch
    out = np.zeros((len(prompts), m.text_projection.shape[1]), np.float32)
    t0 = time.time()
    with torch.no_grad():
        for i in range(0, len(prompts), batch):
            x = tok(prompts[i:i + batch])
            L = int((x != 0).sum(1).max())
            x = x[:, :L]
            h = m.token_embedding(x) + m.positional_embedding[:L]
            h = m.transformer(h, attn_mask=m.attn_mask[:L, :L])
            h = m.ln_final(h)
            e = h[torch.arange(h.shape[0]), x.argmax(-1)] @ m.text_projection
            out[i:i + batch] = torch.nn.functional.normalize(e, dim=-1).numpy()
            if (i // batch) % 40 == 0:
                log(f"  {i + len(prompts[i:i + batch])}/{len(prompts)} 문장 ({time.time() - t0:.0f}s)")
    return out


def mean_rows(f, spans):
    t = np.stack([f[a:b].mean(0) for a, b in spans])
    return t / np.linalg.norm(t, axis=1, keepdims=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--ckpt-dir", required=True)
    ap.add_argument("--species", required=True)
    ap.add_argument("--trade", help="유통명 목록 csv (scientific,phrases,pot)")
    ap.add_argument("--cache", default="cache", help="GBIF 정명 맞추기 캐시")
    ap.add_argument("--out", required=True)
    ap.add_argument("--coarse-out")
    ap.add_argument("--threads", type=int, default=2)
    args = ap.parse_args()

    rows = read_jsonl(args.species)
    m, tok = load_b2_text(args.ckpt_dir, args.threads)

    prompts, spans = [], []
    for r in rows:
        a = len(prompts)
        prompts += [t.format(name=r["scientific"]) for t in PROMPT_TEMPLATES]
        spans.append((a, len(prompts)))
    log(f"학명 이름표 {len(rows)}종")
    tab = mean_rows(encode(m, tok, prompts), spans)

    n_trade = 0
    if args.trade:
        from gbif_species import accepted_info, match_name
        by_key = {r.get("taxon_key"): i for i, r in enumerate(rows)}
        by_sci = {r["scientific"].lower(): i for i, r in enumerate(rows)}
        tp, tspans, trows = [], [], []
        with open(args.trade, encoding="utf-8") as f:
            for t in csv.DictReader(l for l in f if not l.startswith("#")):
                i = by_sci.get(t["scientific"].lower())
                if i is None:
                    mm = match_name(args.cache, t["scientific"], "Plantae")
                    info = accepted_info(args.cache, mm) if mm.get("matchType") != "NONE" else None
                    i = by_key.get(info["taxon_key"]) if info else None
                if i is None:
                    log(f"  유통명: 목록에 없는 종 {t['scientific']}")
                    continue
                a = len(tp)
                for ph in [p.strip() for p in t["phrases"].split("|") if p.strip()]:
                    tp.append(f"a photo of {ph}.")
                    if t.get("pot", "0").strip() == "1":
                        tp.append(POT_TEMPLATE.format(name=ph))
                tspans.append((a, len(tp)))
                trows.append(i)
        tv = mean_rows(encode(m, tok, tp), tspans)
        for i, v in zip(trows, tv):
            x = tab[i] + v
            tab[i] = x / np.linalg.norm(x)
        n_trade = len(trows)
    np.save(args.out, tab.astype(np.float32))
    with open(args.out + ".keys.json", "w") as f:
        json.dump([r.get("taxon_key") for r in rows], f)
    log(f"이름표 {tab.shape} (유통명 섞음 {n_trade}종) → {args.out}")

    if args.coarse_out:
        cp, cs = [], []
        for _, ps in COARSE_CLASSES:
            a = len(cp)
            cp += ps
            cs.append((a, len(cp)))
        ct = mean_rows(encode(m, tok, cp), cs).astype(np.float32)
        np.save(args.coarse_out, ct)
        with open(os.path.splitext(args.coarse_out)[0] + ".json", "w") as f:   # build_pack 이 읽는 이름
            json.dump([n for n, _ in COARSE_CLASSES], f)
        log(f"거름망 표 {ct.shape} → {args.coarse_out}")


if __name__ == "__main__":
    main()
