"""Compare the replacement with an original firmware image, both in the machine model.

    python3 compare.py openfyt.bin ORIGINAL.hex [--detail]

The original image is supplied by the person running this and is never stored here.
Both applications start through the original's own bootloader. A difference is a
failure unless it is listed in ACCEPTED together with the reason.
"""
import argparse
import ast
import json
import re
from pathlib import Path

# Keep synthetic trace tests runnable without an emulator.
AUDIO_PINS = {'A13', 'B6', 'B13', 'F0', 'F1', 'A12'}
AUDIO_FRAME = re.compile(r'^(?:0100(?:00(?:02|03|04|05|10|11)|(?:04|10|30|56|fd)..)|01011000|01a1025a|0b06..)$')

# Repeated by either firmware without any stimulus. Compared separately by 'idle'.
PERIODIC = re.compile(r'^(010000(01|20|21|22|31|32)|01001700|01008800|010005f2|0100d1..|0100d2..|'
                      r'01000601|0a..0000|01012101|01002302|01000406)$')


def send(*payload):
    return lambda m: m.send(*payload)


def wait(ms):
    return lambda m: m.run(ms)


def level(port, number, value):
    return lambda m: m.set_input(port, number, value)


def analog(channel, value):
    def apply(m):
        m.analog[channel] = value << 4
    return apply


COMMANDS = {
    'alive': (1, 0xAA, 0x60), 'state56': (1, 0xAA, 0x56), 'state80': (1, 0xAA, 0x80),
    'init': (1, 0, 0), 'mute': (1, 0, 5), 'query1c': (1, 0, 0x1C), 'beep': (1, 0, 0x52),
    'a0': (1, 0, 0xA0), 'a1': (1, 0, 0xA1), 'a2': (1, 0, 0xA2), 'f5': (1, 0, 0xF5), 'f6': (1, 0, 0xF6),
    'learn': (1, 0x10, 1), 'learn-off': (1, 0x10, 0), 'learn-clear': (1, 0x10, 2), 'state7a': (1, 0x7A, 5),
    'window-hour': (6, 0x23, 7), 'window-bad': (6, 0x23, 24), 'window-minute': (6, 0x24, 59),
    'window-end': (6, 0x25, 6), 'window-end2': (6, 0x26, 30), 'mask': (0x0A, 0x55, 0, 0),
    'backlight0': (0x0B, 3, 0), 'backlight75': (0x0B, 3, 75), 'backlight100': (0x0B, 3, 100),
    'backlight-bad': (0x0B, 3, 101), 'gain1': (0x0B, 5, 1), 'gain2': (0x0B, 5, 2), 'gain-bad': (0x0B, 5, 4),
    'bit3': (0x0C, 3, 1), 'bit13off': (0x0C, 13, 0), 'bit-bad': (0x0C, 16, 1),
    'clock': (0x0D, 26, 7, 21, 12, 30, 0), 'keymode': (0x32, 3, 2), 'keymode-bad': (0x32, 18, 2),
    'protocol': (0x61, 1, 2), 'baud': (0x67, 0, 0x4B, 0), 'fan-off': (0x7C, 0), 'fan-on': (0x7C, 1),
    'threshold': (0x7E, 2, 1, 0x40), 'tuple': (0xB6, 0, 1, 2, 3), 'tuple-mode': (0xB6, 2, 9, 9, 9),
    'panel-on': (0xC1, 1), 'panel-off': (0xC1, 2), 'panel-list': (0xC1, 4), 'e7': (0xE7, 1, 0),
    'infrared-76': (1, 0, 0x76), 'infrared-77': (1, 0, 0x77), 'notice20': (1, 1, 0x20),
    'echo-a1': (1, 2, 0xA1), 'echo-a3': (1, 2, 0xA3), 'query0a': (1, 0x0A, 0x40),
    'steer-option': (1, 0x10, 0x51), 'steer-option-off': (1, 0x10, 0x50), 'touch': (0xE6, 0, 200, 0, 100),
    'touch-corner': (0xE6, 0, 100, 0, 100), 'touch-off-screen': (0xE6, 3, 0x21, 0, 200),
    'panel-write-short': (0xC6, 1, 2, 3, 4),
    'noop40': (0x40, 1), 'noop42': (0x42, 1), 'unknown': (0x99, 1),
}
SCENARIOS = {'cmd ' + name: [send(*payload), wait(700)] for name, payload in COMMANDS.items()}
for code in (0, 3, 10, 11, 16, 22, 23):
    SCENARIOS['infrared %d' % code] = [send(1, 9, code), wait(150)]
LEARN = [send(1, 0x10, 1), wait(200), analog(6, 0x40), wait(300), send(0x35, 4), wait(100),
         analog(6, 0xFF), wait(200), send(1, 0x10, 0), wait(400)]
# The host's side of the shutdown handshake.
SUSPEND = [level('B', 12, 1), wait(31200), send(1, 0xAA, 0x5F), wait(100), send(1, 0xAA, 0x61), wait(3100),
           send(1, 0xAA, 0x62)]
