"""Recompute the README benchmark tables from the CSVs the app's Benchmark screen writes.

  python summarize.py ../../benchmarks/2026-11-19_identify_257.csv
  python summarize.py ../../benchmarks/2026-11-19_learning_121.csv

Identification CSV (results_*.csv): one row per photo; step 1, Gemini Nano and cloud Gemini all ran,
then the app's routing is applied: easy case + Nano picked step 1's answer = settled on the phone,
everything else goes to the cloud.
Learning CSV (learn_*.csv): one row per plant; the 2nd photo before and after learning the 1st.
"""
import csv
import sys

HOUSE = {"Carissa macrocarpa", "Chlorophytum comosum", "Crassula ovata", "Dracaena trifasciata",
         "Epipremnum aureum", "Ficus benjamina", "Ficus elastica", "Monstera deliciosa",
         "Philodendron hederaceum"}


def pct(k, n):
    return "%d / %d (%.1f%%)" % (k, n, 100.0 * k / n) if n else "0 / 0"


def identify(rows):
    one = lambda r, k: r[k] == "1"
    n = len(rows)
    cloud = [r for r in rows if not r["cloud_err"]]
    settled = [r for r in rows if one(r, "easy") and r["nano_choice"] == "1" and not r["nano_err"]]
    sure = [r for r in rows if r in settled or (r["cloud_conf"] == "high" and not r["cloud_err"])]
    unsure = [r for r in rows if r not in sure]
    final = lambda r: one(r, "step1_ok") if r in settled else one(r, "cloud_ok")
    print("photos", n, "| cloud errors", n - len(cloud))
    print("step 1 top-1 correct      ", pct(sum(one(r, "step1_ok") for r in rows), n))
    print("settled on the phone      ", pct(len(settled), n), "correct", pct(sum(final(r) for r in settled), len(settled)))
    print("sent to cloud             ", pct(n - len(settled), n))
    print("cloud species correct     ", pct(sum(one(r, "cloud_ok") for r in cloud), len(cloud)),
          "| genus", pct(sum(one(r, "cloud_genus_ok") for r in cloud), len(cloud)))
    for name, sel in (("  house plants", lambda r: r["truth"] in HOUSE), ("  outdoor", lambda r: r["truth"] not in HOUSE)):
        c = [r for r in cloud if sel(r)]
        print(name.ljust(26), pct(sum(one(r, "cloud_ok") for r in c), len(c)))
    print("shown as sure             ", pct(len(sure), n), "correct", pct(sum(final(r) for r in sure), len(sure)))
    print("shown as 'not sure'       ", pct(len(unsure), n), "correct", pct(sum(final(r) for r in unsure), len(unsure)))
    print("final answer (hybrid)     ", pct(sum(final(r) for r in rows), n))
    print("phone only, no cloud      ", pct(sum(one(r, "nano_ok") if r["nano_choice"] not in ("", "0") else one(r, "step1_ok") for r in rows), n))


def learning(rows):
    one = lambda r, k: r[k] == "1"
    n = len(rows)
    learned = [r for r in rows if one(r, "learned")]
    print("plants", n, "| cloud errors", sum(1 for r in rows if r["cloud_err"]))
    print("learned memory matched    ", pct(len(learned), n), "right plant", pct(sum(one(r, "learned_ok") for r in learned), len(learned)))
    for ph in ("before", "after"):
        s = [r for r in rows if one(r, ph + "_settled")]
        print("%-6s settled on phone   " % ph, pct(len(s), n), "correct", pct(sum(one(r, ph + "_ok") for r in s), len(s)))
        print("%-6s cloud calls        " % ph, pct(n - len(s), n), "| final correct", pct(sum(one(r, ph + "_ok") for r in rows), n))
    b = sum(1 for r in rows if not one(r, "before_settled"))
    a = sum(1 for r in rows if not one(r, "after_settled"))
    print("cloud calls saved         ", pct(b - a, b))


def main():
    rows = list(csv.DictReader(open(sys.argv[1], encoding="utf-8")))
    (learning if "learned" in rows[0] else identify)(rows)


if __name__ == "__main__":
    main()
