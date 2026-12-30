"""Static MCU, peripheral and clock evidence in readable Artery Thumb images."""

import re
import struct


# Project byte plus DBG ID. PID alone is ambiguous for 0x700301C5.
PARTS = {
    (4, 0x700301C1): "AT32F413RBT7",
    (4, 0x700301C3): "AT32F413CBT7",
    (5, 0x700301C4): "AT32F415RBT7",
    (5, 0x700301C5): "AT32F415CBT7",
}
RATES = (9600, 19200, 38400, 43000, 56000, 57600, 115200)


def _literal(data, pc, reg, wide):
    """Resolve a positive Thumb PC-relative LDR with the expected destination."""
    if pc < 0 or pc + 4 > len(data):
        return None
    a, b = struct.unpack_from("<HH", data, pc)
    if wide:
        if a != 0xf8df or b >> 12 != reg:
            return None
        delta = b & 0xfff
    else:
        if a >> 8 != 0x48 + reg:
            return None
        delta = (a & 255) * 4
    address = ((pc + 4) & ~3) + delta
    if address + 4 <= len(data):
        return struct.unpack_from("<I", data, address)[0]
    return None


def target_checks(data):
    """Recognize comparisons, never infer an installed part from a PID literal."""
    checks = []
    # Mask project to the high byte, read DBG ID and compare project with 5.
    for m in re.finditer(bytes.fromhex("4860 00f07f43 1268 8a60 b3f1a06f"), data):
        wide = data[m.end():m.end()+2] == b"\x06\xd1"
        start = m.start() - (14 if wide else 8)
        if start < 0 or start % 2 or start + 66 > len(data):
            continue
        if _literal(data, start, 0, wide) != 0x1ffff7f0:
            continue
        if _literal(data, m.start() - (4 if wide else 2), 2, wide) != 0xe0042000:
            continue
        compare4 = start + (48 if wide else 46)
        if data[compare4:compare4+4] != bytes.fromhex("b0f1806f"):
            continue
        offsets = [(5, 30), (4, 54)] if wide else [(5, 24), (5, 30), (4, 52), (4, 58)]
        candidates = []
        for project, offset in offsets:
            pc = start + offset
            end = pc + (4 if wide else 2)
            pid = _literal(data, pc, 0, wide)
            if data[end:end+2] != b"\x82\x42" or (project, pid) not in PARTS:
                break
            candidates.append(dict(project=project, pid=hex(pid), part=PARTS[project, pid],
                                   flash_kib=128, page_bytes=1024,
                                   sram_options_kib=[16, 32, 64] if project == 4 else [32]))
        else:
            checks.append(dict(offset=start, compared_targets=candidates))
    return checks


def annotate_rate(data, app):
    """Require a reference to the application field plus a known rate check."""
    pos = app["offset"]
    if "handler_words" not in app or "assumed_base" not in app:
        return
    rate = struct.unpack_from("<I", data, pos + 0xec)[0]
    if rate not in RATES:
        return
    field = int(app["assumed_base"], 16) + pos + 0xec
    # Application init selects the stored rate or a separate 115200 path.
    for m in re.compile(bytes.fromhex("0468 01e0 4ff4e134")).finditer(data, pos):
        if _literal(data, m.start() - 4, 0, True) == field:
            app["serial_baud_setting"] = rate
            return
    if struct.pack("<7I", *RATES) in data[pos:]:
        for m in re.compile(bytes.fromhex("0468 0020")).finditer(data, pos):
            if _literal(data, m.start() - 2, 0, False) == field:
                app["serial_baud_setting"] = rate
                return


def _thumb_call(data, pc, *, tail=False):
    """Resolve Thumb BL, or an unconditional B.W for a tail call."""
    if pc < 0 or pc + 4 > len(data) or pc % 2:
        return None
    first, last = struct.unpack_from("<HH", data, pc)
    if first & 0xf800 != 0xf000 or last & 0xd000 != (0x9000 if tail else 0xd000):
        return None
    sign = (first >> 10) & 1
    i1 = 1 ^ sign ^ ((last >> 13) & 1)
    i2 = 1 ^ sign ^ ((last >> 11) & 1)
    delta = (i1 << 23) | (i2 << 22) | ((first & 1023) << 12) | ((last & 2047) << 1)
    dest = pc + 4 + delta - (sign << 24)
    return dest if 0 <= dest < len(data) else None


def _at(data, pos, pattern):
    return pos is not None and pos >= 0 and data.startswith(bytes.fromhex(pattern), pos)