SCENARIOS.update({
    'mute pin starts silent': [wait(6000)],
    'mute pin starts silent, then lifted': [wait(3000), send(1, 0, 0xA0), wait(1500)],
    'mute pin starts silent, then power dip': [wait(3000), level('B', 12, 1), wait(150), level('B', 12, 0), wait(6000)],
    'mute pin starts silent, then key command': [wait(3000), send(0x30, 1, 1), wait(1500)],
    'mute then unmute': [send(1, 0, 5), wait(500), send(1, 0, 6), wait(1500)],
    'mute toggle': [send(1, 0, 5), wait(500), send(1, 0, 5), wait(1500)],
    'temp mute': [send(1, 0xAA, 0x71), wait(3200)],
    'amp on off': [send(1, 0, 0x57), wait(200), send(1, 0, 0x56), wait(200)],
    'amp after start': [send(1, 0, 0x57), wait(4500), send(1, 0, 0x56), wait(300), send(1, 0, 0x57), wait(300)],
    'amp and ignition off': [send(1, 0, 0x57), wait(4500), level('B', 12, 1), wait(3000)],
    'amp and low supply': [send(1, 0, 0x57), wait(4500), analog(1, 0x30), wait(2000)],
    'amp and soft off': [send(1, 0, 0x57), wait(4500), send(1, 0, 1), wait(2500)],
    'amp and host power cycle': [send(1, 0, 0x57), wait(4500), send(1, 0xAA, 0x70), wait(2000)],
    'antenna and short ignition loss': [send(1, 0, 0x63), wait(300), level('B', 12, 1), wait(1200), level('B', 12, 0), wait(5000)],
    'antenna and ignition off': [send(1, 0, 0x63), wait(300), level('B', 12, 1), wait(6000), level('B', 12, 0), wait(3000)],
    'antenna and soft off': [send(1, 0, 0x63), wait(300), send(1, 0, 1), wait(4500)],
    'mute then 56': [send(1, 0, 5), wait(300), send(1, 0xAA, 0x56), wait(500)],
    'mute then 60': [send(1, 0, 5), wait(300), send(1, 0xAA, 0x60), wait(1500)],
    'temp mute then 60': [send(1, 0xAA, 0x71), wait(1000), send(1, 0xAA, 0x60), wait(2500)],
    'mute and beep': [send(1, 0, 5), wait(300), send(1, 0, 0x52), wait(300)],
    'beep off': [send(1, 0, 0x53), wait(100), send(1, 0, 0x52), wait(300)],
    'mute and ignition': [send(1, 0, 5), wait(300), level('B', 12, 1), wait(3000), level('B', 12, 0), wait(500),
                          send(1, 0xAA, 0x60), wait(3000)],
    'mute and low supply': [send(1, 0, 5), wait(300), analog(1, 0x30), wait(1500), analog(1, 0xFF), wait(3500)],
    'mute and soft off': [send(1, 0, 5), wait(300), send(1, 0, 1), wait(1500)],
    'short ignition loss, silent host': [level('B', 12, 1), wait(1500), level('B', 12, 0), wait(4000)],
    'source changes': [step for code in (0x12, 0x12, 0x11, 0x1B, 0x1B, 0x12, 0x1E, 0x17, 0x10, 0x12, 0x10, 0x1B, 0x1A, 0x19, 0x1F)
                       for step in (send(1, 0, code), wait(200))],
    'audio sources': [send(1, 0, 0x1B), wait(100), send(1, 0, 0x12), wait(100), send(1, 0, 0x1E), wait(100), send(1, 0, 0xDE), wait(100)],
    'soft off': [send(1, 0, 1), wait(2500)],
    'host power cycle': [send(1, 0xAA, 0x70), wait(14000)],
    'reverse': [wait(3000), level('B', 2, 0), wait(3000), level('B', 2, 1), wait(3000)],
    'adapter send': [wait(3000), send(0xE9, 0x2E, 1, 2, 3), wait(200)],
    'adapter receive': [wait(3000), send(0xE9, 1), wait(100), lambda m: m.bus(b'\x2e\x81\x01\x00\x7d'), wait(200)],
    'adapter receive fd': [wait(3000), lambda m: m.bus(b'\xfd\x05\x24\x01\x00\x20'), wait(30),
                           lambda m: m.bus(b'\xfd\x05\x20\x01\x02\x00\x28'), wait(200)],
    'adapter receive fc': [wait(3000), lambda m: m.bus(b'\xfc\x05\x01\x31\x00\x37'), wait(200)],
    'adapter receive aa': [wait(3000), lambda m: m.bus(b'\xaa\x55\x03\x12\x01\x02\x03\x1a'), wait(30),
                           lambda m: m.bus(b'\x5a\xa5\x03\x12\x01\x02\x03\x1a'), wait(200)],
    'adapter receive unframed': [wait(3000), lambda m: m.bus(b'\x11\x22\x33\x44\x55\x66\x77'), wait(200)],
    'adapter receive long': [wait(3000), lambda m: m.bus(bytes([0x2E, 0x30, 48]) + bytes(range(48)) +
                             bytes([(~(0x30 + 48 + sum(range(48)))) & 0xFF])), wait(200)],
    'adapter busy line': [wait(3000)] + [step for i in range(6) for step in (
                          lambda m, k=i: m.bus(bytes([0x2E, 0x20, 2, k, 1, (~(0x20 + 2 + k + 1)) & 0xFF])),
                          send(0xE9, 0xFF), wait(10))] + [wait(200)],
    'adapter baud 19200': [wait(3000), send(0x67, 0x00, 0x4B, 0x00), wait(50),
                           send(0xE9, 0x2E, 0x81, 0x01, 0x01, 0x7C), wait(50),
                           lambda m: m.bus(b'\x2e\x81\x01\x00\x7d'), wait(200)],
    'adapter baud 57600': [wait(3000), send(0x67, 0x00, 0xE1, 0x00), wait(50),
                           send(0xE9, 0x2E, 0x81, 0x01, 0x01, 0x7C), wait(50),
                           lambda m: m.bus(b'\x2e\x81\x01\x00\x7d'), wait(200)],
    'adapter baud 115200': [wait(3000), send(0x67, 0x01, 0xC2, 0x00), wait(50),
                            send(0xE9, 0x2E, 0x81, 0x01, 0x01, 0x7C), wait(50),
                            lambda m: m.bus(b'\x2e\x81\x01\x00\x7d'), wait(200)],
    'adapter ignition off on': [wait(3000), lambda m: m.bus(b'\x2e\x81\x01\x00\x7d'), wait(100),
                                send(0xE9, 0xFF), wait(100),
                                level('B', 12, 1), wait(3000), level('B', 12, 0), wait(3000),
                                send(1, 0xAA, 0x60), wait(100),
                                lambda m: m.bus(b'\x2e\x20\x02\x01\x01\xdb'), wait(100),
                                send(0xE9, 0xFF), wait(200)],
    'adapter long send': [wait(3000), send(0xE9, *(i & 0xFF for i in range(270))), wait(300)],
    'protocol repeated': [send(0x61, 1, 2), wait(100), send(1, 0x7A, 5), wait(100), send(0x61, 1, 2), wait(700)],
    'steering learn': LEARN,
    'steering press': LEARN + [analog(6, 0x40), wait(300), analog(6, 0xFF), wait(300)],
    'steering repeat': LEARN + [send(0x32, 4, 1), wait(50), analog(6, 0x40), wait(1000), analog(6, 0xFF), wait(300)],
    'steering long': LEARN + [send(0x32, 4, 2), wait(50), analog(6, 0x40), wait(2500), analog(6, 0xFF), wait(300)],
    'steering short': LEARN + [send(0x32, 4, 2), wait(50), analog(6, 0x40), wait(500), analog(6, 0xFF), wait(500)],
    'panel key': [send(0xC1, 1), wait(100), send(0xC2, 9), wait(50), analog(0, 0x38), wait(300), analog(0, 0xFF),
                  wait(200), send(0xC1, 2), wait(200), analog(0, 0x38), wait(300), analog(0, 0xFF), wait(300)],
    'knob up': [analog(4, 0x55), wait(40), analog(4, 0x70), wait(40), analog(4, 0x98), wait(40), analog(4, 0xFF), wait(300)],
    'knob down': [analog(4, 0x98), wait(40), analog(4, 0x70), wait(40), analog(4, 0x55), wait(40), analog(4, 0xFF), wait(300)],
    'heartbeat missed': [send(6, 0x20, 3), wait(10000)],
    'heartbeat kept': [send(6, 0x20, 3), wait(2000), send(6, 0x20, 3), wait(2500), send(6, 0x20, 0xFF), wait(700)],
    'heartbeat and ignition off': [send(6, 0x20, 3), wait(1000), level('B', 12, 1), wait(4000), level('B', 12, 0), wait(3000)],
    'suspend delay applies once': [send(0x7F, 0, 1), wait(500), level('B', 12, 1), wait(3000), level('B', 12, 0), wait(3000),
                                   level('B', 12, 1), wait(34000)],
    'suspend delay with ignition off': [level('B', 12, 1), wait(5000), send(0x7F, 0, 3), wait(4000)],
    'long delay with ignition off': [level('B', 12, 1), wait(5000), send(0x7F, 1, 0), wait(4000)],
    'low supply': [analog(1, 0x30), wait(3000), analog(1, 0xFF), wait(3000)],
    'ignition off and suspend': SUSPEND + [wait(9500)],
    'ignition back while asked': [level('B', 12, 1), wait(31500), level('B', 12, 0), wait(4500)],
    'ignition back while confirming': [level('B', 12, 1), wait(31200), send(1, 0xAA, 0x5F), wait(1500),
                                       level('B', 12, 0), wait(4500)],
    'ignition back while settling': SUSPEND + [wait(4000), level('B', 12, 0), wait(5500)],
    'wake from suspend': SUSPEND + [wait(12000), level('B', 12, 0), wait(3500)],
    'wake without key pulse': [send(0x0A, 0, 0, 0)] + SUSPEND + [wait(12000), level('B', 12, 0), wait(3500)],
})
# The lines for sound, antenna, amplifier and handbrake. These start from settled().
LINES = {
    'stock option illumination': [level('B', 11, 0), wait(500), level('B', 11, 1), wait(1500)],
    'stock option signals': [level('F', 6, 0), wait(1800), level('F', 7, 0), wait(1800), level('F', 6, 1), wait(1800)],
    'stock option shutdown delay': [send(1, 0, 0x97), wait(200), send(0x7E, 0, 0, 5), wait(300),
                                    level('B', 12, 1), wait(3000), level('B', 12, 0), wait(500)],
    'stock option light window': [send(1, 0, 0x97), wait(300), send(13, 26, 1, 1, 12, 0, 0), wait(1500),
                                  send(13, 26, 1, 1, 21, 0, 0), wait(1500)],
    'stock option ignore reverse': [send(12, 0, 1), wait(200), level('B', 2, 0), wait(1500)],
    'stock option start stop': [send(12, 11, 1), wait(200), level('B', 12, 1), wait(2200)],
    'stock option camera power': [send(12, 13, 0), wait(200), level('B', 2, 0), wait(500),
                                  level('B', 2, 1), wait(3600)],
    'stock option reverse lighting': [send(12, 15, 1), wait(200), send(1, 0, 0xC7), wait(300),
                                      level('B', 2, 0), wait(500), level('B', 2, 1), wait(1000)],
}
for name, off, on in (('antenna', 0x62, 0x63), ('amplifier', 0x56, 0x57), ('handbrake', 0x42, 0x43)):
    LINES[name + ' on'] = [send(1, 0, on), wait(700)]
    LINES[name + ' on and off'] = [send(1, 0, on), wait(700), send(1, 0, off), wait(700)]
    # The setting outlives a full power cycle of the host, and the pin follows it.
    LINES[name + ' after host power cycle'] = [send(1, 0, on), wait(3000), send(1, 0xAA, 0x70), wait(14000),
                                                   send(1, 0xAA, 0x60), wait(500), send(1, 0, 0), wait(9000)]
    LINES[name + ' and suspend'] = [send(1, 0, on), wait(700)] + SUSPEND + [wait(9500)]
    LINES[name + ' and wake'] = [send(1, 0, on), wait(700)] + SUSPEND + [
        wait(12000), level('B', 12, 0), wait(3500), send(1, 0xAA, 0x60), wait(500), send(1, 0, 0), wait(9000)]
