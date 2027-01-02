"""Measure each L7870 exclusion independently, with identical DSP and cycling settings."""
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import build


def measure(directory, compiler):
    checker = build.HERE.parents[1] / '.github/workflows/check_flash_budget.py'
    baseline = None
    failures = []
    cases = [(name, name, ()) for name in build.PROFILES]
    cases += [('without-' + name, 'full', (name,)) for name in build.FEATURES]
    print('variant,flash,bytes_saved,margin')
    for label, profile, omitted in cases:
        out = directory / label
        defines = build.variant_defines() + build.profile_defines(
            profile, omitted, dsp_gate=True, tv_ir=profile == 'full' and 'tv-ir' not in omitted)
        try:
            image = build.build(out, defines, compiler, build.APP_LIMIT)
            subprocess.run([sys.executable, checker, out / 'openfyt.bin', out / 'openfyt.elf'],
                           stdout=subprocess.DEVNULL, check=True)
        except build.TooLarge as error:
            # Every case here has the optional DSP gate. Report it and measure the rest.
            build.warn('%s profile build, %s: %s' % (label, compiler, error))
            continue
        except (SystemExit, subprocess.CalledProcessError) as error:
            failures.append(label)
            print(label, str(error)[:120], file=sys.stderr)
            continue
        if label == 'full':
            baseline = len(image)
        print(label, len(image), baseline-len(image) if baseline else '', build.APP_LIMIT-len(image), sep=',')
    if failures:
        raise SystemExit('Failed: ' + ', '.join(failures))


if __name__ == '__main__':
    measure(Path(sys.argv[1]), sys.argv[2])