def peripheral_evidence(data, app_offset):
    """Identify two observed GPIO + CAN setup paths and one USART LIN path."""
    found = []
    # Each GPIO pair uses one common configuration routine. Check its caller
    # actually invokes a routine loading CAN1 and requesting freeze mode.
    for mask, rx, tx, port, reg, load, second, call, driver in (
        ("4ff48070 adf80000 4820", "PB8", "PB9", 0x40010c00, 5, -20,
         "4ff40070 adf80000 00a9 1820", 192, "1368 23f00203 43f00103 1360"),
        ("4ff40060 adf80000 4820", "PA11", "PA12", 0x40010800, 4, 14,
         "4ff48050 adf80000 1820", 112, "0123 1360 5368 db07"),
    ):
        for match in re.compile(re.escape(bytes.fromhex(mask))).finditer(data, app_offset):
            pos = match.start()
            if _literal(data, pos + load, reg, True) != port:
                continue
            gpio_call = pos + (16 if reg == 5 else 22)
            gpio = _thumb_call(data, gpio_call)
            if gpio is None or gpio != _thumb_call(data, gpio_call + 22):
                continue
            if not _at(data, gpio_call + 4, second):
                continue
            entry = _thumb_call(data, pos + call)
            if entry is None or _literal(data, entry + 2, 2, True) != 0x40006400:
                continue
            if _at(data, entry + 6, driver):
                can = dict(peripheral="CAN1", rx=rx, tx=tx, gpio_offset=pos, init_offset=entry)
                timing = _can_timing(data, app_offset, pos + call, entry)
                if timing:
                    can["timing"] = timing
                    clock = _can_clock(data, app_offset)
                    if clock:
                        can["clock"] = clock
                        for path in timing:
                            path["nominal_bps"] = round(clock["nominal_apb1_hz"] / path["clock_cycles_per_bit"], 3)
                found.append(can)

    # USART2 CTRL2 bit 14 selects LIN. Bit 5 selects 11-bit break detection.
    rate_setup = bytes.fromhex("4ff41650 0190 0020 0290")
    for match in re.compile(re.escape(rate_setup)).finditer(data, app_offset):
        pos = match.start()
        if _literal(data, pos + 26, 4, True) != 0x40004400:
            continue
        configure = _thumb_call(data, pos + 34)
        if (configure is None or not _at(data, pos + 30, "01a9 2046")
                or not _at(data, configure + 84, "b0fb f1f0")
                or not _at(data, configure + 120, "2081")):
            continue
        if not _at(data, pos + 46, "0121 2046"):
            continue
        enable = _thumb_call(data, pos + 50)
        if not _at(data, enable, "0029 018a 03d0 41f48041 0182 7047"):
            continue
        lin = dict(peripheral="USART2", mode="LIN", baud_setting=9600, setup_offset=pos)
        if _at(data, pos + 38, "2021 2046") and _at(
                data, _thumb_call(data, pos + 42), "028a 4ff6df73 1a40 0282 028a 1143 0182"):
            lin["break_detection_bits"] = 11
        if (_literal(data, pos - 58, 4, True) == 0x40010800
                and _at(data, pos - 76, "0420 adf80000 0320 8df80200 1820")
                and _at(data, pos - 46, "0820 adf80000 4820")):
            lin.update(tx="PA2", rx="PA3")
            selection = _lin_selection(data, app_offset, pos)
            if selection:
                lin["board_selection"] = selection
        found.append(lin)
    return found


def _can_clock(data, app_offset):
    """Recognize the 8 MHz HEXT, x9 PLL, AHB /1, APB1 /2 initialization."""
    pattern = re.compile(re.escape(bytes.fromhex("4ff4e011 4ff48030")))
    for match in pattern.finditer(data, app_offset):
        pc = match.start()
        if pc - 40 < app_offset or not (_at(data, pc-40, "0020") and _at(data, pc-28, "4ff48060")
                                       and _at(data, pc+24, "0028 fad0 0220")
                                       and _at(data, pc+38, "0828 fbd1")):
            continue
        ahb, apb, pll, switch = (_thumb_call(data, pc+i) for i in (-38, -24, 8, 30))
        if None in (ahb, apb, pll, switch):
            continue
        if not all(_literal(data, t, reg, False) == 0x40021004
                   for t, reg in ((ahb, 1), (apb, 1), (pll, 2), (switch, 1))):
            continue
        if not (_at(data, ahb+2, "0a68 22f0f002") and _at(data, apb+2, "0a68 22f4e062")
                and _at(data, pll+2, "1368 23f47c13 1843 0843 1060")):
            continue
        # Both clock calculation routines place HEXT/2 and HEXT together.
        if struct.pack("<II", 4000000, 8000000) in data[pll:pll+512]:
            return dict(setup_offset=pc, assumed_hext_hz=8000000, pll_multiplier=9,
                        ahb_divisor=1, apb1_divisor=2, nominal_apb1_hz=36000000)