LINES_ON = [send(1, 0, 0x63), wait(300), send(1, 0, 0x57), wait(300)]
BRAKE = [level('B', 10, 0), wait(2500), level('B', 10, 1), wait(2500)]
LINES.update({
    'handbrake ignored': BRAKE, 'handbrake reported': [send(1, 0, 0x43), wait(300)] + BRAKE,
    'audio mute': [send(1, 0, 0xA2), wait(1000), send(1, 0, 0xA0), wait(1000)],
    'audio mute at volume zero': [send(1, 0, 0xA1), wait(500), send(1, 0, 0xA2), wait(1000), send(1, 0, 0xA1), wait(500),
                                  send(1, 0, 0xA0), wait(1000)],
    'audio mute kept over a restart': [send(1, 0, 0xA2), wait(500), send(1, 0, 0), wait(5000), send(1, 0, 0xA0), wait(1000)],
    'audio mute and ignition': [level('B', 12, 1), wait(3000), level('B', 12, 0), wait(3000), send(1, 0, 0), wait(5000)],
    'audio mute and soft off': [send(1, 0, 1), wait(2500), level('B', 12, 1), wait(2000), level('B', 12, 0), wait(3000),
                                send(1, 0, 0), wait(5000)],
    'audio mute and low supply': [analog(1, 0x30), wait(3000), analog(1, 0xFF), wait(3000), send(1, 0, 0), wait(5000)],
    'audio mute and ignition dropout': [level('B', 12, 1), wait(200), level('B', 12, 0), wait(5000)],
    'saved lines and ignition': LINES_ON + [level('B', 12, 1), wait(6000), level('B', 12, 0), wait(3000), send(1, 0, 0), wait(9000)],
    'saved lines and short ignition off': LINES_ON + [level('B', 12, 1), wait(2000), level('B', 12, 0), wait(3000),
                                                      send(1, 0, 0), wait(9000)],
    'audio mute and supply dip': [analog(1, 0x30), wait(200), analog(1, 0xFF), wait(5000)],
    'saved lines and low supply': LINES_ON + [analog(1, 0x30), wait(6000), analog(1, 0xFF), wait(3000), send(1, 0, 0), wait(9000)],
    'saved lines and soft off': LINES_ON + [send(1, 0, 1), wait(6000), level('B', 12, 1), wait(2000), level('B', 12, 0),
                                            wait(3000), send(1, 0, 0), wait(9000)],
    'audio mute and wake': SUSPEND + [wait(12000), level('B', 12, 0), wait(3500), send(1, 0xAA, 0x60), wait(500),
                                      send(1, 0, 0), wait(6000)],
})
# The panel and the camera on the host's request.
LINES.update({
    'host panel': [send(1, 0, 0x97), wait(1500), send(1, 0, 0x96), wait(1500)],
    'host panel, second pair': [send(1, 0, 0xC7), wait(1500), send(1, 0, 0xC6), wait(1500)],
    'host panel and reverse': [send(1, 0, 0x97), wait(1000), level('B', 2, 0), wait(2000), level('B', 2, 1), wait(3000)],
    'host panel and ignition': [send(1, 0, 0x97), wait(1000), level('B', 12, 1), wait(4000), level('B', 12, 0), wait(4000)],
    'host panel and low supply': [send(1, 0, 0x97), wait(1000), analog(1, 0x30), wait(3000), analog(1, 0xFF), wait(4000)],
    'host panel kept in soft off': [send(1, 0, 0x97), wait(500), send(1, 0, 1), wait(3000)],
    'host panel, second pair in soft off': [send(1, 0, 0xC7), wait(500), send(1, 0, 1), wait(3000)],
    'host panel kept over host power cycle': [send(1, 0, 0x97), wait(500), send(1, 0xAA, 0x70), wait(14000),
                                              send(1, 0xAA, 0x60), wait(500), send(1, 0, 0), wait(1500)],
    'host panel, second pair over host power cycle': [send(1, 0, 0xC7), wait(500), send(1, 0xAA, 0x70), wait(14000),
                                                      send(1, 0xAA, 0x60), wait(500), send(1, 0, 0), wait(1500)],
    'host panel, second pair and reverse': [send(1, 0, 0xC7), wait(1000), level('B', 2, 0), wait(2000), level('B', 2, 1), wait(3000)],
    'host panel, second pair and low supply': [send(1, 0, 0xC7), wait(1000), analog(1, 0x30), wait(3000), analog(1, 0xFF), wait(4000)],
    'host panel and camera': [send(1, 0, 0x97), wait(500), send(1, 0, 0xC5), wait(700), send(1, 0, 0xC4), wait(1500)],
    'host panel, second pair and camera': [send(1, 0, 0xC7), wait(500), send(1, 0, 0xC5), wait(700), send(1, 0, 0xC4), wait(1500)],
    'reverse, short': [level('B', 2, 0), wait(600), level('B', 2, 1), wait(3500)],
    'reverse, twice': [level('B', 2, 0), wait(3500), level('B', 2, 1), wait(300), level('B', 2, 0), wait(3500), level('B', 2, 1), wait(3500)],
    'host camera twice': [send(1, 0, 0xC5), wait(300), send(1, 0, 0xC5), wait(300), send(1, 0, 0xC4), wait(1500)],
    'audio source and back': [send(1, 0, 0x12), wait(100), send(1, 0, 0x1B), wait(300)],
    'audio source repeated': [send(1, 0, 0x17), wait(1500), send(1, 0, 0x17), wait(300)],
    'call and source': [send(1, 0, 0x1C), wait(200), send(1, 0, 0x1E), wait(300)],
    'call twice after a source': [send(1, 0, 0x12), wait(200), send(1, 0, 0x1C), wait(200), send(1, 0, 0x1C), wait(200), send(1, 0, 0x12), wait(300)],
    'call twice': [send(1, 0, 0x1C), wait(200), send(1, 0, 0x1C), wait(300)],
    'idle source silences': [send(1, 0, 0x10), wait(500), send(1, 0, 0x12), wait(3000)],
    'mute ended by the start signal': [send(1, 0, 5), wait(1000), send(1, 0xAA, 0x56), wait(1500)],
    'mute and soft off': [send(1, 0, 5), wait(1000), send(1, 0, 1), wait(2500)],
    'mute and beep': [send(1, 0, 5), wait(500), send(1, 0, 0x52), wait(500)],
    'beep switched off': [send(1, 0, 0x53), wait(300), send(1, 0, 0x52), wait(500)],
    'mute pin, timed': [send(0x76, 5, 0), wait(1500), send(0x76, 1, 0), wait(1000)],
    'mute pin, timed while silent': [send(1, 0, 0xA2), wait(500), send(0x76, 5, 0), wait(1500), send(0x30, 1, 1), wait(500)],
    'mute kept on a sign of life': [send(1, 0, 5), wait(1000), send(1, 0xAA, 0x60), wait(3000), send(1, 0, 5), wait(1500)],
    'host sound off, lifts by itself': [send(1, 0xAA, 0x71), wait(8000)],
    'host panel, state request again': [send(1, 0, 0x97), wait(1000), send(1, 0, 0), wait(3000)],
    'host panel and wake': [send(1, 0, 0x97), wait(1000)] + SUSPEND + [
        wait(12000), level('B', 12, 0), wait(3500), send(1, 0xAA, 0x60), wait(500), send(1, 0, 0), wait(500), send(1, 0, 0x97), wait(3000)],
    'host camera': [send(1, 0, 0xC5), wait(1000), send(1, 0, 0xC4), wait(1000)],
    'host sound off': [send(1, 0xAA, 0x71), wait(1000), send(1, 0xAA, 0x60), wait(9000)],
})
COLD = {'cold start': [wait(3500)], 'button lights': [level('B', 12, 0), wait(3000), send(1, 0xAA, 0x60), wait(17000)],
        'cold start, silent host': [level('B', 12, 0), wait(26000)]}
