#!/usr/bin/env python3
"""Stage 6 verification: precision/recall of Instant Horizons' rendered
structure placements against a vanilla truth world's structure starts.

Inputs:
  truthCsv - from extract_structures_mca.py (type,chunkX,chunkZ)
  oursCsv  - from a pregen run with -Dinstanthorizons.structureCsv=<path>
             (kind,entry,chunkX,chunkZ,blockX,blockZ,status)
  radius   - chunk radius to score over (both sides filtered to |c| <= radius)

Scoring is per structure GROUP at exact-chunk granularity:
  village   = the five village styles combined (style accuracy reported
              separately: a plains-vs-taiga disagreement is still a correctly
              placed village on the horizon)
  monument / desert_pyramid / jungle_pyramid / pillager_outpost / mansion

precision = rendered placements that are real starts / rendered placements
recall    = real starts that we rendered / real starts

Out-of-scope truth types (buried/underground/igloo/shipwreck...) are ignored.

Usage:
  python verify_structures.py <truthCsv> <oursCsv> <radiusChunks> [--details]
"""
import json
import sys

# truth type -> scoring group (surface structures in scope only)
GROUPS = {
    "village_plains": "village", "village_desert": "village",
    "village_savanna": "village", "village_snowy": "village",
    "village_taiga": "village",
    "monument": "monument",
    "desert_pyramid": "desert_pyramid",
    "jungle_pyramid": "jungle_pyramid",
    "pillager_outpost": "pillager_outpost",
    "mansion": "mansion",
}


def load_truth(path, radius):
    out = {}  # (group, cx, cz) -> truth type
    if path.endswith(".json"):  # struct_extract.py output
        for s in json.load(open(path))["structures"]:
            t = s["type"].split(":", 1)[-1]
            cx, cz = s["chunkX"], s["chunkZ"]
            if t not in GROUPS or abs(cx) > radius or abs(cz) > radius:
                continue
            out[(GROUPS[t], cx, cz)] = t
        return out
    with open(path) as f:
        next(f)
        for line in f:
            t, cx, cz = line.strip().split(",")
            cx, cz = int(cx), int(cz)
            if t not in GROUPS or abs(cx) > radius or abs(cz) > radius:
                continue
            out[(GROUPS[t], cx, cz)] = t
    return out


def load_ours(path, radius):
    rendered = {}   # (group, cx, cz) -> entry
    rejected = {}   # (group, cx, cz) -> (entry-or-dash, status)
    with open(path) as f:
        next(f)
        for line in f:
            kind, entry, cx, cz, _bx, _bz, status = line.strip().split(",")
            cx, cz = int(cx), int(cz)
            if abs(cx) > radius or abs(cz) > radius:
                continue
            group = {"VILLAGE": "village", "MONUMENT": "monument",
                     "DESERT_PYRAMID": "desert_pyramid", "JUNGLE_TEMPLE": "jungle_pyramid",
                     "OUTPOST": "pillager_outpost", "MANSION": "mansion"}[kind]
            if status == "rendered":
                rendered[(group, cx, cz)] = entry
            else:
                rejected[(group, cx, cz)] = (entry, status)
    return rendered, rejected


def main():
    truth_csv, ours_csv, radius = sys.argv[1], sys.argv[2], int(sys.argv[3])
    details = "--details" in sys.argv

    truth = load_truth(truth_csv, radius)
    rendered, rejected = load_ours(ours_csv, radius)

    groups = sorted({g for (g, _, _) in truth} | {g for (g, _, _) in rendered})
    report = {"radiusChunks": radius, "groups": {}}
    misses = []
    for group in groups:
        t_keys = {k for k in truth if k[0] == group}
        r_keys = {k for k in rendered if k[0] == group}
        tp = t_keys & r_keys
        false_pos = r_keys - t_keys
        false_neg = t_keys - r_keys
        # how many of our misses were placements we probed but biome-rejected
        rejected_real = {k for k in false_neg if k in rejected}
        style_ok = None
        if group == "village":
            style_ok = sum(1 for k in tp if truth[k] == rendered[k])
        report["groups"][group] = {
            "truthStarts": len(t_keys),
            "rendered": len(r_keys),
            "truePositives": len(tp),
            "precision": round(len(tp) / len(r_keys), 4) if r_keys else None,
            "recall": round(len(tp) / len(t_keys), 4) if t_keys else None,
            "falsePositives": len(false_pos),
            "falseNegatives": len(false_neg),
            "falseNegativesWeBiomeRejected": len(rejected_real),
            **({"styleMatchesAmongTP": style_ok} if style_ok is not None else {}),
        }
        for k in sorted(false_pos):
            misses.append(f"FALSE-POS {group} chunk[{k[1]},{k[2]}] ours={rendered[k]} (no truth start)")
        for k in sorted(false_neg):
            why = f"ours={rejected[k][1]}" if k in rejected else "ours=never probed/rendered"
            misses.append(f"FALSE-NEG {group} chunk[{k[1]},{k[2]}] truth={truth[k]} {why}")
        if group == "village":
            for k in sorted(tp):
                if truth[k] != rendered[k]:
                    misses.append(f"STYLE     village chunk[{k[1]},{k[2]}] truth={truth[k]} ours={rendered[k]}")

    print(json.dumps(report, indent=2))
    if details or misses:
        print(f"\n--- misses ({len(misses)}) ---")
        for m in misses:
            print(m)


if __name__ == "__main__":
    main()
