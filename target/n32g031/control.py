"""Watch, control and update the head-unit controller from a computer.

    python3 control.py PORT watch
    python3 control.py PORT report
    python3 control.py PORT set brightness 40
    python3 control.py PORT install Stm32ud.bin --original ORIGINAL_Stm32ud.bin

PORT is a 3.3 V serial adapter in place of the head unit's processor, for example
/dev/cu.usbserial-1, or sim:openfyt.bin to use the built image in the machine model.
Nothing here has been used on a physical board. Bench use only. See README.md.
"""
import argparse
import os
import select
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from update import Updater, UpdateError, blocks_of, frame, frames  # noqa: E402

SETTINGS = {                                     # Name: command, allowed values, reply.
    'brightness': (b'\x0b\x03', range(101), b'\x0b\x04'),
    'gain': (b'\x0b\x05', range(4), b'\x0b\x06'),
}
KEEP_ALIVE = b'\x01\xaa\x60'
EVENTS = {
    b'\x01\0\0\x31': 'ignition on', b'\x01\0\0\x32': 'ignition off',
    b'\x01\0\x23\x03': 'reverse on', b'\x01\0\x23\x02': 'reverse off',
    b'\x01\0\0\x02': 'muted', b'\x01\0\0\x03': 'sound on',
    b'\x01\0\x12\0': 'panel line off', b'\x01\0\x89\x53': 'asks the host to suspend',
}
STORAGE = ('empty', 'ok', 'failed', 'other version kept', 'imported from original')   # StoreStatus in app/store.h