def _can_timing(data, app_offset, call, entry):
    """Follow the timing structure from the observed callers to CAN BTMG."""
    selected = {}
    if (_at(data, entry+158, "037a 41ea0341 437a 41ea0351 4089 401e 0843 d061")
            and _at(data, call-18, "0320 8df80c00 8df80d00 0820 adf80e00 01a8")):
        selected[8] = [call]
    elif (_at(data, entry+166, "037a 41ea0341 437a 4089 41ea0351 401e 0843 d061")
          and _at(data, call-26, "94f84600 8df80c00 94f84700 8df80d00 94f84800 adf80e00 01a8")):
        state = _literal(data, call-216, 4, True)
        if state is None or not 0x20000000 <= state < 0x20100000:
            return []
        for args, divider in (("0320 0090 2023 0322 0146", 32), ("0a20 0090 0321 3023 0322 0846", 48)):
            code = bytes.fromhex(args)
            for match in re.compile(re.escape(code)).finditer(data, app_offset):
                setter = _thumb_call(data, match.end())
                if setter is None or _literal(data, setter, 12, True) != state:
                    continue
                if _at(data, setter+10, "8cf84610 8cf84720 8cf84830"):
                    selected.setdefault(divider, []).append(match.end())
    modes = _can_modes(data, app_offset, selected)
    paths = [dict(prescaler=div, segment1_tq=4, segment2_tq=4, bit_tq=9,
                 clock_cycles_per_bit=div*9, call_offsets=offsets)
            for div, offsets in selected.items()]
    for path in paths:
        evidence = [m for m in modes if m["call_offset"] in path["call_offsets"]]
        if evidence:
            path["mode_evidence"] = evidence
    return paths


def _adr_target(data, pc):
    """Resolve Thumb ADDW r0, pc, #imm."""
    if pc < 0 or pc % 2 or pc + 4 > len(data):
        return None
    a, b = struct.unpack_from("<HH", data, pc)
    if a & 0xfbff != 0xf20f or b & 0x8f00:
        return None
    delta = ((a >> 10 & 1) << 11) | ((b >> 12 & 7) << 8) | (b & 255)
    return ((pc + 4) & ~3) + delta


def _adr_matches(data, pc, text):
    target = _adr_target(data, pc)
    return target is not None and data.startswith(text.encode("ascii") + b"\0", target)


def _can_modes(data, start, selected):
    # The first and default branches share a prescaler, so label calls individually.
    for call in selected.get(32, []):
        base = call - 24
        state = _literal(data, base, 1, False)
        if (state is None or not 0x20000000 <= state < 0x20100000
                or not _at(data, base+2, "0870 5528 0cd1")
                or not _at(data, base+34, "aa28 11d1")
                or call+32 not in selected.get(48, []) or call+60 not in selected[32]):
            continue
        for match in re.compile(re.escape(bytes.fromhex("0078 5528 08bf"))).finditer(data, start):
            pc = match.start() - 2
            if (_literal(data, pc, 0, False) != state
                    or not _at(data, pc+12, "05d0 aa28 0cbf")):
                continue
            cases = [(8, "High", "0x55", call), (18, "Fault-tolerant", "0xAA", call+32),
                     (22, "Det...", "default", call+60)]
            if all(_adr_matches(data, pc+off, "CAN: " + label + "\r\n")
                   for off, label, _, _ in cases):
                return [dict(selector=value, label=label, call_offset=target, diagnostic_offset=pc+off)
                        for off, label, value, target in cases]
    return []


