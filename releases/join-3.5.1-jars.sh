#!/bin/sh
# Joins the 3.5.1 jar parts in this folder (Linux/macOS) and checks them against SHA256SUMS-3.5.1.txt.
cd "$(dirname "$0")" || exit 1
for v in cuda cpu; do
  J="terrain-diffusion-mc-3.5.1-$v+26.3.jar"
  ls "$J".part* >/dev/null 2>&1 || continue
  cat "$J".part* > "$J" && echo "joined $J"
done
sha256sum -c --ignore-missing SHA256SUMS-3.5.1.txt
