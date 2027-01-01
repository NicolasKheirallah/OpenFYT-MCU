#!/usr/bin/env bash
# Optional NOR / standard-camera USB updates. Reserve the final 512 bytes for legacy settings migration.
set -euo pipefail
out=${1:?output directory required}
compiler=${2:-clang}
case "$compiler" in clang|gcc) ;; *) echo "expected clang or gcc" >&2; exit 2 ;; esac
mkdir -p "$out"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export OPENFYT_OBJECT_CACHE=${OPENFYT_OBJECT_CACHE:-"$tmp/objects"}
version=$(cd target/n32g031 && python3 -c 'import build; print(build.RELEASE)')
for tv in tv-ir no-tv-ir; do
  dir="$tmp/$tv"
  set -- --tv-ir
  if [[ $tv == no-tv-ir ]]; then set -- --without tv-ir; fi
  echo "L7870 NOR standard / $compiler / $tv"
  python3 target/n32g031/build.py "$dir" --platform L7870 --compiler "$compiler" \
    --max-size 50688 --profile full --dsp-gate --amp-cycle-max 3 "$@"
  python3 .github/workflows/check_flash_budget.py "$dir/openfyt.bin" "$dir/openfyt.elf"
  name="OpenFYT-MCU-v$version-L7870-NOR-standard-dsp-cycle3-$tv-$compiler.zip"
  (cd "$dir" && zip -q "../$name" Stm32ud.bin && unzip -tq "../$name")
done
python3 - "$tmp" <<'PY'
import sys
from pathlib import Path
sys.path.insert(0, 'target/n32g031')
from update import blocks_of
full, trimmed = [(Path(sys.argv[1]) / name / 'Stm32ud.bin').read_bytes() for name in ('tv-ir', 'no-tv-ir')]
for image in (full, trimmed):
    blocks_of(image)
if len(trimmed) >= len(full):
    raise SystemExit('Removing TV IR did not reduce the image size')
print('TV IR cost: %d bytes' % (len(full) - len(trimmed)))
PY
mv "$tmp"/*.zip "$out/"
