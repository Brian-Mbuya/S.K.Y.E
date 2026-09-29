"""Ask the watch how it takes a photo face — read-only queries, nothing written.

2026-09-29. oraimo does not send his watch the MoYoung 0x6E "background" straight away: on a JieLi
watch the SDK first reads the photo-face config over 0xB4 26 xx, then sends a "UBG CODE" package
(JieLi-converted pixels) through the same 0x6E transfer. This probe sends only the queries:

    0xB4 26 02   free space (KB), max photos, photos on the watch   (the SDK sends this first)
    0xB4 26 00   API version, support type
    0xB4 26 01   screen width/height/corner, thumbnail width/height/corner, time/other boxes
    0xB4 26 05   photo face: photo count, pointer flags, hand x/y, photo ids
    0xB4 26 04   layout: face type, display mode, fixed photo, element colour and elements

Every reply is 0xB4 26 <sub> …; this prints each one raw and decoded (little-endian 16-bit).

    uv run --no-project --with bleak python scripts/watch/face_probe.py
"""

from __future__ import annotations

import argparse
import asyncio
import sys


MAC = "E3:02:87:C9:76:1B"


def uuid16(short: int) -> str:
    return f"0000{short:04x}-0000-1000-8000-00805f9b34fb"


COMMAND = uuid16(0xFEE2)
NOTIFY = uuid16(0xFEE3)


def packet(cmd: int, payload: bytes = b"") -> bytes:
    size = 5 + len(payload)
    return bytes([0xFE, 0xEA, 0x20 | (size >> 8), size & 0xFF, cmd]) + payload


def le16(b: bytes, i: int) -> int:
    return b[i] | (b[i + 1] << 8)


def decode(sub: int, p: bytes) -> str:
    # p starts after "26 <sub>"
    try:
        if sub == 0x02 and len(p) >= 6:
            kb = int.from_bytes(p[0:4], "little") // 1024
            return f"free {kb} KB, max photos {p[4]}, photos now {p[5]}"
        if sub == 0x00 and len(p) >= 2:
            return f"api {p[0]}, support type {p[1]}"
        if sub == 0x01 and len(p) >= 19:
            f = [le16(p, i) for i in range(0, 20 if len(p) >= 20 else 18, 2)]
            names = ["width", "height", "corner", "thumb w", "thumb h", "thumb corner", "time w", "time h", "other w", "other h"]
            return ", ".join(f"{n} {v}" for n, v in zip(names, f))
        if sub == 0x05 and len(p) >= 11:
            n = p[0]
            ids = [int.from_bytes(p[7 + 4 * i: 11 + 4 * i], "little") for i in range(n) if 11 + 4 * i <= len(p)]
            return f"photos {n}, pointer {p[1]}, second hand {p[2]}/{p[3]}, hand x {le16(p, 4)} y {le16(p, 6) if len(p) > 7 else '?'}, ids {ids}"
        if sub == 0x04 and len(p) >= 27:
            els = [(p[i], p[i + 1] | (p[i + 2] << 8), p[i + 3] | (p[i + 4] << 8)) for i in range(8, len(p) - 4, 5)]
            return f"type {p[0]}, has? {p[1]}, mode {p[2]}, fixed {p[3]}, colour #{p[4]:02x}{p[5]:02x}{p[6]:02x}{p[7]:02x}, elements {els}"
    except (IndexError, ValueError) as e:  # a probe prints, it does not crash
        return f"(decode failed: {e})"
    return ""


async def run(mac: str) -> int:
    from bleak import BleakClient, BleakScanner

    print(f"looking for {mac} …")
    dev = await BleakScanner.find_device_by_address(mac, timeout=20.0)
    if dev is None:
        print("not found — is the phone holding it? (turn the phone's Bluetooth off)")
        return 1
    client = BleakClient(dev)
    await client.connect()
    print(f"connected; MTU {client.mtu_size}")
    buf = bytearray()
    frames: asyncio.Queue[bytes] = asyncio.Queue()

    def on_notify(_c, data: bytearray) -> None:
        buf.extend(data)
        while len(buf) >= 4 and buf[0] == 0xFE and buf[1] == 0xEA:
            size = ((buf[2] & 0x0F) << 8) | buf[3]
            if len(buf) < size:
                return
            frames.put_nowait(bytes(buf[:size]))
            del buf[:size]
        if buf and buf[0] != 0xFE:
            buf.clear()

    try:
        await client.start_notify(NOTIFY, on_notify)
        for sub in (0x02, 0x00, 0x01, 0x05, 0x04):
            out = packet(0xB4, bytes([0x26, sub]))
            print(f"\n→ 26 {sub:02x}: {out.hex(' ')}")
            for i in range(0, len(out), 20):
                await client.write_gatt_char(COMMAND, out[i:i + 20], response=False)
            deadline = asyncio.get_event_loop().time() + 4.0
            while True:
                left = deadline - asyncio.get_event_loop().time()
                if left <= 0:
                    break
                try:
                    f = await asyncio.wait_for(frames.get(), timeout=left)
                except asyncio.TimeoutError:
                    break
                cmd, p = f[4], f[5:]
                print(f"← cmd {cmd:02x}: {p.hex(' ')}")
                if cmd == 0xB4 and len(p) >= 2 and p[0] == 0x26:
                    print(f"   = {decode(p[1], p[2:])}")
        return 0
    finally:
        await client.disconnect()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--mac", default=MAC)
    args = ap.parse_args()
    return asyncio.run(run(args.mac))


if __name__ == "__main__":
    sys.exit(main())