# Minutes of simulated time each. Run with --slow.
SLOW = {
    'low supply for long': [analog(1, 0x30), wait(45000), analog(1, 0xFF), wait(6000)],
    'button lights cycle': [send(1, 0, 1), level('B', 12, 1), wait(3000), level('B', 12, 0), wait(60000)],
    'host agrees but never finishes': [level('B', 12, 1), wait(31200), send(1, 0xAA, 0x5F), wait(130000)],
    'host never answers': [level('B', 12, 1), wait(155000)],
    'deep off and wake': SUSPEND + [wait(130000), level('B', 12, 0), wait(3500)],
    'silent host retry limit': [level('B', 12, 1), wait(3000), level('B', 12, 0), wait(3000), send(1, 0xAA, 0x70), wait(150000)],
}
AMP_CASES = {'amp after start', 'amp and ignition off', 'amp and low supply', 'amp and soft off',
             'amp and host power cycle', 'sound: amp on 10 ms after soft off', 'sound: amp on while the host restarts',
             'sound: amp and a 530 ms supply dip', 'sound: state request while the amp is on'}
# More of the amplifier, the mutes, the gain and the sources. Late amplifier commands come while power is going.
AMP_UP = [send(1, 0, 0x57), wait(4500)]
SCENARIOS.update({
    'sound: amp on 10 ms after soft off': AMP_UP + [send(1, 0, 1), wait(10), send(1, 0, 0x57), wait(4000)],
    'sound: amp on while the host restarts': AMP_UP + [send(1, 0xAA, 0x70), wait(300), send(1, 0, 0x57), wait(1500)],
    'sound: amp on without ignition': [level('B', 12, 1), wait(3000), send(1, 0, 0x57), wait(2000)],
    'sound: amp on at a low supply': [analog(1, 0x30), wait(2000), send(1, 0, 0x57), wait(2000)],
    'sound: amp and a 530 ms supply dip': AMP_UP + [analog(1, 0x30), wait(530), analog(1, 0xFF), wait(5000)],
    'sound: state request while the amp is on': AMP_UP + [send(1, 0, 0), wait(3000), send(1, 0, 0), wait(8000)],
    'sound: timed mute inside the host mute': [send(1, 0xAA, 0x71), wait(500), send(0x76, 5, 0), wait(6000)],
    'sound: state requests after the host mute': [send(1, 0xAA, 0x71), wait(100)] + [send(1, 0, 0), wait(1500)] * 4 + [wait(4000)],
    'sound: every gain change': [step for gain in (0, 1, 0, 2, 0, 3, 1, 2, 1, 3, 2, 3, 3, 0) for step in (send(0x0B, 5, gain), wait(60))],
    'sound: gain while muted': [send(1, 0, 5), wait(300), send(0x0B, 5, 2), wait(400), send(1, 0, 5), wait(1500)],
    'sound: every source command': [step for code in range(0x11, 0x2D) if code != 0x1C for step in (send(1, 0, code), wait(150))],
    'sound: call over a muted source': [send(1, 0, 0x12), wait(200), send(1, 0, 5), wait(300), send(1, 0, 0x1C), wait(500), send(1, 0, 0x1C), wait(1500)],
    'sound: call that ends in reverse': [send(1, 0, 0x12), wait(200), send(1, 0, 0x1C), wait(300), level('B', 2, 0), wait(1500), send(1, 0, 0x1C), wait(500),
                                         level('B', 2, 1), wait(3000)],
    'sound: beeps in a row': [step for _ in range(4) for step in (send(1, 0, 0x52), wait(25))] + [wait(400)],
})

