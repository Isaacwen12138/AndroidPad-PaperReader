#!/usr/bin/env bash
set -euo pipefail

ASSETS_DIR="app/src/main/assets/viewer/vendor"
mkdir -p "${ASSETS_DIR}/katex"

echo "Downloading markdown-it 14.1.0..."
curl -fsSL "https://cdn.jsdelivr.net/npm/markdown-it@14.1.0/dist/markdown-it.min.js" \
  -o "${ASSETS_DIR}/markdown-it.min.js"

echo "Downloading KaTeX 0.16.11 (JS, CSS, auto-render, fonts)..."
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

curl -fsSL "https://github.com/KaTeX/KaTeX/releases/download/v0.16.11/katex.tar.gz" \
  -o "${TMP_DIR}/katex.tar.gz"
tar -xzf "${TMP_DIR}/katex.tar.gz" -C "${TMP_DIR}"

cp "${TMP_DIR}/katex/katex.min.js" "${ASSETS_DIR}/katex/"
cp "${TMP_DIR}/katex/katex.min.css" "${ASSETS_DIR}/katex/"
cp "${TMP_DIR}/katex/contrib/auto-render.min.js" "${ASSETS_DIR}/katex/"
rm -rf "${ASSETS_DIR}/katex/fonts"
cp -r "${TMP_DIR}/katex/fonts" "${ASSETS_DIR}/katex/fonts"

echo "Offline viewer vendor assets ready in ${ASSETS_DIR}"
ls -lh "${ASSETS_DIR}" "${ASSETS_DIR}/katex"
