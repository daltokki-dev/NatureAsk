# 팩 생성 배치

PC 에서 정기적으로 돌리는 작업이다(상시 서버 아님). Python 3.10+, numpy.
텍스트 인코더 단계만 torch, open_clip_torch, safetensors 와 BioCLIP 2.5 체크포인트(약 3.9GB)가 필요하다.

## 한국 식물 팩을 처음부터 다시 만들기

```
cd tools/packbuild
# 1) 종 목록 (GBIF 약 2만 회 호출, 응답은 cache/ 에 남는다)
python gbif_species.py --labels ../../models/taxa_labels.json --country KR --kingdom-key 6 \
    --min-records 10 --cache cache --workers 16 --out work/kr-plantae/species_all.jsonl

# 2) 새 종 이름표 (CPU 2코어 약 15분). 체크포인트 받기:
#    https://huggingface.co/imageomics/bioclip-2.5-vith14 의 open_clip_model.safetensors, open_clip_config.json
python encode_text.py --ckpt-dir <체크포인트 폴더> --verify ../../models/taxa_table.npy \
    --labels ../../models/taxa_labels.json --n 16          # 재현 확인(cos ≈ 1.0 이어야 함)
python encode_text.py --ckpt-dir <체크포인트 폴더> --species work/kr-plantae/species_all.jsonl \
    --out work/kr-plantae/encoded.npy
python encode_text.py --ckpt-dir <체크포인트 폴더> --coarse --out work/coarse_table.npy

# 1-2) 재배·실내 식물 추가(v06). 새 종만 이름표를 따로 계산한다
python cultivated_species.py --species work/kr-plantae/species_all.jsonl --curated data/cultivated_kr_curated.csv \
    --cache cache --out work/kr-plantae/species_all_v06.jsonl --out-encode work/kr-plantae/cultivated_encode.jsonl
python encode_text.py --ckpt-dir <체크포인트 폴더> --species work/kr-plantae/cultivated_encode.jsonl \
    --out work/kr-plantae/cultivated_encoded.npy
#   재배 참조 사진(약 25분, 이어서 실행 가능). --pack 은 재배 종이 들어간 팩(4단계를 참조 사진 없이 먼저 돌린 것)
python ref_collect.py --pack <재배 종이 든 팩> --model ../../app/src/main/assets/models/flora_student_fp16.onnx \
    --out work/kr-plantae/refs_cult --scope cultivated --captive --skip-refs work/kr-plantae/refs \
    --before 2025-06-30 --max 10 --min 5
#   새 종 상세 자료만 받아 합치기
python details_build.py --pack <같은 팩> --refs work/kr-plantae/refs work/kr-plantae/refs_cult \
    --existing work/kr-plantae/details.jsonl --out work/kr-plantae/details_v06.jsonl

# 3) 출현 확률표 원재료 (GBIF 576회, 요청 제한에 걸리면 자동으로 기다린다)
python gbif_prior.py --species work/kr-plantae/species_all.jsonl --country KR --kingdom-key 6 \
    --lat0 33 --lon0 124 --rows 6 --cols 8 --grid-deg 1.0 --cache cache --workers 3 \
    --out work/kr-plantae/counts.npz

# 3-1) 참조 사진 (선택, 약 1시간 반. 이어서 실행 가능)
python ref_collect.py --pack ../../app/src/main/assets/packs/kr-plantae \
    --model ../../app/src/main/assets/models/flora_student_fp16.onnx \
    --out work/kr-plantae/refs --scope korea --max 10 --min 5
python ref_eval.py --pack ../../app/src/main/assets/packs/kr-plantae --refs work/kr-plantae/refs \
    --embeddings ../../work/report_smoke/embeddings.npz --labels ../../work/smoke_kr/labels.csv   # 비율 비교

# 3-2) 상세 화면 연결 자료 (약 15분, 위키데이터·iNaturalist·Commons)
python details_build.py --pack ../../app/src/main/assets/packs/kr-plantae --refs work/kr-plantae/refs \
    --out work/kr-plantae/details.jsonl

# 4) 조립 (상세 자료는 --details work/kr-plantae/details.jsonl, 참조 사진을 쓰면 --refs work/kr-plantae/refs --ref-weight 0.8 \
#    --attribution work/kr-plantae/refs_attribution.csv 를 붙인다)
# v06 실제 명령(재배 식물, 세 부분 잘라 보기):
#   --species work/kr-plantae/species_all_v06.jsonl --encoded work/kr-plantae/encoded.npy work/kr-plantae/cultivated_encoded.npy
#   --refs work/kr-plantae/refs work/kr-plantae/refs_cult --ref-weight 0.8 --attribution work/kr-plantae/refs_attribution.csv
#   --cultivated-logp -10 --cultivated-max-wild 10 --crops 3 --details work/kr-plantae/details_v06.jsonl --version 2026.11.10.1
python build_pack.py --species work/kr-plantae/species_all.jsonl --base-table ../../models/taxa_table.npy \
    --encoded work/kr-plantae/encoded.npy --counts work/kr-plantae/counts.npz --coarse work/coarse_table.npy \
    --model ../../app/src/main/assets/models/flora_student_fp16.onnx \
    --pack-id kr-plantae --region KR --taxon-group plantae --version 2026.11.09 \
    --out ../../app/src/main/assets/packs/kr-plantae
```