# Host commands added after the first set.
LINES.update({
    'idle notice': [send(1, 1, 0x11), wait(3500), send(1, 0, 0x12), wait(2000), send(1, 0, 0x10), wait(2500)],
    'idle notice over a call': [send(1, 0, 0x1C), wait(500), send(1, 0, 0x10), wait(3000), send(1, 0, 0x1C), wait(2000)],
    'idle notice while suspended': [send(1, 0, 0x10), wait(2500), send(1, 0xAA, 0x61), wait(500), send(1, 0xAA, 0x62), wait(3000)],
    'steering option ends with a learned key': [send(1, 0x10, 0x51), wait(500), send(1, 0x10, 1), wait(200), analog(6, 0x40), wait(300),
                                               send(0x35, 4), wait(600), analog(6, 0xFF), wait(200), send(1, 0x10, 0), wait(400)],
})

# Lighting options, the ignition delay and what survives a shutdown, each found by sending the
# option first and the input, ignition or power event afterwards.
ACC_OFF, ACC_ON = level('B', 12, 1), level('B', 12, 0)
HOST_UP = [send(1, 0xAA, 0x60), wait(500), send(1, 0, 0), wait(4000)]
NOON, EVENING = send(13, 26, 1, 1, 12, 0, 0), send(13, 26, 1, 1, 21, 0, 0)
OVER_ACC = [ACC_OFF, wait(4000), ACC_ON, wait(3500)] + HOST_UP
OVER_HOST_POWER = [send(1, 0xAA, 0x70), wait(14000)] + HOST_UP
OVER_SUSPEND = [ACC_OFF, wait(4500), send(1, 0xAA, 0x5F), wait(100), send(1, 0xAA, 0x61), wait(3100), send(1, 0xAA, 0x62),
                wait(12000), ACC_ON, wait(3500)] + HOST_UP
