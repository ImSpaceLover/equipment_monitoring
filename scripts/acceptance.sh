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
if [ ! -x "$venv/bin/python" ]; then
  python3 -m venv "$venv"
  "$venv/bin/pip" install -q -r "$here/acceptance/requirements.txt"
fi
exec "$venv/bin/python" "$here/acceptance/acceptance.py" "$@"
