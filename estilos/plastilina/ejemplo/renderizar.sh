#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
: "${CHROME_BIN:?Indica la ruta absoluta de Chromium o Chrome Headless Shell}"
export CHROME_BIN
out="${1:-$PWD/germinacion.mp4}"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
node render.mjs "$tmp/frames" all
python3 foley.py "$tmp/foley.wav"
ffmpeg -v error -y -framerate 15 -i "$tmp/frames/%03d.jpg" -i "$tmp/foley.wav" -vf fps=30 -t 8 -c:v libx264 -pix_fmt yuv420p -crf 18 -preset fast -c:a aac -b:a 128k -af volume=12dB -movflags +faststart "$out"