LINES.update({
    'lighting: PB11 with 97 outside the window': [NOON, wait(50), send(1, 0, 0x97), wait(1500), level('B', 11, 0), wait(1500), level('B', 11, 1), wait(1500)],
    'lighting: PB11 with 97 in the window': [send(1, 0, 0x97), EVENING, wait(1500), level('B', 11, 0), wait(1500), level('B', 11, 1), wait(1500),
                                             send(1, 0, 0x96), wait(500)],
    'lighting: PB11 held, 97 then 96': [NOON, level('B', 11, 0), wait(1000), send(1, 0, 0x97), wait(1000), send(1, 0, 0x96), wait(1000)],
    'lighting: PB11 over an ignition cycle': [level('B', 11, 0), wait(600), ACC_OFF, wait(3000), ACC_ON, wait(4000), send(1, 0, 0), wait(2500)],
    'lighting: PB11 and C6': [level('B', 11, 0), wait(700), send(1, 0, 0xC6), wait(2000), level('B', 11, 1), wait(1500)],
    'lighting: 97 before the clock': [send(6, 0x23, 6), send(6, 0x25, 8), wait(100), send(1, 0, 0x97), wait(1500), send(6, 0x23, 19), send(6, 0x25, 7), wait(1500)],
    'lighting: 97 and C6': [send(1, 0, 0x97), wait(700), send(1, 0, 0xC6), wait(3000), send(1, 0, 0xC7), wait(500)],
    'lighting: manual, every trigger': [send(12, 15, 1), wait(200), level('B', 11, 0), wait(600), level('B', 11, 1), wait(1500), send(1, 0, 0x97), wait(600),
                                        send(1, 0, 0x96), wait(300), send(1, 0, 0xC7), wait(500), level('B', 2, 0), wait(600), level('B', 2, 1), wait(500),
                                        send(1, 0, 0xC6), wait(300)],
    'lighting: manual while 97 is lit': [send(1, 0, 0x97), wait(500), send(12, 15, 1), wait(1500), send(12, 15, 0), wait(1500)],
    'lighting: manual over an ignition cycle': [send(12, 15, 1), send(1, 0, 0xC7), wait(300), ACC_OFF, wait(3000), ACC_ON, wait(4000), send(1, 0, 0), wait(2500)],
    'lighting: manual, PB11 over an ignition cycle': [send(12, 15, 1), level('B', 11, 0), wait(300), ACC_OFF, wait(3000), ACC_ON, wait(4000), send(1, 0, 0), wait(2500)],
    'lighting: manual and soft off': [send(12, 15, 1), send(1, 0, 0xC7), wait(300), send(1, 0, 1), wait(3000)],
    'lighting: manual over a host power cycle': [send(12, 15, 1), send(1, 0, 0xC7), wait(300)] + OVER_HOST_POWER,
    'ignition: hold 8 s, off for 5 s': [send(0x7E, 0, 0, 8), wait(300), ACC_OFF, wait(5000), ACC_ON, wait(6500)],
    'ignition: start-stop': [send(1, 0, 0x97), send(12, 11, 1), wait(200), ACC_OFF, wait(5000)],
    'ignition: start-stop and hold 3 s': [send(1, 0, 0x97), send(12, 11, 1), send(0x7E, 0, 0, 3), wait(200), ACC_OFF, wait(7000)],
    'ignition: off for 700 ms': [wait(100), ACC_OFF, wait(700), ACC_ON, wait(5000)],
    'keep: idle source over ignition off': [send(1, 0, 0x10), wait(1500)] + OVER_ACC,
    'keep: idle source, ignition off 1.3 s': [send(1, 0, 0x10), wait(1500), ACC_OFF, wait(1300), ACC_ON, wait(5000)],
    'keep: idle source and soft off': [send(1, 0, 0x10), wait(1500), send(1, 0, 1), wait(5000)],
    'keep: idle source and low supply': [send(1, 0, 0x10), wait(1500), analog(1, 0x30), wait(3000), analog(1, 0xFF), wait(5000)],
    'keep: idle source over a host power cycle': [send(1, 0, 0x10), wait(1500)] + OVER_HOST_POWER,
    'keep: idle source over a suspend': [send(1, 0, 0x10), wait(1500)] + OVER_SUSPEND,
    'keep: source over ignition off': [send(1, 0, 0x12), wait(1500)] + OVER_ACC,
    'keep: source and soft off': [send(1, 0, 0x12), wait(1500), send(1, 0, 1), wait(3000)],
    'keep: source over a host power cycle': [send(1, 0, 0x12), wait(1500)] + OVER_HOST_POWER,
    'keep: source over a suspend': [send(1, 0, 0x12), wait(1500)] + OVER_SUSPEND,
    'keep: call over ignition off': [send(1, 0, 0x12), wait(200), send(1, 0, 0x1C), wait(500)] + OVER_ACC,
    'keep: call and soft off': [send(1, 0, 0x12), wait(200), send(1, 0, 0x1C), wait(500), send(1, 0, 1), wait(3000)],
    'keep: call over idle and soft off': [send(1, 0, 0x10), wait(1500), send(1, 0, 0x1C), wait(500), send(1, 0, 1), wait(3000)],
    'keep: call and host power cycle': [send(1, 0, 0x12), wait(200), send(1, 0, 0x1C), wait(500), send(1, 0xAA, 0x70), wait(4000)],
    'keep: clock over a host power cycle': [send(13, 26, 12, 27, 22, 14, 5), wait(1500)] + OVER_HOST_POWER,
    'keep: clock past midnight': [send(13, 26, 2, 28, 23, 59, 55), wait(500)] + OVER_HOST_POWER,
})
for at in 100, 500, 900:       # Where the loss falls between two one-second ticks.
    LINES['ignition: off at %d ms' % at] = [wait(at), ACC_OFF, wait(4800)]
for hold in 1, 2, 3, 4, 5, 8:
    LINES['ignition: hold %d s' % hold] = [send(1, 0, 0x97), wait(200), send(0x7E, 0, 0, hold), wait(300), ACC_OFF, wait(hold * 1000 + 3500)]
    LINES['ignition: hold %d s, off for 1 s' % hold] = [send(1, 0, 0x97), wait(200), send(0x7E, 0, 0, hold), wait(300), ACC_OFF, wait(1000), ACC_ON, wait(6500)]
for off in 300, 700, 1000, 1500, 2000:
    LINES['ignition: start-stop, off for %d ms' % off] = [send(1, 0, 0x97), send(12, 11, 1), wait(200), ACC_OFF, wait(off), ACC_ON, wait(5000)]

# Scenario: (pattern that a whole problem line must match, reason).
ACCEPTED = {
    'antenna and short ignition loss': (r'final pins B6 0/1|C13=1 at .*|audio edge sequence differs \(2/3 edges\)',
        'the original skips the early return of the sound only just after a start'),
    'heartbeat and ignition off': (r'A13=1 at 1511/\d+ ms|audio edge sequence differs \(2/2 edges\)', 'the ignition loss is recognized within 11 ms of the 10 s mark, so either order can win'),
    'cmd init': (r'audio frame sequence differs|frames only in original: \[\]; only here: .*',
                 'a restarted host gets the full state again instead of silence'),
    'host never answers': (r'final pins .*|frames only in original: .*|.* at \d+/\d+ ms|audio edge sequence differs .*|light duty .*',
                           'the unit switches fully off instead of power-cycling the host for as long as '
                           'the ignition stays off'),
    'silent host retry limit': (r'(B15|C13)=[01] at \d+/\d+ ms', 'each step up to 3 s earlier, same number of retries'),
    'host power cycle': (r'(audio )?A13=1 (at|edge) \d+/\d+ ms', 'the line shared with the debug port is driven 1.3 s earlier'),
}

# The original sends its clock, 0D with six bytes, once after a full power cycle of the host.
ACCEPTED.update({name + ' after host power cycle': (r"frames only in original: \['0d00000000001c'\]; only here: \[\]",
                                                   'no clock is kept here, so none is reported')
                 for name in ('antenna', 'amplifier', 'handbrake')})
ACCEPTED.update({name + ' over host power cycle': (r"frames only in original: \['0d000000000019'\]; only here: \[\]",
                                                  'no clock is kept here, so none is reported')
                 for name in ('host panel kept', 'host panel, second pair')})
ACCEPTED['host agrees but never finishes'] = (r'final pins A14 None/0',
    'the line to the vehicle adapter rests low while everything is off, so that it does not feed the adapter')