def transceiver_diagnostics(data, start):
    """Resolve the reset status switch without attributing it to a particular IC."""
    labels = {"0": "POWER ON", "1": "WAKEUP", "3": "NORMAL", "default": "UNKNOW STATE"}
    for switch, first, stride in (("20b1 0128 05d0 0328 06d0 08e0", 24, 6),
                                  ("0028 04d0 0128 07d0 0328 0ad0 0ee0", 26, 10)):
        for match in re.compile(re.escape(bytes.fromhex(switch))).finditer(data, start):
            pc = match.start() - 12
            if pc < start or not _adr_matches(data, pc, "MCU Reset By: Transcevier "):
                continue
            getter = _thumb_call(data, pc+8)
            if getter is not None and all(
                    _adr_matches(data, pc+first+i*stride, label+"\r\n")
                    for i, label in enumerate(labels.values())):
                result = dict(diagnostic_offset=pc, getter_offset=getter, reset_labels=labels)
                table = _startup_gpio(data, start, getter)
                if table:
                    result["startup_gpio"] = table
                gpio = _sleep_gpio(data, start)
                if gpio:
                    result["sleep_gpio"] = gpio
                    probe = _reset_probe(data, start, getter, gpio)
                    if probe:
                        result["reset_probe"] = probe
                return result
    return None


def _control_pair(data, pc):
    """Follow both output writes and the driver's cached state byte."""
    if pc is None or not _at(data, pc, "80b5"):
        return None
    cursor = pc + 2
    levels = {}
    for _ in range(2):
        if _at(data, cursor, "4ff40041"):
            pin, port = "PA15", 0x40010800
            cursor += 4
        elif _at(data, cursor, "1021"):
            pin, port = "PB4", 0x40010c00
            cursor += 2
        else:
            return None
        if pin in levels or _literal(data, cursor, 0, True) != port:
            return None
        writer = _thumb_call(data, cursor+4)
        if _at(data, writer, "0161 7047"):
            levels[pin] = 1  # SCR low half
        elif _at(data, writer, "4161 7047"):
            levels[pin] = 0  # CLR
        else:
            return None
        cursor += 8
    state = _literal(data, cursor, 0, True)
    if (state is None or not 0x20000000 <= state < 0x20100000
            or not _at(data, cursor+5, "21 0170 01bd")):
        return None
    return dict(offset=pc, state_address=state, state=data[cursor+4], levels=levels)


def _sleep_gpio(data, start):
    """Only attach pin evidence to a verified sleep/wake diagnostic path."""
    for match in re.compile(re.escape(bytes.fromhex("0128 11d1"))).finditer(data, start):
        pc = match.start() + 4
        reader = _thumb_call(data, pc)
        getter = _thumb_call(data, pc-8)
        if (reader is None or getter is None or not _at(data, pc+4, "0028 0dd1 0120")
                or not _adr_matches(data, pc+14, "Transcevier Wakeup From Sleep/Standby!!!\r\n")
                or not _adr_matches(data, pc+44, "Transcevier Try Sleep By Can Quiet!\r\n")
                or not _at(data, reader, "80b5 8021")
                or _literal(data, reader+4, 0, True) != 0x40010800
                or not _at(data, reader+12, "0028 01d0 0120 02bd 0020 02bd")
                or not _at(data, _thumb_call(data, reader+8), "0022 8068 0842 00d0 0122 1046 7047")
                or not _at(data, getter+4, "0078 7047")):
            continue
        base = _thumb_call(data, pc+28)
        if base is None or base < start or _thumb_call(data, pc+56) != base+34:
            continue
        address = _literal(data, getter, 0, True)
        pairs = [_control_pair(data, base+i*34) for i in range(4)]
        if all(p and p["state_address"] == address and p["state"] == value
               for p, value in zip(pairs, (0, 1, 3, 2))):
            return dict(wake_check_offset=pc, wake_input="PA7", wake_level=0,
                        wake_check_state=1, after_wake_state=0, quiet_request_state=1,
                        output_writes=pairs)
    return None


def _reset_probe(data, start, getter, gpio):
    """Connect the two PA7 samples to the byte read by the reset diagnostic."""
    status = _literal(data, getter, 0, True)
    if (status is None or not 0x20000000 <= status < 0x20100000
            or not _at(data, getter+4, "0078 7047")):
        return None
    outputs = {p["state"]: p for p in gpio["output_writes"]}
    reader = _thumb_call(data, gpio["wake_check_offset"])
    if reader is None or status == outputs[2]["state_address"]:
        return None
    # Anchor at the first test. Both low branches store a status and return.
    pattern = bytes.fromhex("0028 02d1 0020 2070 10bd")
    for match in re.compile(re.escape(pattern)).finditer(data, start):
        pc = match.start()
        if (pc-22 < start or _thumb_call(data, pc-22) != outputs[3]["offset"]
                or _thumb_call(data, pc+10) != outputs[2]["offset"]
                or _literal(data, pc-8, 4, True) != status
                or _thumb_call(data, pc-4) != reader or _thumb_call(data, pc+20) != reader
                or not _at(data, pc+24, "0028 02d1 0120 2070 10bd 0320 2070")):
            continue
        return dict(status_address=status, first_read_offset=pc-4, second_read_offset=pc+20,
                    input=gpio["wake_input"], first_state=3, second_state=2,
                    second_if_first_level=1, reset_codes={"low": 0, "high_low": 1, "high_high": 3})
    return None


