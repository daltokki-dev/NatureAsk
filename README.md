# NatureAsk — Hybrid AI plant ID (Android)

**The cloud teaches. The phone learns.** NatureAsk names a plant from a photo and tells you whether
it is safe around pets and children. Easy photos are settled on the phone (an on-device classifier plus
**Gemini Nano**); hard ones go to **cloud Gemini** — both through **Firebase AI Logic** hybrid inference.
Every answer the cloud confirms is remembered on the phone, so the same plant is answered next time
in 0.2 s with no AI call at all.

Built for Google **#BuildHybridAI 2026** (Android).

**Test APK:** [download NatureAsk-hackathon-b50-arm64.apk](https://github.com/daltokki-dev/NatureAsk/releases/latest)
(Android 10 or later, arm64; works on any test phone, Gemini Nano is used where available).

![Easy on the phone, hard in the cloud](docs/images/gallery1_hybrid.jpg)

| Measured on real photos (Galaxy Z Fold7, Gemini Nano 4) | |
|---|---|
| Correct answers, phone alone → hybrid (257 iNaturalist photos, 18 species) | **30% → 55%** |
| Cloud calls after the phone learned (121 plants, two photos each) | **−34%** (111 → 73) |
| Correct when the phone settled it alone after learning (48 of 121 plants) | **97.9%** |
| Same plant, second photo | **7.1 s → 0.2 s** (Gemini Nano → learned memory) |

Why it matters: in 2025 ASPCA Poison Control handled more than 376,000 pet exposures, and plants and
fungi were 7.5% of them ([ASPCA, Top 10 Toxins of 2025](https://www.aspcapro.org/node/105077)). People
ask "is this plant safe for my cat?" on walks and trails, often without a signal.

**Try it without a plant:** Menu → *Try a sample photo* (four bundled photos: easy, hard, and a
learning pair). Phones without Gemini Nano still work: the check runs in the cloud.

![The cloud teaches, the phone learns](docs/images/gallery2_learning.jpg)

![How it works](docs/images/slide3_how.jpg)

## How it works

| Step | Where | What it does |
|---|---|---|
| 1. On-device classifier | Phone (ONNX Runtime) | BioCLIP 2.5 Mobile embeds the photo and ranks species from a region pack (US or Korea). Instant, offline. |
| 2. Quick check (easy cases) | Phone — **Gemini Nano 4** via Firebase AI Logic (`PREFER_ON_DEVICE`) | Nano sees the photo and the top 2–3 candidates **plus a "none of these" option**, and answers with one number. Without the "none" option, Nano picked a wrong candidate on real tests, so the option is always there. Candidate order is shuffled to avoid position bias. |
| 3. Closer look (hard cases) | **Cloud Gemini** via Firebase AI Logic (`PREFER_IN_CLOUD`) | Runs for hard cases, when Nano says "none" or picks a different species, or when the user taps *Ask cloud AI*. Returns name, scientific name, visible features, look-alikes and a safety note as JSON. Without internet it falls back to Nano on the phone. |

Each answer shows a badge (**On-device · Gemini Nano** / **Cloud · Gemini**) and the time it took.

### Routing: easy cases stay on the phone, hard cases go to the cloud

| Step 1 result | What runs | Why |
|---|---|---|
| Matches a plant this phone learned, very closely (similarity ≥ 0.90) | **Nothing else: the phone answers at once** | 98.9% right on the calibration set; Nano's check only added wrong vetoes (see *Benchmarks*) |
| Sure at species level, or a learned match at 0.85–0.90 | **Gemini Nano** confirms on the phone (cloud only if Nano disagrees) | Free, private, no network needed; 93% right when Nano agrees |
| Genus/group level, low confidence or a two-way pair, **online** and cloud AI on | **Cloud Gemini** | Nano could not tell look-alikes apart (its non-top picks were right 6% of the time), so asking it there only cost ~10 s |
| Offline, or cloud AI turned off | Gemini Nano only, marked *Not sure* | Works anywhere |
| Cloud fails (daily limit, timeout) | Gemini Nano answers instead; the screen says *Cloud limit reached* | The user always gets an answer |

An answer is shown as **Not sure** unless the phone settled it or cloud Gemini was confident. When it is
not sure, cloud Gemini also says which photo would settle it (`next_photo`, e.g. "Close-up of the leaf
underside"), and the pill shows that instead of a generic tip. *Details* starts with the route this
result took: `Route: Phone 0.4 s → Gemini Nano 3.1 s ✓ → Cloud not needed`.
The rules are in `hybrid/Routing.java` (unit-tested). Remote Config can change the thresholds and turn the
old "Nano and cloud together" mode back on (`nano_on_hard_cases`).

### Measured on a Galaxy Z Fold7 (Gemini Nano 4 Fast preview, CPU)

| Step | Time (median) |
|---|---|
| On-device classifier | < 0.3 s |
| Learned plant, trusted match | instant |
| Gemini Nano quick check | ~10 s (one photo); ~15 s back to back |
| Cloud Gemini closer look (`gemini-3.5-flash-lite`) | ~3.8 s |

## Benchmarks (real photos, reproducible)

Measured with the app's debug **Benchmark** screen on a Galaxy Z Fold7, US region pack.
Photos: iNaturalist research-grade observations from **2026** (after the on-device model's training data),
CC0 / CC BY only, not used for any tuning. The photos are not in this repo; `tools/evalset/fetch_eval.py`
downloads the same set from the IDs, and `tools/evalset/summarize.py` recomputes every number below from
the CSVs in `benchmarks/`.

### 1. Identification: 257 photos, 18 species

Nine house plants and nine outdoor species, including look-alike pairs (two oaks, two maples, poison ivy vs
Virginia creeper) and hard seasonal photos (bare twigs, seedlings).

| | Result |
|---|---|
| **Settled on the phone** (easy case, Nano agreed) | 27 photos (10.5%) — **92.6% correct** |
| Answers shown as sure | 73.5% of photos — 69.8% correct |
| Answers shown as **Not sure** | 26.5% of photos — 14.7% correct: *the app knows when it does not know* |
| Cloud Gemini, species / genus correct | 59.5% / 72.7% (house plants 70.6%, outdoor 48.8%) |
| Final answer, hybrid | **55.3%** — vs 30.0% for the phone alone (**1.8×**) |

15 cloud requests timed out during a short service slowdown; they count as wrong.

### 2. Learning: 121 plants photographed twice

The phone learns the first photo of each plant (as if the user had confirmed it), then sees the second photo.

| | Before learning | **After learning** |
|---|---|---|
| Settled on the phone | 10 (8.3%) — 100% correct | **48 (39.7%) — 97.9% correct** |
| Cloud calls | 111 | **73 (−34%)** |
| Final answer correct | 51.2% | **61.2%** |

The learned memory matched 52 of 121 plants and picked the right plant in 50 (96.2%).
Not measured here: the cloud's distinguishing notes for Nano (that would need a cloud call per photo).

### What the data changed

Each benchmark run changed the app; the earlier CSVs are kept in `benchmarks/`.

* **Gemini Nano on hard cases → removed.** Its picks other than step 1's top answer were right 3 of 49 times.
  Hard cases now go straight to the cloud (−10 s, less battery).
* **Nano's veto on learned plants → removed above 0.90 similarity.** Nano had rejected 15 correct matches
  out of 16 vetoes. Validated on the independent 380-photo calibration set before shipping (98.9% precision).
  Phone-settled cases went from 31 to 48, cloud calls −27% → −34%.
* **Prompt A/B test → kept the original.** A "photo first, candidates as hints" cloud prompt scored 66.7%
  vs 69.0% on the same 171 photos; it stays behind a Remote Config switch (`weak_candidate_hints`).
* **Older plant names → mapped.** Cloud Gemini often says *Sansevieria trifasciata* (now *Dracaena
  trifasciata*); 8 of 257 right answers were lost to renamed species. The app now maps names through GBIF
  (name only, never the photo).
* **AICore `BUSY` → retried.** Back-to-back Nano calls failed every second time; a 2 s / 4 s retry fixed it
  (121 errors → 4).

## Learning loop: the cloud teaches, the phone learns

The phone gets better with use, and the cloud is needed less and less over time.

1. **Teach.** When step 1's top candidate, Gemini Nano and cloud Gemini (high confidence) all name the
   same species, the app stores two things on the phone. Two AIs can be wrong together (a real test:
   both picked a juniper for a Monterey cypress that step 1 had ranked first), so in every other case
   the phone learns only when the user taps the right candidate:
   * the photo's **image embedding** (BioCLIP features, not the photo) as a confirmed example of that species;
   * the cloud's **distinguishing note** (visible features and how to tell it from look-alikes).
   A candidate the user picks (or a name found with *None of these*) also becomes a confirmed example.
2. **Recall in step 1.** A new photo that is very close to a confirmed example (cosine ≥ 0.85, and
   ≥ 0.05 closer than any other learned species) is answered as that species right away. At ≥ 0.90 the
   phone trusts it on its own: no Nano, no cloud, instant.
3. **Notes for Gemini Nano in step 2.** When a species with a saved note shows up among the candidates,
   the note goes into Nano's prompt. The small on-device model borrows the cloud's knowledge without
   any retraining, through the prompt alone.
4. **Settled on the phone.** A trusted match, or a closer one Nano agrees with, is closed on the phone
   without a cloud call. The home screen counts **cloud calls saved**, and *Menu → What this phone
   learned* shows a **hybrid receipt**: identifications settled on the phone vs in the cloud, average
   Nano and cloud times, and questions answered on the phone.

Safety rails: Nano still checks learned matches between 0.85 and 0.90, and if it says "none of these"
the cloud takes a closer look again. Deleting or disputing a record forgets what was learned from it, and
*Menu → What this phone learned → Forget all* clears everything.

The match threshold was tuned on 380 iNaturalist photos of 19 species (`tools/learncalib/`).
When the gate fires on another photo of the same plant, it names the right species 96% of the time.
For a plant whose species was never learned, it fires wrongly 3.9% of the time, and Nano's check
catches those cases.

### Server-ready records (roadmap)

Today everything learned stays on the phone (`learn.db`, `sync_state = 0`). The records already use
a fixed, versioned format (`learn/LearnFormat.java`, schema 1):

```json
{"format":"natureask-learning","schema":1,"kind":"memory","record_id":"…","scientific":"Zamioculcas zamiifolia",
 "taxon_key":2868241,"emb_model":"bioclip-2.5-mobile-fastvit@…","emb_dim":1024,"emb_f32_b64":"…",
 "pack_id":"us-plantae","evidence":"cloud+nano","teacher":"gemini-3.5-flash-lite","cloud_confidence":"high","sync_state":0}
```

A record never holds the photo, the location or an account id. The next step is an opt-in sync of
these records to Cloud Firestore. Records would be checked on the server (several agreeing users,
high-confidence evidence only) and folded into the next region pack. Then every user's phone
starts out knowing what other phones were taught.

### Privacy

* The quick check runs on the phone; the photo does not leave it.
* Cloud checks are on by default in this hackathon build, so the full hybrid flow works from the first photo
  without a dialog. Every result card says when a cloud check sends the photo, and *Menu → Use cloud AI*
  turns cloud checks off (then everything stays on the phone). A cloud check sends the stored photo (re-encoded,
  no EXIF, no location) to the Gemini API through Firebase.
* The app does not use location. Photos, history and everything the phone learned stay on the phone (`allowBackup=false`).
* Firebase **App Check** protects the Gemini API (Play Integrity in release, debug provider in debug builds).

## Ask offline: the cloud learns about a plant once, Gemini Nano answers from then on

After an identification, cloud Gemini fetches a short **plant card** once per species (structured
output): toxicity to cats, dogs and children, which parts are toxic, light, water, a care tip and a
few facts. The card is stored on the phone.

* **Pet and child safety** appears as one line under the answer, only when there is a risk
  ("⚠ Toxic to cats, dogs"). The full card is in *Details*.
* **Ask ›** opens follow-up questions ("Is it safe for pets?", "How do I care for it?" or your own).
  **Gemini Nano answers on the phone from the stored card only**, so it works in airplane mode,
  costs nothing and sends nothing. If the card does not cover the question, Nano says it does not
  know. Phones without Nano get the answer from the cloud when online.
  Answers are **streamed** (`generateContentStream`) and appear while they are written; if the stream
  fails before the first words, the app retries once with a normal call.
* A plant seen before already has its card, so both safety and questions work offline.

Why not Grounding with Google Search? Grounded results come with display rules and may not be
cached or reused, and the point here is a card that Gemini Nano can use offline later. The card is
ordinary generated text, labelled as AI-generated, with a pointer to animal poison control.

## Try it without a plant

Menu → **Try a sample photo** (also a link on the home screen until the first identification) opens four
bundled photos that show each path: an easy one settled on the phone, a hard one that goes to cloud
Gemini, and a pair of the same Monstera to see the learning loop (teach with photo 1, photo 2 is then
answered at once). This also works on an emulator, which has no camera plants and no Gemini Nano.

The UI follows the phone: Korean phones start in Korean with the Korea pack, every other phone in
English with the US pack. Both can be changed in the menu.

## Firebase products used

* **Firebase AI Logic** — hybrid inference (`PREFER_ON_DEVICE`, `ONLY_ON_DEVICE`, `PREFER_IN_CLOUD`,
  `ONLY_IN_CLOUD`), Gemini Nano 4 on the phone, cloud Gemini with **structured output**
  (`responseSchema`) for the identification and the plant card.
* **Firebase App Check** — Play Integrity in release builds, debug provider for the test APK.
* **Firebase Remote Config** — cloud model names and two switches (`parallel_hard_cases`,
  `knowledge_enabled`) can change without an app update; built-in defaults are used offline.
* **AI Monitoring** in the Firebase console for request counts and latency.

## Region packs

Two packs are built into the app and chosen from the phone's country (SIM / network / locale,
no location permission). Users can switch in the menu.

* **United States plants** — 14,207 species: species with 10+ GBIF observations in the US, common house and garden plants (iNaturalist cultivated observations in the US), and the model's own global label set.
* **Korea plants** — 7,943 species.

Species that are not in the pack are exactly where step 2 says "none of these" and step 3 takes over.

## Build

Requirements: Android Studio (AGP 9), JDK 17+, Android SDK 36.

1. Create a Firebase project, add an Android app with package `aromisoft.android.product.speciesid`,
   enable **AI Logic** (Gemini Developer API) and **App Check**, and put `google-services.json` in `app/`.
2. Optional: add a debug token in the Firebase console (App Check → Manage debug tokens) and put it in
   `local.properties`:
   ```
   natureask.appCheckDebugSecret=YOUR-DEBUG-TOKEN
   ```
   With it, every debug install uses that token, so a shared test APK works without reading logcat.
3. `./gradlew :app:assembleDebug`

### Gemini Nano on a test phone

Gemini Nano 4 is in the AICore Developer Preview. On a supported phone: join the
`aicore-experimental` Google group, become a tester of Android AICore, update AICore (Beta) in
system services, and download **Gemini Nano 4 Fast** in the AICore app. Phones without it still
work: the quick check runs in the cloud instead.

## Code map

* `app/.../hybrid/HybridAi.java` — Firebase AI Logic models (on-device + cloud), prompts, parsing, warm-up, Nano status.
* `app/.../hybrid/AppCheckSetup.java` — App Check providers.
* `app/.../ui/HybridPanel.java` — the result-screen card that runs steps 2 and 3, and teaches the phone.
* `app/.../learn/` — learning loop storage (`LearnStore`) and the server-ready record format (`LearnFormat`).
* `app/.../engine/PersonalMemory.java` — step-1 match against confirmed examples.
* `tools/learncalib/` — script that tuned the match threshold on iNaturalist photos.
* `app/.../ui/BenchmarkActivity.java`, `ui/LearnBench.java` — debug benchmark screens (identification and learning).
* `tools/evalset/` — `fetch_eval.py` (download the benchmark photos and their credits), `summarize.py` (tables from CSVs).
* `benchmarks/` — CSVs of the runs reported above.
* `app/.../hybrid/NameResolver.java` — maps older / synonym plant names to the region pack (GBIF).
* `app/.../hybrid/Routing.java` — routing, "not sure" and hybrid-receipt rules (unit-tested).
* `app/.../hybrid/Knowledge.java`, `ui/AskSheet.java` — plant card and offline follow-up questions.
* `app/.../hybrid/RemoteSettings.java` — Remote Config keys and defaults.
* `app/.../engine/` — on-device classifier (BioCLIP embeddings, scoring, pair answers).
* `tools/packbuild/` — Python scripts that build region packs from GBIF and BioCLIP 2.5 text embeddings.
  The US pack was built with:
  ```
  python gbif_species.py --labels empty.json --country US --kingdom-key 6 --min-records 10 --max-new 12000 --out work/us-plantae/species_all.jsonl
  python us_merge.py --kr-pack ../../app/src/main/assets/packs/kr-plantae --us work/us-plantae/species_all.jsonl --out work/us-plantae/merged
  python cultivated_species.py --species work/us-plantae/merged/species_all.jsonl --curated data/cultivated_kr_curated.csv --place-id 1 --min-inat 30 ...
  python encode_text.py --ckpt-dir <bioclip-2.5-vith14> --species <rows to encode> --out work/us-plantae/merged/us_encoded.npy
  python build_pack.py --encoded kr_reuse.npy us_encoded.npy --pack-id us-plantae --region US --crops 3 ...
  ```

## Credits

BioCLIP 2.5 Mobile (Nate Hamilton, MIT), BioCLIP 2.5 (Imageomics Institute, MIT), OpenCLIP, ONNX Runtime,
GBIF.org, iNaturalist observers (CC0 / CC BY; benchmark photo credits are written by `fetch_eval.py` to `credits.csv`), Wikipedia (CC BY-SA), Firebase AI Logic and Gemini (Google).
AI results can be wrong — never decide edibility or medicinal use from this app.

## License

Apache License 2.0 — see `LICENSE`.