ACCEPTED['audio mute kept over a restart'] = ACCEPTED['cmd init']
ACCEPTED['sound: state requests after the host mute'] = ACCEPTED['cmd init']
ACCEPTED['sound: state request while the amp is on'] = (
    r"audio frame sequence differs|audio A13(=0 edge| width) \d+/\d+ ms|frames only in original: \['01001200'\]; only here: \[\]|A13=0 at 10\d\d\d/7\d\d\d ms",
    'the original answers only the second request, 3 s later, and the second mute ends as much later')
for late in ('10 ms after soft off', 'while the host restarts'):
    ACCEPTED['sound: amp on ' + late] = ('audio frame sequence differs', 'the command is answered and saved, but the amplifier stays off as in the original')
ACCEPTED['amplifier and wake'] = (r'audio B13 width 10\d\d\d/10\d\d\d ms',
    'the amplifier starts 6.5 s after the state request, the original 6 to 7 s after it')
ACCEPTED['ignition back while settling'] = (r'audio edge sequence differs \(14/12 edges\)',
    'with the ignition already back the sleep ends at once, in the original after 0.35 s')
ACCEPTED['wake without key pulse'] = (r'audio (F0|F1|A12|A13|B13)(=[01] edge| width) \d+/\d+ ms',
    'the original wakes about 1 s later when the ignition returns during sleep')
ACCEPTED['host panel, state request again'] = ACCEPTED['cmd init']
ACCEPTED.update({name: (r'audio frame sequence differs', 'the original sends the idle and call replies twice')
                 for name in ('idle notice', 'idle notice over a call', 'idle notice while suspended', 'call twice')})
ACCEPTED['cmd touch'] = (r'A11 burst at 102/\d ms', 'the code is sent at once; the original waits about 0.1 s')


def settled(machine):
    """Past the first 10 s, in which the mute line is still a debug pin, with the sound on.

    The original leaves the mute line high at 10 s until the next sound event, and the scenarios
    for the four lines need it to start from the same level on both sides."""
    from rig import ready
    ready(machine)
    machine.run(1700)
    machine.send(1, 0, 0xA0)
    machine.run(800)
    machine.take()
    machine.log.clear()
    return machine


def observe(machine, steps):
    from rig import heard, pins
    start = machine.now
    request = machine.state_request
    machine.log.clear()
    for step in steps:
        step(machine)
    seen = [(at, text) for at, text in heard(machine, start) if not PERIODIC.match(text)]
    moves, last = [], {}
    for at, name, value in pins(machine, start):
        if name in ('A12', 'A11'):               # Waveforms: keep bursts, not edges.
            if at - last.get(name, -99) > 6:
                moves.append((at, name + ' burst'))
            last[name] = at
        else:
            moves.append((at, '%s=%s' % (name, value)))
    pwm = tuple(machine.regs.get(a) for a in (0x40000434, 0x40000438, 0x40013434, 0x40013438))
    # Preserve the unfiltered edges, including each buzzer transition before burst grouping.
    raw = [(at, name, value) for at, name, value in pins(machine, start) if name in AUDIO_PINS]
    return seen, moves, pwm, bytes(machine.sent2).hex(), raw, None if request is None else round(request - start)


def steady(moves):
    """Drop levels that last under 15 ms, and changes back to the level before them."""
    out, level = [], {}
    for index, (at, item) in enumerate(moves):
        name = item.split('=')[0]
        if '=' not in item:
            out.append((at, item))
            continue
        if any(t - at < 15 and i != item for t, i in moves[index + 1:] if i.split('=')[0] == name):
            continue
        if level.get(name) != item:
            level[name] = item
            out.append((at, item))
    return out


def settle(moves):
    return dict(item.split('=') for _, item in moves if '=' in item)


def audio_trace(result):
    frames = [(t, data) for t, data in result[0] if AUDIO_FRAME.fullmatch(data)]
    return dict(request_ms=result[5], edges=result[4], frames=frames)


def audio_differences(name, stock, ours):
    """Check order, counts, timing and widths before any debounce or compatibility exceptions."""
    issues = []
    left, right = audio_trace(stock), audio_trace(ours)
    for side in left, right:
        # The original sends some answers twice within 5 ms, and at 10 s it touches the mute line
        # for less than one step of the model while it takes that line over from the debug port.
        side['frames'] = [f for i, f in enumerate(side['frames'])
                          if not i or f[1] != side['frames'][i - 1][1] or f[0] - side['frames'][i - 1][0] > 5]
        kept = []
        for edge in side['edges']:
            if kept and edge[1] == 'A13' and kept[-1][:2] == edge[:2] and kept[-1][2] != edge[2]:
                kept[-1] = edge
            else:
                kept.append(edge)
        # Tones by start and end. The original's timer is too fast for the model, which thins its edges.
        side['edges'] = tones = []
        last = -99
        for edge in kept:
            if edge[1] != 'A12':
                tones.append(edge)
                continue
            if edge[0] - last <= 6:
                tones[:] = [e for e in tones if e != [last, 'A12', 0]]
            else:
                tones.append([edge[0], 'A12', 1])
            tones.append([edge[0], 'A12', 0])
            last = edge[0]
        # Lines set together at power-on, released together for sleep, or driven back together on wake have no order.
        first, released = 0, set()
        for i in range(1, len(tones) + 1):
            if i == len(tones) or tones[i][0] - tones[first][0] > 3:
                group = tones[first:i]
                if (tones[first][0] < 60 and name in COLD
                        or any(e[2] is None for e in group)
                        or (len(group) > 1 and any(e[1] in released for e in group))):
                    tones[first:i] = sorted(group, key=lambda e: e[1])
                for _, pin, val in group:
                    if val is None:
                        released.add(pin)
                    else:
                        released.discard(pin)
                first = i
    if [v for _, v in left['frames']] != [v for _, v in right['frames']]:
        issues.append('audio frame sequence differs')
    a, b = left['edges'], right['edges']
    if [e[1:] for e in a] != [e[1:] for e in b]:
        return issues + ['audio edge sequence differs (%d/%d edges)' % (len(a), len(b))]
    previous = {}
    check_start = name in AMP_CASES
    for (x, pin, value), (y, _, _) in zip(a, b):
        startup = check_start and pin == 'B13' and value == 1
        if startup:
            check_start = False
            if left['request_ms'] is None or right['request_ms'] is None:
                issues.append('missing amplifier state request')
            else:
                sx, sy = x - left['request_ms'], y - right['request_ms']
                if not (6000 <= sx <= 7000 and abs(sy - 6500) <= 60 and abs(sx - sy) <= 500):
                    issues.append('amp rise after request %d/%d ms' % (sx, sy))
        elif abs(x - y) > max(100, x * 0.01):          # The original counts these delays in steps of 100 ms.
            issues.append('audio %s=%s edge %d/%d ms' % (pin, value, x, y))
        if pin in previous:
            prev_x, prev_y, prev_startup = previous[pin]
            # The first PB13 pulse can be shorter by exactly the permitted change in rise time.
            dx, dy = x - prev_x, y - prev_y
            # The mute line is taken over 10 s after power-on, and the start itself takes 40 ms longer here.
            tolerance = 5 if pin == 'A12' and value == 0 else max(60 if pin == 'A13' else 15, dx * 0.03)
            if not (startup or prev_startup) and abs(dx - dy) > tolerance:
                issues.append('audio %s width %d/%d ms' % (pin, dx, dy))
        previous[pin] = x, y, startup
    if check_start:
        issues.append('missing amplifier rise')
    return issues


