"""Put a picture on the watch as its custom face — the way oraimo does it, step for step.

2026-09-29, from oraimo health's MoYoung SDK (CRPBleConnection.sendWatchFaceLayout +
sendWatchFaceBackground) read out of the APK, and the watch's own answers:

    0x39                  → the watch's layout: time position, colour, md5 of the current
                            picture, then width 240, thumb width 140, height 296, thumb
                            height 163, compression 0xFF (ORIGINAL = plain pixels)
    0x38 + 37 bytes       ← the layout oraimo sends first: time position, top, bottom,
                            colour (RGB565, big-endian), the picture's md5 as 32 nibbles
                            (only with --layout: the watch stores it, then ignores the file)
    0x6E + size (4, BE)   ← "a file of N bytes": the background then the thumbnail, both
                            RGB565 big-endian, row by row — 187 720 bytes for this watch
    0xBA 01 lo hi         → the watch says its packet length (10 240 on his; the SDK only listens)
    0x6E hi lo            → "send packet n": bytes [n·len, n·len+len) on FEE6
    0x6E FF FF c1 c2      → "that's all, my CRC is c1c2": CRC-16 (CCITT, seed 0xFEEA)
    0x6E 00 00 00 00      ← "matches" (FF FF FF FF: "does not")

Proven on his watch: 19 packets, its CRC 5539 = ours, 34 s at MTU 23, and the watch showing
face 6 (the custom one) afterwards. The first attempt (push_face.py, the dawfu route) sent only
the 142 080-byte background and the watch refused at once with FF FF 00 01 — the size must
include the thumbnail. Twice, a 0x38 layout first left the watch silent after the start.

    uv run --no-project --with bleak --with pillow python scripts/watch/push_background.py [picture.png]
"""

from __future__ import annotations

import argparse
import asyncio
import hashlib
import sys
import time
from pathlib import Path

MAC = "E3:02:87:C9:76:1B"
HERE = Path(__file__).resolve().parent


def uuid16(short: int) -> str:
    return f"0000{short:04x}-0000-1000-8000-00805f9b34fb"


COMMAND = uuid16(0xFEE2)
NOTIFY = uuid16(0xFEE3)
FILE_DATA = uuid16(0xFEE6)


def packet(cmd: int, payload: bytes = b"") -> bytes:
    size = 5 + len(payload)
    return bytes([0xFE, 0xEA, 0x20 | (size >> 8), size & 0xFF, cmd]) + payload


