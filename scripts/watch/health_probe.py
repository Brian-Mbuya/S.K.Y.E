"""Ask the watch for its health records and print them raw and decoded — read-only, nothing written.

2026-10-10, the whole-system audit. The phone parses the watch's records with layouts read from oraimo's
own sync and from Gadgetbridge, and two are not yet proven on his watch: the sleep staging (0x32/0x33)
and the live step counter (FEE1, 3 × 24-bit LE: steps, metres, kcal). This reads FEE1 and sends only the
queries the phone sends, then prints every reply, so the phone's parsers can be checked against the
watch's own screen.

    uv run --no-project --with bleak python scripts/watch/health_probe.py [--mac E3:02:87:C9:76:1B]
"""

from __future__ import annotations

import argparse
import asyncio
import sys
from datetime import datetime

MAC = "E3:02:87:C9:76:1B"


def uuid16(short: int) -> str:
    return f"0000{short:04x}-0000-1000-8000-00805f9b34fb"


STEPS = uuid16(0xFEE1)
COMMAND = uuid16(0xFEE2)
NOTIFY = uuid16(0xFEE3)


def packet(cmd: int, payload: bytes = b"") -> bytes:
    size = 5 + len(payload)
    return bytes([0xFE, 0xEA, 0x20 | (size >> 8), size & 0xFF, cmd]) + payload


# What the phone sends (Moyoung.healthQueries), plus the hourly steps oraimo's sync gets back.
QUERIES: list[tuple[str, bytes]] = [
    ("sleep today 0x32", packet(0x32)),
    ("steps+sleep yesterday 0x33 01", packet(0x33, bytes([1]))),
    ("steps+sleep 2 days 0x33 03", packet(0x33, bytes([3]))),
    ("timed pulse 0x2B 00", packet(0x2B, bytes([0]))),
    ("last pulse 0x34", packet(0x34)),
    ("steps by hour 0x59 00", packet(0x59, bytes([0]))),
    ("steps by hour 0x59 01", packet(0x59, bytes([1]))),
]


def u24(b: bytes, i: int) -> int:
    return b[i] | (b[i + 1] << 8) | (b[i + 2] << 16)


def decode(cmd: int, p: bytes) -> str:
    if cmd == 0x59 and len(p) >= 49:
        hours = [p[1 + 2 * h] | (p[2 + 2 * h] << 8) for h in range(24)]
        return f"day {p[0]} total {sum(hours)} by hour {hours}"
    if cmd in (0x32, 0x33) and p:
        # Gadgetbridge's reading: [type, start hh, start mm] triplets after a header — shown raw for checking.
        return f"{len(p)} bytes: " + " ".join(f"{x:02x}" for x in p[:60])
    if cmd == 0x34 and p:
        return f"last pulse {p[0]}"
    return " ".join(f"{x:02x}" for x in p[:60])


async def run(mac: str, seconds: float) -> int:
    from bleak import BleakClient, BleakScanner

    dev = await BleakScanner.find_device_by_address(mac, timeout=15.0)
    client = BleakClient(dev or mac)
    await client.connect()
    print(f"{datetime.now():%H:%M:%S} connected; MTU {client.mtu_size}")
    buf = bytearray()

    def on_notify(_: object, data: bytearray) -> None:
        buf.extend(data)
        while len(buf) >= 5 and buf[0] == 0xFE and buf[1] == 0xEA:
            size = ((buf[2] & 0x0F) << 8) | buf[3]
            if len(buf) < size:
                return
            frame = bytes(buf[:size])
            del buf[:size]
            print(f"  reply 0x{frame[4]:02x}: {decode(frame[4], frame[5:])}")
        if buf and buf[0] != 0xFE:
            buf.clear()

    try:
        raw = bytes(await client.read_gatt_char(STEPS))
        steps = f"steps {u24(raw, 0)} · {u24(raw, 3)} m · {u24(raw, 6)} kcal" if len(raw) >= 9 else "too short"
        print(f"FEE1 {raw.hex()} → {steps}")
        await client.start_notify(NOTIFY, on_notify)
        for name, out in QUERIES:
            print(f"{datetime.now():%H:%M:%S} ask {name}")
            for i in range(0, len(out), 20):
                await client.write_gatt_char(COMMAND, out[i : i + 20], response=False)
            await asyncio.sleep(seconds)
    finally:
        await client.disconnect()
        print("disconnected — the phone can link again")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mac", default=MAC)
    ap.add_argument("--wait", type=float, default=4.0, help="seconds to listen after each query")
    args = ap.parse_args()
    return asyncio.run(run(args.mac, args.wait))


if __name__ == "__main__":
    sys.exit(main())