def unique_results(items):
    results = {}
    for key, result in items:
        if key in results:
            raise ValueError('duplicate comparison: %r' % (key,))
        results[key] = result
    return results


def describe(name, stock, ours):
    problems = audio_differences(name, stock, ours)
    version = re.compile('^e0')
    a = [t for _, t in stock[0] if not version.match(t) and not t.startswith('e9')]
    b = [t for _, t in ours[0] if not version.match(t) and not t.startswith('e9')]
    if sorted(set(a)) != sorted(set(b)):
        problems.append('frames only in original: %s; only here: %s' %
                        (sorted(set(a) - set(b)), sorted(set(b) - set(a))))
    # Compare CAN RX (0xE9) as an ordered byte stream: stock batches every 6 ms while OpenFYT keeps frames whole.
    rx_a = ''.join(t[2:] for _, t in stock[0] if t.startswith('e9'))
    rx_b = ''.join(t[2:] for _, t in ours[0] if t.startswith('e9'))
    if rx_a != rx_b:
        problems.append('adapter rx bytes %s/%s' % (rx_a, rx_b))
    before, after = steady(stock[1]), steady(ours[1])
    first, second = settle(before), settle(after)
    keys = sorted(k for k in set(first) | set(second) if str(first.get(k)) != str(second.get(k)))
    if keys:
        problems.append('final pins ' + ', '.join('%s %s/%s' % (k, first.get(k), second.get(k)) for k in keys))
    for item in sorted({i for _, i in before} & {i for _, i in after}):
        if item == 'B13=1' and name in AMP_CASES:
            continue  # Checked relative to the request above.
        x = [t for t, i in before if i == item]
        y = [t for t, i in after if i == item]
        if abs(x[0] - y[0]) > max(60, x[0] * 0.03):
            problems.append('%s at %d/%d ms' % (item, x[0], y[0]))
    cuts = [sum(item == 'B14=0' for _, item in side) for side in (before, after)]
    if cuts[0] != cuts[1]:
        problems.append('host supply cut %d/%d times' % tuple(cuts))
    # The three color duties may be a few steps of a slow fade apart. Elsewhere only brightness counts.
    # Asleep the timers are off here, and the panel line is released in both.
    asleep = first.get('C13') == second.get('C13') == 'None' and not any(ours[2])
    if not asleep and stock[2][0] != ours[2][0] or 'lights' in name and any(abs(a - b) > 40 for a, b in zip(stock[2], ours[2])):
        problems.append('light duty %s/%s' % (stock[2], ours[2]))
    if stock[3] != ours[3]:
        problems.append('adapter bytes %s/%s' % (stock[3], ours[3]))
    return problems


def main():
    from rig import Machine, forked, installed, read_hex, ready

    class ObservedMachine(Machine):
        state_request = None

        def send(self, *payload):
            if payload == (1, 0, 0):
                self.state_request = self.now
            super().send(*payload)

    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('app', type=Path)
    parser.add_argument('original', type=Path)
    parser.add_argument('--only', default='')
    parser.add_argument('--slow', action='store_true', help='run only the long scenarios')
    parser.add_argument('--audio-trace', type=Path, help='save raw audio edges and selected replies in JSONL')
    parser.add_argument('--detail', action='store_true')
    args = parser.parse_args()
    original = read_hex(args.original)
    make = {'original': lambda: ObservedMachine(original),
            'replacement': lambda: ObservedMachine(installed(original, args.app.read_bytes()), uart_rate=11.5, tim6_per_slice=8)}
    jobs = []
    phases = [('slow', SLOW, ready)] if args.slow else [
        ('cold', COLD, lambda m: m), ('ready', SCENARIOS, ready), ('settled', LINES, settled)]
    for phase, table, prepare in phases:
        chosen = {n: s for n, s in table.items() if args.only in n}
        machines = {side: prepare(build()) for side, build in make.items()} if chosen else {}
        for name, steps in chosen.items():
            for side, machine in machines.items():
                jobs.append(((phase, name, side), lambda m=machine, s=steps: repr(observe(m, s))))
    results, failures = unique_results(forked(jobs)), 0
    if not results:
        parser.error('no matching scenarios')
    if args.audio_trace:
        with args.audio_trace.open('x') as out:
            for (phase, name, side), result in results.items():
                if result.startswith('ok '):
                    print(json.dumps(dict(phase=phase, scenario=name, side=side,
                                          **audio_trace(ast.literal_eval(result[3:])))), file=out)
    for phase, name in dict.fromkeys(key[:2] for key in results):
        pair = [results[phase, name, side] for side in make]
        if any(not p.startswith('ok ') for p in pair):
            problems = [p[:300] for p in pair if not p.startswith('ok ')]
        else:
            pair = [ast.literal_eval(p[3:]) for p in pair]     # Text written by this script itself.
            problems = describe(name, *pair)
        pattern, reason = ACCEPTED.get(name, ('(?!)', ''))
        accepted = reason if problems and all(re.fullmatch(pattern, p) for p in problems) else None
        verdict = 'same' if not problems else 'accepted' if accepted else 'DIFFERENT'
        failures += verdict == 'DIFFERENT'
        print('%-9s %s%s' % (verdict, phase + '/' + name, ': ' + accepted if verdict == 'accepted' else ''))
        if problems and (args.detail or not accepted):
            for problem in problems:
                print('          ' + problem[:700])
        if args.detail and problems:
            for side, result in zip(make, pair):
                print('          %s %s' % (side, repr(result)[:1500]))
    print('%d scenarios, %d different' % (len(results) // 2, failures))
    raise SystemExit(bool(failures))


if __name__ == '__main__':
    main()
