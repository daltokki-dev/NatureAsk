"""2단계: 종 이름표(텍스트 임베딩)를 계산한다. PC 전용, 폰에 넣지 않는다.

BioCLIP 2.5 Mobile 은 BioCLIP 2.5 Huge(ViT-H/14)의 임베딩 공간을 흉내 내도록 증류됐다.
그래서 이름표는 반드시 BioCLIP 2.5 Huge 의 텍스트 인코더로 만들어야 한다.

  - 원본 체크포인트(약 3.9GB)에서 텍스트 부분 가중치만 읽어 메모리를 아낀다
    (이미지 부분 392개 텐서는 읽지 않는다).
  - 문장 형식은 기본 이름표(taxa_table.npy)를 만든 원본 스크립트와 같다.
    학명 하나에 4개 문장을 만들고, 임베딩 평균을 낸 뒤 다시 길이 1로 맞춘다.
  - CLIP 텍스트 인코더는 앞 토큰만 보는 구조(causal)라서 EOT 뒤의 빈 칸을
    잘라내도 결과가 같다. 묶음마다 가장 긴 문장 길이까지만 계산해 CPU 시간을 줄인다.
    --verify 로 잘라낸 결과와 기본 이름표가 같은지 확인할 수 있다.

예)
  # 기본 이름표 재현 확인(첫 16종)
  python encode_text.py --ckpt-dir /path/bioclip-2.5-vith14 --verify ../../models/taxa_table.npy \
      --labels ../../models/taxa_labels.json --n 16
  # 새 종 계산
  python encode_text.py --ckpt-dir ... --species work/kr-plantae/species_all.jsonl \
      --out work/kr-plantae/encoded.npy
  # 대분류 이름표
  python encode_text.py --ckpt-dir ... --coarse --out work/coarse_table.npy
"""
import argparse
import json
import os
import sys
import time

import numpy as np

# 원본 증류 저장소 config.PROMPT_TEMPLATES 와 같아야 한다(바꾸면 기본 이름표와 어긋난다).
PROMPT_TEMPLATES = [
    "a photo of {name}.",
    "a photo of {name}, a type of plant.",
    "a close-up photo of the leaves of {name}.",
    "a photo of {name} in its natural habitat.",
]

# 대분류 이름표. 순서가 곧 앱의 CoarseClass 순서다(app: engine/CoarseClass.java).
COARSE_CLASSES = [
    ("plant", ["a photo of a plant.", "a photo of a flower.", "a photo of a tree.",
               "a photo of leaves.", "a photo of grass.", "a photo of a fern.", "a photo of moss."]),
    ("insect", ["a photo of an insect.", "a photo of a butterfly.", "a photo of a beetle.",
                "a photo of a spider.", "a photo of a bee.", "a photo of a dragonfly."]),
    ("bird", ["a photo of a bird.", "a photo of a bird perched on a branch.",
              "a photo of a flying bird."]),
    ("fungus", ["a photo of a mushroom.", "a photo of a fungus.",
                "a photo of mushrooms growing on wood."]),
    ("mammal", ["a photo of a mammal.", "a photo of a dog.", "a photo of a cat.",
                "a photo of a squirrel.", "a photo of a deer."]),
    ("other_life", ["a photo of a fish.", "a photo of a frog.", "a photo of a snake.",
                    "a photo of a lizard.", "a photo of a snail.", "a photo of a crab."]),
    ("not_life", ["a photo of a building.", "a photo of a car.", "a photo of a person.",
                  "a photo of a room.", "a photo of food on a plate.", "a photo of a screen.",
                  "a photo of text.", "a photo of a road.", "a photo of the sky.",
                  "a photo of a rock.", "a photo of furniture.", "a photo of a toy."]),
]


def log(*a):
    print(*a, file=sys.stderr, flush=True)


def load_text_tower(ckpt_dir, threads):
    import torch
    import open_clip
    from open_clip.model import _build_text_tower
    from safetensors import safe_open

    torch.set_num_threads(threads)
    with open(os.path.join(ckpt_dir, "open_clip_config.json")) as f:
        cfg = json.load(f)["model_cfg"]
    text = _build_text_tower(cfg["embed_dim"], cfg["text_cfg"])
    want = set(text.state_dict().keys())
    sd = {}
    with safe_open(os.path.join(ckpt_dir, "open_clip_model.safetensors"), "pt") as f:
        for k in f.keys():
            if k.startswith("visual.") or k == "logit_scale":
                continue
            if k in want:
                sd[k] = f.get_tensor(k)
    missing, unexpected = text.load_state_dict(sd, strict=False)
    missing = [m for m in missing if m != "attn_mask"]
    if missing or unexpected:
        raise RuntimeError(f"가중치 불일치 missing={missing} unexpected={unexpected}")
    text.eval()
    tok = open_clip.get_tokenizer("ViT-H-14")  # BioCLIP 2.5 는 표준 CLIP BPE 토크나이저를 쓴다
    return text, tok