def describe(payload):
    """One line of text for a payload from the controller. Unknown ones stay hexadecimal."""
    text = EVENTS.get(payload)
    if payload[:2] == b'\xf0\x01' and len(payload) in (19, 23):
        h = report(payload)
        text = ('OpenFYT up %(uptime)d s, %(boots)d starts, %(faults)d faults, storage %(storage)s, '
                '%(stack_free)d bytes of stack free, %(dropped)d frames dropped, %(bad)d damaged') % h
        if 'trial' in h:
            text += ', ' + h['trial']
    elif payload[:2] == b'\x0b\x04' and len(payload) == 3:
        text = 'brightness %d' % payload[2]
    elif payload[:2] == b'\x0b\x06' and len(payload) == 3:
        text = 'gain %d' % payload[2]
    elif payload[:1] == b'\x34' and len(payload) == 3:
        kind = {1: 'short', 2: 'long', 3: 'double-click'}.get(payload[2], str(payload[2]))
        text = 'key %d %s' % (payload[1], kind)
    elif payload[:2] == b'\xf1\x00' and len(payload) >= 26:
        p = payload[2:]
        text = ('policy low=%d/%d crank=%.1fs grace=%ds fan=%d/%dC mute=%.1f/%.1fs floor=%d%% fade=%dms '
                'tol=%d dbl=%.1fs rgb=%d,%d,%d(%d%%) flags=0x%02X amp=%.1f/%.1fs tmute=%.1fs beep=%dms') % (
            p[0], p[1], p[2] / 10, p[3], p[4], p[5], p[6] / 10, p[7] / 10, p[8], p[9] * 10, p[10], p[11] / 10,
            p[12], p[13], p[14], p[15], p[16], p[17] / 10, p[18] / 10, p[19] / 10, p[20] * 10)
    elif payload[:2] == b'\xf1\x01' and len(payload) == 4:
        text = 'policy[%d] = %d' % (payload[2], payload[3])
    elif payload[:2] == b'\xf1\x02' and len(payload) == 4:
        text = 'soc temp %d C, fan %s' % (payload[2], 'ON' if payload[3] else 'OFF')
    elif payload[:2] == b'\xf1\x03' and len(payload) == 6:
        text = 'rgb (%d,%d,%d) night %d%%' % tuple(payload[2:6])
    elif payload[:2] == b'\xf2\x01' and len(payload) >= 19:
        bus_err = int.from_bytes(payload[17:19], 'big')
        dig_out = payload[14]
        text = ('diag supply=%d light=%d panel=%d,%d knob=%d steer=%s in=0x%02X out=0x%02X '
                'unmute=%s amp=%s ant=%s bl=%d%% temp=%dC bus_err=%d') % (
            payload[2], payload[3], payload[4], payload[5], payload[6],
            ','.join(str(x) for x in payload[7:13]), payload[13], dig_out,
            'ON' if dig_out & 32 else 'MUTE', 'ON' if dig_out & 64 else 'OFF', 'ON' if dig_out & 128 else 'OFF',
            payload[15], payload[16], bus_err)
        if len(payload) >= 29:
            rx_b = int.from_bytes(payload[19:21], 'big')
            tx_b = int.from_bytes(payload[21:23], 'big')
            baud = int.from_bytes(payload[27:29], 'big') * 100
            text += ' can(rx=%d tx=%d ore=%d fe=%d ne=%d ovf=%d baud=%d)' % (
                rx_b, tx_b, payload[23], payload[24], payload[25], payload[26], baud)
        if len(payload) >= 56:
            number = lambda at, size: int.from_bytes(payload[at:at + size], 'big')
            text += (' can_total(rx=%d queued=%d sent=%d ore=%d fe=%d ne=%d ovf=%d '
                     'rx_dropped=%d tx_dropped=%d damaged=%d tx_pin=%s)') % (
                number(37, 4), number(41, 4), number(45, 4), number(29, 2), number(31, 2), number(33, 2),
                number(35, 2), number(49, 2), number(51, 2), number(53, 2), 'on' if payload[55] else 'off')
        if len(payload) >= 58:
            text += ' audio(gain=%d mute_mask=0x%02X pa13=%s)' % (payload[56], payload[57], 'MUTE' if payload[13] & 8 else 'ON')
    elif payload[:2] == b'\xf3\x01' and len(payload) >= 13:
        pc = int.from_bytes(payload[2:6], 'big')
        lr = int.from_bytes(payload[6:10], 'big')
        bus_err = int.from_bytes(payload[10:12], 'big')
        count = payload[12]
        names = {1: 'boot', 2: 'acc_on', 3: 'acc_off', 4: 'low_v', 5: 'sleep',
                 6: 'wake', 7: 'restart', 8: 'fan_on', 9: 'fan_off', 10: 'bl', 11: 'bus_err', 12: 'crank_mute', 13: 'amp', 14: 'mute'}
        evts = []
        for i in range(count):
            off = 13 + 4 * i
            if off + 4 <= len(payload):
                up_s = int.from_bytes(payload[off:off + 2], 'big')
                code = payload[off + 2]
                evts.append('%ds:%s(%d)' % (up_s, names.get(code, 'e%d' % code), payload[off + 3]))
        text = 'blackbox fault_pc=0x%08X fault_lr=0x%08X bus_err=%d events=%d [%s]' % (
            pc, lr, bus_err, count, ', '.join(evts))
    elif payload[:2] == b'\xf4\x02' and len(payload) >= 6:
        mask = int.from_bytes(payload[2:6], 'big')
        ver = payload[6:].decode('ascii', 'replace')
        text = 'features=0x%08X %s' % (mask, ver)
    elif payload == b'\xf4\x03\x00':
        text = 'CAN-box counters cleared'
    elif payload[:1] == b'\xea' and len(payload) == 3:
        text = 'bootloader status %04X' % int.from_bytes(payload[1:], 'big')
    elif payload[:1] == b'\xe9':
        text = 'vehicle adapter: ' + payload[1:].hex(' ')
    return payload.hex(' ') + ('   ' + text if text else '')


def trial(state, spent, limit, fallbacks):
    """Trial mode of the installed image. See app/trial.h."""
    text = 'image confirmed'
    if state & 0x7F != 1:
        text = 'image on trial, %d of %d slices used, %d hand-overs' % (spent, limit, fallbacks)
    return text + (', not stored' if state & 0x80 else '')


def report(payload):
    number = lambda at, size: int.from_bytes(payload[at:at + size], 'big')  # noqa: E731
    more = {'trial': trial(*payload[19:23])} if len(payload) >= 23 else {}
    return {**more, 'cause': payload[2], 'storage': STORAGE[payload[3]] if payload[3] < len(STORAGE) else payload[3],
            'power': payload[4], 'boots': number(5, 2), 'faults': number(7, 2), 'stack_free': number(9, 2),
            'uptime': number(11, 4), 'dropped': number(15, 2), 'bad': number(17, 2)}