def _lin_selection(data, start, pos):
    """Require the same active-low reader at the banner and USART2 gates."""
    init = pos - 146
    gpio = _thumb_call(data, pos-50)
    if (init < start or gpio is None or _thumb_call(data, init+32) != pos-90
            or _thumb_call(data, pos-30) != gpio or _thumb_call(data, pos-4) != gpio
            or not _at(data, pos-26, "2020 adf80000 0320 8df80200 1020 8df80300 00a9 2046")):
        return None
    if not _at(data, gpio+66, "ce78 482e 00d1 0461 521c 082a e6d3 0560"):
        return None
    setter = _thumb_call(data, init+36)
    if (not _at(data, setter, "2021") or _literal(data, setter+2, 0, True) != 0x40010800
            or not _at(data, _thumb_call(data, setter+6, tail=True), "0161 7047")):
        return None
    banner = "*      LIN BUS BOARD!!!!!!!!    *\r\n"
    for m in re.compile(re.escape(bytes.fromhex("0028 01d0"))).finditer(data, start):
        gate = m.start()-4
        if _thumb_call(data, gate+8) != init:
            continue
        reader = _thumb_call(data, gate)
        if reader is None or reader-30 < start:
            continue
        config = reader-30
        if (_thumb_call(data, gate-52) != config
                or not _at(data, config, "80b5 2020 adf80000 0120 8df80200 4820 8df80300 00a9")
                or _literal(data, config+22, 0, False) != 0x40010800
                or _thumb_call(data, config+24) != gpio
                or not _at(data, reader, "80b5 2021")
                or _literal(data, reader+4, 0, False) != 0x40010800
                or not _at(data, _thumb_call(data, reader+6), "0022 8068 0842 00d0 0122 1046 7047")
                or not _at(data, reader+10, "401e 8041 c00f 02bd")):
            continue
        diagnostic = gate+214
        if (_thumb_call(data, diagnostic) == reader and _at(data, diagnostic+4, "0028 03d0")
                and _adr_matches(data, diagnostic+8, banner)):
            selection = dict(pin="PA5", input_pull="up", select_level=0, output_level_after_setup=1,
                        gate_offset=gate, diagnostic_offset=diagnostic, setter_offset=setter)
            route = _lin_output_route(data, start, gate, reader, gpio)
            if route:
                selection["output_route"] = route
            return selection
    return None


def _expand_runs(source, size):
    """Signed startup runs: -n repeats one byte n times, +n copies n+1."""
    if not 0 < size <= 0x10000:
        return None
    result = bytearray()
    cursor = 0
    while cursor < len(source):
        control = source[cursor]
        cursor += 1
        count = 256-control if control >= 128 else control+1
        consumed = 1 if control >= 128 else count
        if cursor+consumed > len(source) or len(result)+count > size:
            return None
        if control >= 128:
            result.extend(source[cursor:cursor+1]*count)
        else:
            result.extend(source[cursor:cursor+count])
        cursor += consumed
    return result if len(result) == size else None


def _initial_output(data, start, address):
    # Single source and destination, no base relocation. The source pointer
    # is relative to its own table entry, the destination is absolute.
    for m in re.compile(re.escape(bytes.fromhex("02000000 02000000"))).finditer(data, start):
        table = m.start()
        if table < start+4 or table % 4 or table+24 > len(data):
            continue
        handler = table-4 + struct.unpack_from("<i", data, table-4)[0] - 1
        if handler < start or not _at(data, handler+138, "07f801bb baf1000f 0ad5 1af1010a e8d1"):
            continue
        delta, length, base, size = struct.unpack_from("<iIII", data, table+8)
        offset = table+8+delta
        index = address-base
        if (offset < table+24 or offset+length > len(data) or length > 2*size
                or not 0x20000000 <= base <= address or index+8 > size):
            continue
        raw = _expand_runs(data[offset:offset+length], size)
        if raw is not None and struct.unpack_from("<H2xI", raw, index) == (4, 0x40010800):
            return dict(table_offset=table, source_offset=offset, packed_bytes=length,
                        ram_base=base, expanded_bytes=size, descriptor_address=address,
                        initial_pin="PA2")
    return None


