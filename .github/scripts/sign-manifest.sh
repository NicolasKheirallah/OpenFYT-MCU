#!/usr/bin/env bash
# Run after all per-file signatures are in place, before publication.
set -euo pipefail
export LC_ALL=C
cd "${1:?release directory required}"
test -s toolchain.txt
test ! -e SHA256SUMS
test ! -e SHA256SUMS.sig
printf 'tag=%s\ncommit=%s\n' "${GITHUB_REF_NAME:?}" "${GITHUB_SHA:?}" >source.txt
assets=(*)
for file in "${assets[@]}"; do
  [[ -f "$file" && ! -L "$file" && "$file" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]] || exit 1
done
sha256sum "${assets[@]}" >SHA256SUMS
openssl dgst -sha256 -sign <(printf '%s\n' "${PRIVATE_KEY:?Missing release key}") -out SHA256SUMS.sig SHA256SUMS
openssl dgst -sha256 -verify <(printf '%s\n' "${PUBLIC_KEY:?Missing verification key}") -signature SHA256SUMS.sig SHA256SUMS
sha256sum -c SHA256SUMS