def rgb565(r: int, g: int, b: int) -> int:
    v = ((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3)
    return 0x0822 if v == 0x0821 else v  # the SDK's own quirk, kept byte-for-byte


def pixels_be(img) -> bytes:  # noqa: ANN001 - a PIL image
    out = bytearray()
    for r, g, b in img.convert("RGB").getdata():
        v = rgb565(r, g, b)
        out += bytes([v >> 8, v & 0xFF])
    return bytes(out)


def crc16(data: bytes, crc: int = 0xFEEA) -> int:
    for byte in data:
        crc = ((crc >> 8) | (crc << 8)) & 0xFFFF
        crc ^= byte
        crc ^= (crc & 0xFF) >> 4
        crc ^= (crc << 12) & 0xFFFF
        crc ^= ((crc & 0xFF) << 5) & 0xFFFF
    return crc


def layout_payload(time_position: int, top: int, bottom: int, colour565: int, md5_hex: str) -> bytes:
    nibbles = bytes("0123456789abcdef".index(c) for c in md5_hex.lower()[:32])
    return bytes([time_position, top, bottom, colour565 >> 8, colour565 & 0xFF]) + nibbles


async def run(mac: str, picture: Path, dry: bool, layout: bool = False, after: int | None = None) -> int:
    from PIL import Image

    img = Image.open(picture)
    width, height, thumb_w, thumb_h = 240, 296, 140, 163
    data = pixels_be(img.resize((width, height))) + pixels_be(img.resize((thumb_w, thumb_h)))
    md5 = hashlib.md5(picture.read_bytes()).hexdigest()
    print(f"{picture.name}: {len(data)} bytes (background + thumbnail), crc {crc16(data):04x}, md5 {md5}")
    if dry:
        return 0

    from bleak import BleakClient, BleakScanner

    dev = await BleakScanner.find_device_by_address(mac, timeout=20.0)
    if dev is None:
        print("not found — is the phone holding it? (turn the phone's Bluetooth off)")
        return 1
    client = BleakClient(dev)
    await client.connect(timeout=30)
    piece = max(20, client.mtu_size - 3)
    print(f"connected; MTU {client.mtu_size} → {piece}-byte writes")
    buf = bytearray()
    frames: asyncio.Queue[bytes] = asyncio.Queue()

    def on_notify(_c, d: bytearray) -> None:
        buf.extend(d)
        while len(buf) >= 4 and buf[0] == 0xFE and buf[1] == 0xEA:
            size = ((buf[2] & 0x0F) << 8) | buf[3]
            if len(buf) < size:
                return
            frames.put_nowait(bytes(buf[:size]))
            del buf[:size]
        if buf and buf[0] != 0xFE:
            buf.clear()

    async def send(cmd: int, payload: bytes = b"") -> None:
        out = packet(cmd, payload)
        for i in range(0, len(out), 20):
            await client.write_gatt_char(COMMAND, out[i:i + 20], response=False)

    async def reply(want: int, timeout: float) -> bytes | None:
        end = time.monotonic() + timeout
        while (left := end - time.monotonic()) > 0:
            try:
                f = await asyncio.wait_for(frames.get(), timeout=left)
            except asyncio.TimeoutError:
                return None
            if f[4] == want:
                return f[5:]
            print(f"   (other: cmd {f[4]:02x} {f[5:].hex(' ')})")
        return None

    try:
        await client.start_notify(NOTIFY, on_notify)
        await send(0x39)
        lay = await reply(0x39, 5)
        if lay is None or len(lay) < 46:
            print("no layout answer — stopping before anything is written")
            return 1
        print(f"layout: time {lay[0]} top {lay[1]} bottom {lay[2]} colour {lay[3]:02x}{lay[4]:02x}, "
              f"{int.from_bytes(lay[37:39], 'big')}x{int.from_bytes(lay[41:43], 'big')}, "
              f"thumb {int.from_bytes(lay[39:41], 'big')}x{int.from_bytes(lay[43:45], 'big')}, compression {lay[45]:#x}")
        if layout:
            await send(0x38, layout_payload(lay[0], lay[1], lay[2], (lay[3] << 8) | lay[4], md5))
            await asyncio.sleep(1.0)
        await send(0x6E, len(data).to_bytes(4, "big"))
        size = 256
        started = time.monotonic()
        sent = 0
        while True:
            f = None
            end = time.monotonic() + 30
            while f is None and time.monotonic() < end:
                try:
                    f = await asyncio.wait_for(frames.get(), timeout=end - time.monotonic())
                except asyncio.TimeoutError:
                    break
            if f is None:
                print("the watch went quiet for 30 s — stopped")
                return 1
            cmd, p = f[4], f[5:]
            if cmd == 0xBA and len(p) >= 3 and p[0] == 0x01:
                size = p[1] | (p[2] << 8)
                print(f"packet length {size}")
                continue
            if cmd not in (0x6E, 0xF3):
                print(f"   (other: cmd {cmd:02x} {p.hex(' ')})")
                continue
            if len(p) == 4 and p[0] == 0xFF and p[1] == 0xFF:
                theirs = (p[2] << 8) | p[3]
                ours = crc16(data)
                ok = theirs == ours
                print(f"watch done: its crc {theirs:04x}, ours {ours:04x} — {'match' if ok else 'MISMATCH'}; {sent} packets in {time.monotonic() - started:.0f} s")
                await send(0x6E, b"\x00\x00\x00\x00" if ok else b"\xff\xff\xff\xff")
                if ok and after is not None:
                    # The layout once the picture is in: the clock's place (0 top, 1 bottom), the rest as it was.
                    await asyncio.sleep(1.0)
                    await send(0x38, layout_payload(after, lay[1], lay[2], (lay[3] << 8) | lay[4], md5))
                    await asyncio.sleep(1.0)
                    await send(0x39)
                    now = await reply(0x39, 5)
                    print("layout after:", "no answer" if now is None else f"time {now[0]} top {now[1]} bottom {now[2]} colour {now[3]:02x}{now[4]:02x}, md5 {''.join('0123456789abcdef'[b & 15] for b in now[5:37])}")
                    await send(0x29)
                    face = await reply(0x29, 5)
                    print("face showing:", face.hex(" ") if face else "no answer")
                return 0 if ok else 1
            if len(p) >= 2:
                n = (p[0] << 8) | p[1]
                if n == 0xFFFF:
                    print(f"watch ended early: {p.hex(' ')}")
                    return 1
                chunk = data[n * size:(n + 1) * size]
                for i in range(0, len(chunk), piece):
                    await client.write_gatt_char(FILE_DATA, chunk[i:i + piece], response=False)
                sent += 1
                if sent % 50 == 0:
                    print(f"   packet {n} ({min(len(data), (n + 1) * size) * 100 // len(data)}%)")
    finally:
        await client.disconnect()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("picture", nargs="?", default=str(HERE / "jarvis_face_240x296.png"))
    ap.add_argument("--mac", default=MAC)
    ap.add_argument("--dry", action="store_true", help="build and print the bytes, touch nothing")
    ap.add_argument("--layout", action="store_true", help="send oraimo's 0x38 layout first (his watch then ignores the file)")
    ap.add_argument("--layout-after", type=int, choices=(0, 1), help="once the picture is in, send the layout with the clock here (0 top, 1 bottom)")
    args = ap.parse_args()
    return asyncio.run(run(args.mac, Path(args.picture), args.dry, args.layout, args.layout_after))


if __name__ == "__main__":
    sys.exit(main())
