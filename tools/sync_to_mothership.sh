#!/bin/bash
# Stage 6 dev loop helper: push the working set from HIVEMIND (edits/git) to
# AI-MOTHERSHIP (all compute), which syncs by scp rather than git remotes.
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="mothership:C:/Users/andre/instant-horizons"
scp "$ROOT"/src/main/java/dev/instanthorizons/*.java "$DEST/src/main/java/dev/instanthorizons/"
scp "$ROOT"/tools/*.py "$DEST/tools/"
scp "$ROOT"/README.md "$ROOT"/KNOWN-ISSUES.md "$ROOT"/PLAN.md "$DEST/"
echo "synced."
