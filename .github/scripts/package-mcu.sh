#!/usr/bin/env bash
set -euo pipefail

out=$1
mkdir -p "$out"
out=$(cd "$out" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export OPENFYT_OBJECT_CACHE="$tmp/objects"
version=$(cd target/n32g031 && python3 -c 'import build; print(build.RELEASE)')
for platform in L7870 L6315; do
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
      python3 target/n32g031/build.py "$tmp" "$@"
      if [[ $platform == L7870 ]]; then
        file=Stm32ud.bin
        cp "$tmp/$file" "$out/Stm32ud$suffix.bin"
      else
        file=mcuall6315.bin
      fi
      (cd "$tmp" && zip -q "$name.zip" "$file" && unzip -tq "$name.zip")
      mv "$tmp/$name.zip" "$out/"
    done
  done
done

python3 .github/scripts/verify-mcu.py "$out"