class Serial:
    def __init__(self, path):
        import termios
        self.fd = os.open(path, os.O_RDWR | os.O_NOCTTY | os.O_NONBLOCK)
        try:
            mode = termios.tcgetattr(self.fd)
            mode[0] = mode[1] = mode[3] = 0
            mode[2] = termios.CS8 | termios.CREAD | termios.CLOCAL
            mode[4] = mode[5] = termios.B115200
            termios.tcsetattr(self.fd, termios.TCSANOW, mode)
            termios.tcflush(self.fd, termios.TCIOFLUSH)
        except BaseException:
            os.close(self.fd)
            raise

    def exchange(self, data, ms):
        """Send data, then return what arrives, waiting at most ms for the first bytes."""
        while data:
            if not select.select([], [self.fd], [], 2)[1]:
                raise OSError('serial port does not accept data')
            data = data[os.write(self.fd, data):]
        if not select.select([self.fd], [], [], ms / 1000)[0]:
            return b''
        got = os.read(self.fd, 4096)
        if not got:
            raise OSError('serial port closed')
        return got

    def now(self):
        return time.monotonic()

    def close(self):
        os.close(self.fd)


class Simulated:
    def __init__(self, image, flash=None):
        sys.path.insert(0, str(Path(__file__).resolve().parent / 'tests'))
        import rig
        self.machine = rig.ready(rig.Machine(flash or rig.standalone(Path(image).read_bytes())))
        self.machine.take()

    def exchange(self, data, ms):
        self.machine.host(data)
        for _ in range(max(1, ms // 5)):
            self.machine.run(5)
            payloads = self.machine.take()
            if payloads:
                return b''.join(map(frame, payloads))
        return b''

    def now(self):
        return self.machine.now / 1000

    def close(self):
        pass


class Client:
    """Request and reply over a link. Keeps the controller from restarting its host."""

    def __init__(self, link):
        self.link, self.received, self.alive = link, b'', None

    def poll(self, data=b'', ms=50):
        if self.alive is None or self.link.now() - self.alive > 2:
            self.alive = self.link.now()
            data += frame(KEEP_ALIVE)
        payloads, self.received = frames(self.received + self.link.exchange(data, ms))
        self.received = self.received[-400:]
        return payloads

    def ask(self, payload, prefix, seconds=1.5):
        end, data = self.link.now() + seconds, frame(payload)
        while self.link.now() < end:
            for reply in self.poll(data):
                if reply[:len(prefix)] == prefix:
                    return reply
            data = b''
        return None


def install(link, update_file, progress=lambda text: None):
    """Update until the bootloader confirms. Safe to repeat after a failure."""
    updater = Updater(update_file)
    data, last, end, asked = updater.start(), None, link.now() + 15, link.now()
    while updater.state not in ('done', 'failed'):
        if link.now() > end:
            raise UpdateError('no progress. The bootloader stays in control, so repeat the installation')
        data = updater.feed(link.exchange(data, 50))
        if data:
            if (updater.state, updater.sent) != last:
                last, end = (updater.state, updater.sent), link.now() + 15
                progress('%s %s of %d' % (updater.state, updater.sent, len(updater.blocks)))
        elif updater.state == 'waiting' and link.now() - asked > 1:
            data, asked = updater.start(), link.now()
    if updater.state == 'failed':
        raise UpdateError(updater.error)
    link.exchange(data, 50)


CONFIRM = 'BENCH UNIT'


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('port')
    actions = parser.add_subparsers(dest='action', required=True)
    watch = actions.add_parser('watch', help='print everything the controller sends')
    watch.add_argument('--seconds', type=float)
    actions.add_parser('report', help='health of the replacement firmware')
    actions.add_parser('diag', help='live ADC, GPIO and UART2 diagnostics (F2)')
    actions.add_parser('blackbox', help='fault PC/LR and event black-box log (F3)')
    actions.add_parser('features', help='query OpenFYT feature bitmask and version (F4 02)')
    actions.add_parser('can-clear', help='zero the CAN-box counters shown by diag (F4 03)')
    cfg = actions.add_parser('config', help='read or set an OpenFYT policy byte (F1)')
    cfg.add_argument('offset', type=int, nargs='?')
    cfg.add_argument('value', type=int, nargs='?')
    tmp = actions.add_parser('temp', help='send SoC temperature in Celsius for thermal fan (F1 02)')
    tmp.add_argument('celsius', type=int)
    rgb = actions.add_parser('rgb', help='set custom RGB button lighting (F1 03, 255=stock fade)')
    rgb.add_argument('r', type=int)
    rgb.add_argument('g', type=int)
    rgb.add_argument('b', type=int)
    rgb.add_argument('--night', type=int, default=100, help='night dim percentage (0-100)')
    change = actions.add_parser('set', help='change a setting')
    change.add_argument('name', choices=SETTINGS)
    change.add_argument('value', type=int)
    raw = actions.add_parser('send', help='send one payload given in hexadecimal')
    raw.add_argument('payload', type=bytes.fromhex)
    put = actions.add_parser('install', help='write an application through the resident bootloader')
    put.add_argument('file', type=Path)
    put.add_argument('--original', type=Path, required=True, help='original update file, needed to go back')
    args = parser.parse_args(argv)
    if args.action == 'watch' and args.seconds is not None and args.seconds < 0:
        parser.error('--seconds must be >= 0')
    if args.action == 'set' and args.value not in SETTINGS[args.name][1]:
        parser.error('value out of range')
    if args.action == 'config' and args.offset is not None:
        if args.value is None or not (0 <= args.offset < 21 and 0 <= args.value <= 255):
            parser.error('config requires offset 0..20 and value 0..255')
    if args.action == 'temp' and not 0 <= args.celsius <= 150:
        parser.error('celsius out of range (0..150)')
    if args.action == 'rgb' and not (all(0 <= v <= 255 for v in (args.r, args.g, args.b)) and 0 <= args.night <= 100):
        parser.error('rgb values 0..255 and --night 0..100')
    if args.action == 'send':
        if not 0 < len(args.payload) <= 300:
            parser.error('payload must have 1 to 300 bytes')
        if args.payload[0] in (0xEB, 0xEC):
            parser.error('update commands are only sent by install')
    if args.action == 'install':
        try:
            new = args.file.read_bytes()
            blocks_of(new)
            blocks_of(args.original.read_bytes())
        except (OSError, UpdateError) as error:
            parser.error(str(error))
        print('This replaces the application in the controller. Continue only with a bench unit whose\n'
              'complete flash you have read out and already restored once with a debug probe.')
        try:
            typed = input('Type %s to continue: ' % CONFIRM)
        except EOFError:
            typed = ''
        if typed != CONFIRM:
            print('Nothing sent.')
            return 1
    try:
        link = Simulated(args.port[4:]) if args.port.startswith('sim:') else Serial(args.port)
    except OSError as error:
        parser.error(str(error))
    try:
        client = Client(link)
        if args.action == 'watch':
            end = link.now() + args.seconds if args.seconds is not None else None
            while end is None or link.now() < end:
                for payload in client.poll():
                    print('%10.3f  %s' % (link.now(), describe(payload)), flush=True)
            return 0
        if args.action == 'install':
            install(link, new, print)
            print('Installed.')
            return 0
        if args.action == 'send':
            for payload in client.poll(frame(args.payload), 500):
                print(describe(payload))
            return 0
        if args.action == 'report':
            reply = client.ask(b'\xf0', b'\xf0\x01')
        elif args.action == 'diag':
            reply = client.ask(b'\xf2', b'\xf2\x01')
        elif args.action == 'blackbox':
            reply = client.ask(b'\xf3', b'\xf3\x01')
        elif args.action == 'features':
            reply = client.ask(b'\xf4\x02', b'\xf4\x02')
        elif args.action == 'can-clear':
            reply = client.ask(b'\xf4\x03', b'\xf4\x03')
        elif args.action == 'config':
            if args.offset is None:
                reply = client.ask(b'\xf1\x00', b'\xf1\x00')
            else:
                reply = client.ask(bytes([0xF1, 1, args.offset, args.value]), bytes([0xF1, 1, args.offset]))
        elif args.action == 'temp':
            reply = client.ask(bytes([0xF1, 2, args.celsius]), b'\xf1\x02')
        elif args.action == 'rgb':
            reply = client.ask(bytes([0xF1, 3, args.r, args.g, args.b, args.night]), b'\xf1\x03')
        else:
            command, _, prefix = SETTINGS[args.name]
            reply = client.ask(command + bytes([args.value]), prefix + bytes([args.value]))
        print(describe(reply) if reply else 'No answer. The original firmware does not know the report request.'
              if args.action == 'report' else 'Not confirmed.')
        return 0 if reply else 1
    except KeyboardInterrupt:
        return 0
    except (OSError, UpdateError) as error:
        print('Failed: %s' % error, file=sys.stderr)
        return 1
    finally:
        link.close()


if __name__ == '__main__':
    raise SystemExit(main())
