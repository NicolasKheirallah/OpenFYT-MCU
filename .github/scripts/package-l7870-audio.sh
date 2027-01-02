#!/usr/bin/env bash
# Optional NOR / standard-camera USB updates. build.py warns when one leaves no room for legacy settings
# migration. One that does not fit the slot is skipped with a warning.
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
  rc=0
  python3 target/n32g031/build.py "$dir" --platform L7870 --compiler "$compiler" \
    --profile full --dsp-gate --amp-cycle-max 3 "$@" || rc=$?
  if (( rc == 3 )); then continue; fi
  (( rc == 0 )) || exit "$rc"
  python3 .github/workflows/check_flash_budget.py "$dir/openfyt.bin" "$dir/openfyt.elf"
  name="OpenFYT-MCU-v$version-L7870-NOR-standard-dsp-cycle3-$tv-$compiler.zip"
  (cd "$dir" && zip -q "../$name" Stm32ud.bin && unzip -tq "../$name")
done
python3 - "$tmp" <<'PY'
import sys
from pathlib import Path
sys.path.insert(0, 'target/n32g031')
from update import blocks_of
built = [p.read_bytes() for name in ('tv-ir', 'no-tv-ir') if (p := Path(sys.argv[1]) / name / 'Stm32ud.bin').exists()]
for image in built:
    blocks_of(image)
if len(built) == 2:
    full, trimmed = built
    if len(trimmed) >= len(full):
        raise SystemExit('Removing TV IR did not reduce the image size')
    print('TV IR cost: %d bytes' % (len(full) - len(trimmed)))
PY
for zip in "$tmp"/*.zip; do
  if [[ -f $zip ]]; then mv "$zip" "$out/"; fi
done