`work/kr-plantae/` 에 1~3단계 결과가 들어 있으므로, 기준값·T·β 만 바꿀 때는 4단계만 다시 돌리면 된다
(`--temperature --beta --th-species --th-genus --th-family`). 팩을 바꾸면 `poc/make_parity.py` 로 일치 벡터도 다시 만든다.

## 정밀 AI 팩 만들기 (v07, BioCLIP 2)

정밀 AI(BioCLIP 2 8비트)는 Play Asset 팩(`model_asset_pack`)으로 배포한다. 모델과 이 모델 전용 팩이 함께 들어간다.
종 목록은 기본 팩과 같아야 한다(같은 `species_all_v06.jsonl`, 같은 `--version`).

```
# 0) 모델 (CPU 약 3분). 체크포인트: https://huggingface.co/imageomics/bioclip-2
python ../model/export_bioclip2.py --ckpt-dir <bioclip-2 폴더> --out ../../model_asset_pack/src/main/assets/models
M=../../model_asset_pack/src/main/assets/models/bioclip2_vitl14_int8.onnx

# 1) 이름표 + 유통명(data/trade_names.csv) + 대분류표 (CPU 약 8분)
python encode_text_b2.py --ckpt-dir <bioclip-2 폴더> --species work/kr-plantae/species_all_v06.jsonl \
    --trade data/trade_names.csv --out work/kr-plantae/b2_text.npy --coarse-out work/coarse_table_b2.npy

# 2) 참조 사진을 BioCLIP 2 로 다시 계산 (약 3만 장, CPU 2코어 약 2시간, 이어서 실행 가능)
python ref_reembed.py --refs work/kr-plantae/refs --model $M --cache cache/b2_photo_emb --out work/kr-plantae/refs_b2
python ref_reembed.py --refs work/kr-plantae/refs_cult --model $M --cache cache/b2_photo_emb --out work/kr-plantae/refs_cult_b2
#    유통 식물 재배 사진(야생 사진만 있던 종), 품종 사진(위키미디어, CC0·CC BY·PD)
python ref_collect.py --pack ../../app/src/main/assets/packs/kr-plantae --model $M --out work/kr-plantae/refs_cult2_b2 \
    --scope cultivated --captive --skip-refs work/kr-plantae/refs_cult --only data/trade_names.csv \
    --before 2025-06-30 --max 10 --min 5
python commons_refs.py --pack ../../app/src/main/assets/packs/kr-plantae --list data/commons_cultivars.csv \
    --model $M --out work/kr-plantae/refs_commons_b2

# 3) 조립 (값은 docs/HANDOFF.md 16장)
python build_pack.py --species work/kr-plantae/species_all_v06.jsonl --table-npy work/kr-plantae/b2_text.npy \
    --model $M --model-name bioclip-2-vitl14 --model-build int8 \
    --counts work/kr-plantae/counts.npz --coarse work/coarse_table_b2.npy \
    --refs work/kr-plantae/refs_b2 work/kr-plantae/refs_cult_b2 work/kr-plantae/refs_cult2_b2 \
           work/kr-plantae/refs_commons_b2 --refs-merge --ref-weight 0.8 --knn 1 0.1 0.8 \
    --cultivated-logp -10 --cultivated-max-wild 10 --crops 3 --temperature 0.01 --beta 0.6 \
    --th-species 0.85 --th-genus 0.7 --th-family 0.5 --details work/kr-plantae/details_v06.jsonl \
    --pack-id kr-plantae --region KR --taxon-group plantae --version 2026.11.10.2 \
    --out ../../model_asset_pack/src/main/assets/packs_large/kr-plantae
```

## 사용자 학습 자료 반영 (v08)

앱 메뉴 '학습 자료 내보내기'로 받은 zip 을 한 폴더(예: inbox/)에 모은다.

```
# 1) 보고서·평가 세트·참조 사진(정밀 AI 기준)
python feedback_ingest.py --in 'inbox/*.zip' \
    --pack ../../model_asset_pack/src/main/assets/packs_large/kr-plantae \
    --model ../../model_asset_pack/src/main/assets/models/bioclip2_vitl14_int8.onnx --out work/feedback_b2
# 기본 AI 팩용은 --pack ../../app/src/main/assets/packs/kr-plantae --model ../../app/src/main/assets/models/flora_student_fp16.onnx

# 2) 반영 전 성적: python ../../poc/evaluate.py --pack <팩> --model <모델> --data work/feedback_b2/eval --out work/fb_before
# 3) 위 '정밀 AI 팩 만들기' 명령의 --refs 끝에 work/feedback_b2/refs 를 더해 팩을 다시 만든다(--refs-merge 그대로)
# 4) 반영 후 같은 eval 로 다시 재서 나빠지지 않았는지 확인한다(평가로 뺀 기록은 참조에 들어가지 않는다)
```

- report.md 의 '자주 헷갈린 쌍'은 참조 사진을 더 모을 종, '목록에 없는 이름'은 data/trade_names.csv(유통명)나
  재배 종 목록에 더할 후보다.
- 정답으로 믿는 출처는 기본 pair·detail·search·confirm. text(목록에 없는 이름)는 사람이 학명을 확인해
  trade_names.csv 등에 옮긴 뒤 쓴다.

## 주의

- 이름표 문장 형식(encode_text.py 의 PROMPT_TEMPLATES)을 바꾸면 기본 이름표와 어긋난다.
- 모델 파일이 바뀌면 model.id 가 바뀌어 기존 팩을 앱이 거부한다. 팩을 모두 다시 만들어야 한다.
