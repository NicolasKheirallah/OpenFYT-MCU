"""Host side of the resident bootloader's update protocol, without any I/O.

Feed received bytes in and send returned bytes out. The caller owns the link, so this
module cannot reach hardware by itself. The unit's own updater speaks the same protocol
and takes the same Stm32ud.bin file.
"""
from build import APP_LIMIT, CHECK_AT, CHECK_END, MAGIC, crc_of

BLOCK = 256
HEADER_BLOCK = 2                 # The one the bootloader inspects before it erases anything.
FAMILY = b'N32G031.Page0_5K.Flash64K.FYT.'
ERRORS = {0xF001: 'image family rejected', 0xF002: 'image too large', 0xF004: 'flash write failed'}


def frame(payload):
    body = len(payload).to_bytes(2, 'big') + bytes(payload)
    check = 0
    for value in body:
        check ^= value
    return b'\x88\x55' + body + bytes([check])


def frames(data, sizes=range(0x10000)):
    """Split a byte stream into (payloads of these sizes, leftover bytes)."""
    out, junk, at = [], bytearray(), 0
    while at < len(data):
        if data[at:at + 2] == b'\x88\x55' and at + 5 <= len(data):
            size = int.from_bytes(data[at + 2:at + 4], 'big')
            end = at + 5 + size
            if size in sizes and end <= len(data) and frame(data[at + 4:end - 1]) == data[at:end]:
                out.append(bytes(data[at + 4:end - 1]))
                at = end
                continue
        junk.append(data[at])
        at += 1
    return out, bytes(junk)


class UpdateError(Exception):
    pass


def check_openfyt(image):
    """Refuse a damaged OpenFYT image. Other images, such as the original's, carry no check fields."""
    magic = image[CHECK_AT:CHECK_AT + 4] == MAGIC
    if not magic and b'OpenFYT' not in image[0x280:0x300]:
        return                                   # Either mark alone calls for the check.
    if len(image) > 0xC800:
        raise UpdateError('OpenFYT image exceeds 50 KiB limit (would overlap settings)')
    length = int.from_bytes(image[CHECK_AT + 4:CHECK_AT + 8], 'little')
    stored = int.from_bytes(image[CHECK_END - 4:CHECK_END], 'little')
    if not magic or length != len(image) or stored != crc_of(image):
        raise UpdateError('damaged OpenFYT image: its length or CRC-32 does not match. Build or copy it again')


def blocks_of(update_file, limit=APP_LIMIT):
    """Check an update file and return its application blocks."""
    if not isinstance(limit, int) or limit <= 0 or limit > APP_LIMIT or limit % BLOCK:
        raise UpdateError('invalid application limit')
    if sum(update_file) & 0xFF != 0xFF:
        raise UpdateError('checksum mismatch')
    image = update_file[:-1]
    if len(image) < 0x340 or image[0x200:0x200 + len(FAMILY)] != FAMILY:
        raise UpdateError('not an application for this controller family')
    if len(image) > limit:
        raise UpdateError('application does not fit (%d > %d bytes)' % (len(image), limit))
    stack, entry = (int.from_bytes(image[i:i + 4], 'little') for i in (0, 4))
    if not (0x20000000 < stack <= 0x20002000 and entry & 1 and 0x080020C0 <= entry < 0x08002000 + len(image)):
        raise UpdateError('bad stack or entry address')
    check_openfyt(image)
    return [image[i:i + BLOCK].ljust(BLOCK, b'\xff') for i in range(0, len(image), BLOCK)]


class Updater:
    """States: waiting, checking, writing, done, failed."""

    def __init__(self, update_file):
        self.blocks = blocks_of(update_file)
        self.state, self.error, self.received, self.sent = 'waiting', None, b'', None

    def start(self):
        """Ask a running application to hand over to its bootloader."""
        return frame(b'\xeb\x00\x01')

    def _block(self, index):
        self.sent = index
        return frame(b'\xec' + index.to_bytes(2, 'big') + len(self.blocks).to_bytes(2, 'big') + self.blocks[index])

    def feed(self, data):
        payloads, self.received = frames(self.received + data)
        self.received = self.received[-300:]
        out = b''
        for payload in payloads:
            if payload[:1] == b'\xea' and len(payload) == 3 and self.state not in ('done', 'failed'):
                out = self._status(int.from_bytes(payload[1:], 'big')) or out
        return out

    def _status(self, status):
        if status in ERRORS:
            self.state, self.error = 'failed', ERRORS[status]
        elif status == 0xF005:
            self.state = 'done'
            return frame(b'\xeb\x00\x00')           # Leave the bootloader and start the application.
        elif status == 0xF003:                       # Waiting, nothing started.
            self.state = 'waiting'
            return self.start()
        elif status == 0xF006:                       # Header accepted.
            self.state = 'writing'
            return self._block(0)
        elif status == 0xF007:
            return b''                              # Last block verified; F005 is still required.
        elif status < 0xF000 and self.state == 'writing':
            # Progress names the wanted block. Repeats mean that the last one was lost.
            if status < len(self.blocks):
                return self._block(status)
        elif status == 2 and self.state in ('waiting', 'checking'):
            self.state = 'checking'
            return self._block(HEADER_BLOCK)
        return b''