def _lin_output_route(data, start, gate, reader, gpio):
    entry = _thumb_call(data, gate-4)
    if entry is None or entry < start or _thumb_call(data, entry+8) != reader:
        return None
    address = _literal(data, entry+4, 5, False)
    if (address is None or _literal(data, entry+6, 4, False) != 0x40010c00
            or not _at(data, entry+12, "0028 02d0 6c60 0120 2880")
            or not _at(data, entry+50, "2888 adf80000 1020 8df80300 00a9 6868")
            or _thumb_call(data, entry+66) != gpio):
        return None
    writer = entry+170
    if (_literal(data, writer, 1, False) != address
            or not _at(data, writer+2, "4a68 0988 0028 1046 01d0")
            or not _at(data, _thumb_call(data, writer+12, tail=True), "0161 7047")
            or not _at(data, _thumb_call(data, writer+16, tail=True), "4161 7047")):
        return None
    initial = _initial_output(data, start, address)
    if initial:
        route = dict(initializer=initial, low_override_pin="PB0", check_offset=entry+8,
                    writer_offset=writer, nonzero_level=1, zero_level=0)
        selector = _output_selector(data, start, writer, gpio)
        if selector:
            route["selector"] = selector
        return route
    return None


def _output_selector(data, start, writer, gpio):
    """Match the paired GPIO writes and the routine that produces their selector."""
    peer = writer-192
    switch = writer+136
    state = _literal(data, switch+2, 0, False)
    if (peer < start or state is None or not 0x20000005 <= state < 0x20100000
            or _literal(data, peer, 2, False) != 0x40010c00
            or not _at(data, peer+2, "0028 03d0 2021 1046")
            or not _at(data, peer+14, "2021 1046")
            or not _at(data, _thumb_call(data, peer+10, tail=True), "0161 7047")
            or not _at(data, _thumb_call(data, peer+18, tail=True), "4161 7047")
            or not _at(data, writer-78, "2020 adf80000 1020 8df80300 00a9 2046")
            or _thumb_call(data, writer-62) != gpio
            or not _at(data, switch+4, "0078 0128 02d0 0228 07d0 0de0")):
        return None
    levels = {}
    for i, key in enumerate(("1", "2", "default")):
        pc = switch+16+14*i
        branch = 0xe000 | (((peer-(pc+16))//2) & 0x7ff)
        if (not _at(data, pc, "0120" if i == 0 else "0020")
                or _thumb_call(data, pc+2) != writer
                or not _at(data, pc+6, "0120" if i == 1 else "0020")
                or not _at(data, pc+8, "bde8 0240")
                or not data.startswith(struct.pack("<H", branch), pc+12)):
            return None
        levels[key] = dict(selected_output=data[pc], PB5=data[pc+6])
    pattern = bytes.fromhex("0978 0843 02d0 0220 6071 0ae0")
    for m in re.compile(re.escape(pattern)).finditer(data, start):
        pc = m.start()
        if (_literal(data, pc-4, 4, False) == state-5
                and _at(data, pc+18, "0978 0843 02d0 0120 6071 01e0 0420 6071")):
            return dict(address=state, switch_offset=switch, levels=levels,
                        producer_offset=pc-4, priority=[2, 1, 4])
    return None


def header_reads(data, app):
    """Match fixed-width label copies in the readable BIN, independent of text."""
    pos = app["offset"]
    if app.get("assumed_base") != "0x8000000":
        return None
    base = 0x08000000 + pos
    copies = bytes.fromhex("1422 2946")
    for m in re.compile(re.escape(copies)).finditer(data, pos):
        pc = m.start()-4
        if (pc-26 < pos or _literal(data, pc, 0, True) != base+0xfc
                or not _at(data, pc-26, "6068 0128 16d1")
                or not _at(data, _thumb_call(data, pc+8), "5208 05d0 30f8023b 21f8023b 521e f9d1 7047")
                or not _at(data, pc+26, "0928 0fd1")
                or _literal(data, pc+52, 0, False) != base+0xf0
                or not _at(data, pc+54, "2cc8 04f14c01 2cc1")):
            continue
        return dict(build_label=dict(read_offset=pc, width=20, selector=1),
                    iap_label=dict(read_offset=pc+52, width=12, selector=9))
    # A different startup routine copies two 20-byte slots via one byte loop.
    for m in re.compile(re.escape(bytes.fromhex("1422 04f24441"))).finditer(data, 0, pos):
        pc = m.start()-4
        copy = _thumb_call(data, pc+10)
        if (pc < 24 or _literal(data, pc, 0, True) != base+0xfc
                or _literal(data, pc-8, 0, True) != 0x080000ec
                or not _at(data, pc-14, "1422 04f22441")
                or not _at(data, copy, "10b5 0023 03e0 1c5c 5c54 5b1c dbb2 9342 f9db 10bd")
                or _thumb_call(data, pc-4) != copy):
            continue
        return dict(build_label=dict(read_offset=pc, width=20),
                    startup_label=dict(read_offset=pc-8, width=20))
    return None


def prefix_reads(data, offset):
    """Recognize two fixed-width source reads in a matched 1 KiB BIN region."""
    start = offset + 1024
    first = bytes.fromhex("4022 00a9")
    # The second count is loaded before an intervening sequence of byte
    # moves. Check that sequence too, since a change could clobber r2.
    second = bytes.fromhex(
        "4022 017b 84f8b810 417b 84f8b910 817b 84f8ba10 c17b 84f8bb10 "
        "017c 84f8bc10 417c 84f8bd10 817c c07c 84f8be10 84f8bf00 00a9")
    for match in re.compile(re.escape(first)).finditer(data, start):
        pc = match.end()
        other = pc + 98
        copy = _thumb_call(data, pc+4)
        if (_literal(data, pc, 0, True) == 0x08000000+offset
                and data.startswith(second, other-len(second))
                and _literal(data, other, 0, True) == 0x08000000+offset+0x240
                and _at(data, copy, "5208 05d0 30f8023b 21f8023b 521e f9d1 7047")
                and _thumb_call(data, other+4) == copy):
            return [dict(prefix_offset=delta, width=64, bin_load_offset=load)
                    for delta, load in ((0, pc), (0x240, other))]
    return []


def _single_pin(data, offset):
    if offset < 0 or offset+8 > len(data):
        return None
    mask, port = struct.unpack_from("<H2xI", data, offset)
    ports = {0x40010800: "PA", 0x40010c00: "PB", 0x40011000: "PC"}
    if port not in ports or not mask or mask & (mask-1):
        return None
    return ports[port] + str(mask.bit_length()-1)


def _startup_gpio(data, start, getter):
    """Match the table-driven two-sample path feeding the reset label switch."""
    state = _literal(data, getter, 0, True)
    if (state is None or not 0x20000000 <= state < 0x20100000
            or not _at(data, getter+4, "90f85100 7047")):
        return None
    pattern = bytes.fromhex("f0b5 81b0 b0e8ee50")
    for match in re.compile(re.escape(pattern)).finditer(data, start):
        entry = match.start()
        p = entry+128
        if (_literal(data, entry+8, 4, True) != state
                or not _at(data, entry+12, "a4e8ee50 203c 2089 10b9")
                or not _at(data, entry+28, "218a 11b9")
                or not _at(data, entry+38, "94f84520 2388 8bb9")
                or not _at(data, entry+82, "012a 05d0 6069 032a 11d1")
                or not _at(data, p+4, "2189 e068")
                or not _at(data, p+12, "0320 84f85000")
                or not _at(data, p+28, "2188 6068")
                or not _at(data, p+36, "98b1 218a 6069")
                or not _at(data, p+46, "2189 e068")
                or not _at(data, p+54, "0220 84f85000")
                or not _at(data, p+66, "2188 6068")
                or not _at(data, p+74, "20b9 0120 84f85100 01b0 f0bd 0320 84f85100")):
            continue
        reader = _thumb_call(data, p+32)
        clear = _thumb_call(data, p+8)
        if (not _at(data, reader, "8068 0022 0842 18bf 0122 1046 7047")
                or _thumb_call(data, p+70) != reader
                or not _at(data, _thumb_call(data, p), "0161 7047")
                or not _at(data, clear, "4161 7047")
                or any(_thumb_call(data, p+k) != clear for k in (42, 50))):
            continue
        for pc in range(start, len(data)-8, 2):
            if data[pc] != 0x0f or _thumb_call(data, pc+4) != entry:
                continue
            table = _adr_target(data, pc)
            if table is None or table+32 > len(data):
                continue
            masks = _port_masks(data, table, entry, state)
            if masks:
                return dict(table_offset=table, call_offset=pc+4, port_masks=masks)
            pins = [_single_pin(data, table+i) for i in (0, 8, 16)]
            if None in pins or len(set(pins)) != 3:
                continue
            status, first, second = pins
            return dict(table_offset=table, call_offset=pc+4, status_input=status,
                        state_3_levels={first: 0, second: 1}, state_2_levels={first: 0, second: 0},
                        reset_codes={"low": 0, "high_low": 1, "high_high": 3})
    return None


def _port_masks(data, table, entry, state):
    """Distinguish a verified full-port operation from a single-pin descriptor."""
    if table < 0 or table+24 > len(data):
        return None
    status, port_b, control, port_c = struct.unpack_from("<H2xIH2xI", data, table)
    pin = _single_pin(data, table+16)
    if (status != 0xffff or control != 0xffff or port_b != 0x40010c00
            or port_c != 0x40011000 or pin is None or not pin.startswith("PA")):
        return None
    setup = _thumb_call(data, entry+146)
    if setup is None or _literal(data, setup+44, 4, True) != state:
        return None
    # The descriptor feeds two output configurations followed by an input.
    driver = _thumb_call(data, setup+64)
    if (driver is None or _thumb_call(data, setup+84) != driver
            or _thumb_call(data, setup+104) != driver
            or not _at(data, setup+48, "2089 adf80000 00a9 1020 8df80300 e068")
            or not _at(data, setup+68, "208a adf80000 00a9 1020 8df80300 6069")
            or not _at(data, setup+88, "2088 adf80000 00a9 0420 8df80300 6068")):
        return None
    # Both low and high halves use the original halfword mask.
    if (not _at(data, driver+20, "0c88 e5b2 2db3 d0f800c0")
            or not _at(data, driver+40, "0eea0408 f045 15d1")
            or not _at(data, driver+92, "521c 082a dfd3 c0f800c0 ff2c 28dd d0f804c0")
            or not _at(data, driver+116, "02f10807 05fa07f7 be46 0eea0408 f045 15d1")
            or not _at(data, driver+178, "521c 082a ddd3 c0f804c0")):
        return None
    return dict(driver_offset=driver, status_port="GPIOB", status_mask=status,
                status_test="any_high", clear_port="GPIOC", clear_mask=control,
                control_pin=pin, state_3_level=1, state_2_level=0)


def prefix_tail_read(data, offset):
    """Recognize the separate last-word comparison in a matched 1 KiB region."""
    check = bytes.fromhex("2068 10f1010f 04bf e088 b0f5005f")
    for match in re.compile(re.escape(check)).finditer(data, 0, offset):
        load = match.start()-10
        if (_literal(data, load, 4, False) == 0x08000000+offset+1020
                and all(_thumb_call(data, load+i) is not None for i in (2, 6))):
            result = dict(prefix_offset=1020, width=4, bin_load_offset=load,
                        compared_with=0xffffffff,
                        observed=struct.unpack_from("<I", data, offset+1020)[0])
            usage = _tail_counter(data, offset)
            if usage:
                result["counter_usage"] = usage
            return result
    return None


def _tail_counter(data, offset):
    """Recognize the low-24-bit countdown in the observed startup layout."""
    field = 0x08000000 + offset + 1020
    extract = bytes.fromhex("0168 08f2fc35 0902 090a 6961")
    for match in re.compile(re.escape(extract)).finditer(data, 0, offset):
        pc = match.start()-8
        step = pc+0x356
        alternate = _literal(data, pc+0xba, 0, True)
        if (pc < 0 or step+20 > offset or _literal(data, pc, 0, True) != field
                or not _at(data, pc+40, "0468 14f1010f 04d1 daf80040 2402 240a 6c61")
                or not _at(data, pc+0xac, "6869 b0f5806f 15d1")
                or _literal(data, pc+0xb4, 0, True) != field-1020
                or not _at(data, pc+0xb8, "6862")
                or alternate is None or not field < alternate < 0x08100000
                or _literal(data, pc+26, 10, True) != alternate+1020
                or not _at(data, pc+0xbe, "a862")
                or not _at(data, pc+0x16e, "6869 70b9")
                or not _at(data, pc+0x2c6, "6b69 73b9")
                or _thumb_call(data, pc+0x1aa) != step
                or _thumb_call(data, pc+0x2c0) != step
                or not _at(data, step, "686a 4030 6862 a86a 4030 a862 6869 4038 6861 7047")):
            continue
        return dict(load_offset=pc, step_offset=step, counter_bits=24,
                    step_bytes=64, comparison_bytes=1024, conditional_all_ones_fallback=True)
    return None