def encode_prompts(text, tok, prompts, batch=32, trim=True):
    import torch
    feats = []
    t0 = time.time()
    with torch.no_grad():
        for i in range(0, len(prompts), batch):
            ids = tok(prompts[i:i + batch])               # [B, 77], EOT 뒤는 0
            if trim:
                L = int((ids != 0).sum(dim=1).max())
                ids = ids[:, :L]
            f = text(ids)
            feats.append(torch.nn.functional.normalize(f, dim=-1).float())
            if (i // batch) % 20 == 0:
                done = i + len(prompts[i:i + batch])
                rate = done / max(time.time() - t0, 1e-6)
                log(f"  {done}/{len(prompts)} 문장 ({rate:.1f}/s)")
    return torch.cat(feats).numpy()


def taxon_table(text, tok, names, batch):
    prompts, spans = [], []
    for n in names:
        a = len(prompts)
        prompts += [t.format(name=n) for t in PROMPT_TEMPLATES]
        spans.append((a, len(prompts)))
    f = encode_prompts(text, tok, prompts, batch)
    tab = np.stack([f[a:b].mean(0) for a, b in spans])
    tab /= np.linalg.norm(tab, axis=1, keepdims=True)
    return tab.astype(np.float32)


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--ckpt-dir", required=True)
    ap.add_argument("--species", help="species_all.jsonl. emb_source=encode 인 행만 계산")
    ap.add_argument("--labels", help="--verify 용 taxa_labels.json")
    ap.add_argument("--verify", help="비교할 기본 이름표 taxa_table.npy")
    ap.add_argument("--n", type=int, default=16)
    ap.add_argument("--coarse", action="store_true")
    ap.add_argument("--out")
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--threads", type=int, default=os.cpu_count() or 2)
    args = ap.parse_args()

    text, tok = load_text_tower(args.ckpt_dir, args.threads)
    log("텍스트 인코더 준비 완료")

    if args.verify:
        labels = json.load(open(args.labels, encoding="utf-8"))
        ref = np.load(args.verify)
        idx = np.linspace(0, len(labels) - 1, args.n).astype(int)
        names = [labels[i]["scientific"] for i in idx]
        tab = taxon_table(text, tok, names, args.batch)
        cos = (tab * ref[idx]).sum(1)
        # 잘라내기 없이(77토큰 전체) 한 번 더 계산해 잘라내기가 결과를 바꾸지 않는지도 본다.
        full = encode_prompts(text, tok, [PROMPT_TEMPLATES[0].format(name=names[0])], 1, trim=False)[0]
        trim = encode_prompts(text, tok, [PROMPT_TEMPLATES[0].format(name=names[0])], 1, trim=True)[0]
        print(json.dumps({"n": len(idx), "cos_min": float(cos.min()), "cos_mean": float(cos.mean()),
                          "trim_vs_full_cos": float((full * trim).sum())}, indent=1))
        return

    if args.coarse:
        prompts, spans, names = [], [], []
        for name, ps in COARSE_CLASSES:
            a = len(prompts)
            prompts += ps
            spans.append((a, len(prompts)))
            names.append(name)
        f = encode_prompts(text, tok, prompts, args.batch)
        tab = np.stack([f[a:b].mean(0) for a, b in spans])
        tab /= np.linalg.norm(tab, axis=1, keepdims=True)
        np.save(args.out, tab.astype(np.float32))
        with open(os.path.splitext(args.out)[0] + ".json", "w") as fo:
            json.dump(names, fo)
        log(f"대분류 {len(names)}개 → {args.out}")
        return

    rows = [json.loads(l) for l in open(args.species, encoding="utf-8") if l.strip()]
    todo = [r for r in rows if r["emb_source"] == "encode"]
    log(f"계산할 종 {len(todo)}개, 문장 {len(todo) * len(PROMPT_TEMPLATES)}개")
    # 중간 저장: 500종마다 조각 파일을 남겨, 끊겨도 이어서 계산한다.
    part_dir = args.out + ".parts"
    os.makedirs(part_dir, exist_ok=True)
    chunk = 500
    parts = []
    for c in range(0, len(todo), chunk):
        p = os.path.join(part_dir, f"{c:06d}.npy")
        if not os.path.exists(p):
            names = [r["scientific"] for r in todo[c:c + chunk]]
            np.save(p, taxon_table(text, tok, names, args.batch))
            log(f"조각 저장 {p}")
        parts.append(np.load(p))
    tab = np.concatenate(parts) if parts else np.zeros((0, 1024), np.float32)
    np.save(args.out, tab)
    with open(args.out + ".keys.json", "w") as fo:
        json.dump([r["taxon_key"] for r in todo], fo)
    log(f"완료 {tab.shape} → {args.out}")


if __name__ == "__main__":
    main()
