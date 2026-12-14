#!/usr/bin/env bash
# End-to-end acceptance of spec section 11 against the docker compose stack (DEMO_MODE=true).
#
#   scripts/acceptance.sh                 # docker compose up --build -d, then steps 1-9
#   scripts/acceptance.sh --skip-up       # the stack is already running
#   scripts/acceptance.sh --steps 6,7     # selected steps only
#
# Needs: docker compose v2, python3 (>= 3.10). Creates scripts/acceptance/.venv on first run.
# Takes about 25-40 minutes (the fan_failure step waits for the ML residual over model hours).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
venv="$here/acceptance/.venv"
# Linux/macOS: .venv/bin/python; Windows (Git Bash): .venv/Scripts/python.exe
vpy() { if [ -x "$venv/bin/python" ]; then echo "$venv/bin/python"; else echo "$venv/Scripts/python.exe"; fi; }
if [ ! -x "$venv/bin/python" ] && [ ! -x "$venv/Scripts/python.exe" ]; then
  py=""
  for c in python3 python py; do
    if command -v "$c" >/dev/null 2>&1 && "$c" -c 'import sys; sys.exit(sys.version_info < (3, 10))' 2>/dev/null; then
      py="$c"; break
    fi
  done
  [ -n "$py" ] || { echo "Python >= 3.10 not found (tried python3, python, py)" >&2; exit 1; }
  "$py" -m venv "$venv"
  "$(vpy)" -m pip install -q -r "$here/acceptance/requirements.txt"
fi
exec "$(vpy)" "$here/acceptance/acceptance.py" "$@"
