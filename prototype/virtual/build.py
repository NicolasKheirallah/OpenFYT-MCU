"""Build the Cortex-M0 virtual target without a vendor SDK."""
import argparse
from pathlib import Path
import os
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
RUNTIME = HERE.parent / "runtime"

def linker():
    if os.environ.get("OPENFYT_LD"):
        return os.environ["OPENFYT_LD"]
    if shutil.which("ld.lld"):
        return "ld.lld"
    sdk = Path(os.environ.get("ANDROID_HOME", Path.home()/"Library/Android/sdk"))
    options = sorted(sdk.glob("ndk/*/toolchains/llvm/prebuilt/*/bin/ld.lld"))
    if options:
        return str(options[-1])
    raise SystemExit("Install ld.lld or set OPENFYT_LD")

def build(out, runtime):
    out.mkdir(exist_ok=True, parents=True)
    objects = []
    for src in (HERE/"start.S", HERE/"main.c", HERE/"board.c", *runtime):
        obj = out / (src.stem + ".o")
        flags = [] if src.suffix == ".S" else ["-std=c17", "-Wall", "-Wextra", "-Werror",
            "-Wconversion", "-Wshadow", "-ffreestanding", "-fno-builtin", "-fstack-usage", "-Oz"]
        subprocess.run([os.environ.get("OPENFYT_CLANG","clang"), "--target=arm-none-eabi",
            "-mcpu=cortex-m0", "-mthumb", *flags, "-I", RUNTIME, "-c", src, "-o", obj], check=True)
        objects.append(obj)
    subprocess.run([linker(), "-T", HERE/"memory.ld", "--fatal-warnings", "--no-undefined",
                    "-Map="+str(out/"virtual.map"), *objects, "-o", out/"virtual.elf"], check=True)

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    parser.add_argument("runtime", type=Path, nargs="*", help="defaults to every runtime source")
    args = parser.parse_args()
    build(args.out, args.runtime or sorted(RUNTIME.glob("*.c")))
