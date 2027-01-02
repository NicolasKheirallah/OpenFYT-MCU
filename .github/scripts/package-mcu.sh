#!/usr/bin/env bash
set -euo pipefail

out=$1
mkdir -p "$out"
out=$(cd "$out" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export OPENFYT_OBJECT_CACHE=${OPENFYT_OBJECT_CACHE:-"$tmp/objects"}
version=$(cd target/n32g031 && python3 -c 'import build; print(build.RELEASE)')

package() {
  local platform=$1 dir="$tmp/$1" branch camera name suffix file
  mkdir "$dir"
  for branch in NOR SHTU YIN AYI; do
    for camera in standard E60; do
      name="OpenFYT-MCU-v$version-$platform-$branch-$camera"
      echo "$name"
      suffix=""
      if [[ $branch != NOR ]]; then suffix="_$branch"; fi
      set -- --platform "$platform" --variant "$branch"
      if [[ $camera == E60 ]]; then
        suffix="${suffix}_E60"
        set -- "$@" --e60
      fi
      python3 target/n32g031/build.py "$dir" "$@"
      if [[ $platform == L7870 ]]; then
        file=Stm32ud.bin
        cp "$dir/$file" "$out/Stm32ud$suffix.bin"
      else
        file=mcuall6315.bin
      fi
      (cd "$dir" && zip -q "$name.zip" "$file" && unzip -tq "$name.zip")
      mv "$dir/$name.zip" "$out/"
    done
  done
}

# Both platforms at once. The check below fails if either left a file out.
package L7870 & first=$!
package L6315 & second=$!
rc=0
wait "$first" || rc=$?
wait "$second" || rc=$?
if (( rc )); then exit "$rc"; fi

python3 .github/scripts/verify-mcu.py "$out"
