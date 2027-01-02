"""Check the exact MCU payloads shipped in USB ZIPs and Companion downloads."""
import sys
from itertools import product
from pathlib import Path
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'target/n32g031'))
from build import CONTAINER, MAGIC, CHECK_AT, RELEASE, container, variant_defines
from update import blocks_of


def verify(directory):
    expected = set()
    for platform, branch, camera in product(('L7870', 'L6315'), ('NOR', 'SHTU', 'YIN', 'AYI'), ('standard', 'E60')):
        name = f'OpenFYT-MCU-v{RELEASE}-{platform}-{branch}-{camera}.zip'
        expected.add(name)
        member = 'Stm32ud.bin' if platform == 'L7870' else CONTAINER
        with ZipFile(directory / name) as archive:
            if archive.namelist() != [member]:
                raise ValueError(f'{name}: expected only {member}')
            payload = archive.read(member)
        if platform == 'L6315':
            update = payload[0x1000:]
            if payload != container(update):
                raise ValueError(f'{name}: invalid N32 container')
        else:
            update = payload
            suffix = '' if branch == 'NOR' else '_' + branch
            raw = 'Stm32ud' + suffix + ('_E60' if camera == 'E60' else '') + '.bin'
            expected.add(raw)
            if update != (directory / raw).read_bytes():
                raise ValueError(f'{name}: differs from {raw}')
        blocks_of(update)  # Boot vectors, family, checksum, image length and CRC.
        if update[CHECK_AT:CHECK_AT + len(MAGIC)] != MAGIC:
            raise ValueError(f'{name}: missing OpenFYT integrity header')
        defines = variant_defines(branch, e60=camera == 'E60', platform=platform)
        family, version = (item.split('"')[1].encode() for item in defines[:2])
        if platform == 'L7870':
            version += b'+F60001'  # Three amplifier starts, only TV IR omitted.
            if len(update) - 1 > 50688:
                raise ValueError(f'{name}: overlaps the old settings page at 0x0800E600')
        else:
            version += b'+F00001'  # Only TV IR omitted.
        # Ignore the build timestamp when checking a downloaded artifact.
        actual = update[0x280:0x300].split(b'\0')[0]
        if update[0x200:0x280].split(b'\0')[0] != family or actual[19:] != version[19:]:
            raise ValueError(f'{name}: unexpected family or version {actual!r}')
    extra = {p.name for p in directory.iterdir()} - expected
    if extra:
        raise ValueError(f'Unexpected release files: {sorted(extra)}')
    print(f'Verified {len(expected)} MCU assets for v{RELEASE}')


if __name__ == '__main__':
    verify(Path(sys.argv[1]))
