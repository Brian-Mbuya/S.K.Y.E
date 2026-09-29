"""Put a Jarvis face on the Oraimo Watch 5 Max over Bluetooth — no oraimo health in the loop.

2026-09-29. Brian: "sending over today's clock face on the watch is hectic". oraimo health
takes no share, so every face went: save the picture, open oraimo, Watch faces, Custom, pick it,
wait for its slow sync. The watch speaks MoYoung v2 (service FEEA), and MoYoung v2 watches
take a custom background as a file over that same service. This script does that transfer from
the desktop so it can be proven on the real watch before the phone does it by itself.

The protocol, from the MIT-licensed dawfu (david47k/dawfu) and, for facts only, DaFup
(VicGuy/DaFup, GPL-3.0 — no code taken):
  - FEE2 (write, no response) carries commands; FEE6 carries file data; FEE3 notifies.
  - Start:   FE EA 20 09 <file> <size u32 big-endian>      file 0x6E = the user's own face (6)
  - The watch asks for each chunk: FE EA 20 07 <file> <chunk u16 big-endian>
    and gets file[chunk*244 : chunk*244+244] on FEE6.
  - Done:    the watch sends FE EA 20 09 <file> <checksum u32>, and is answered with
             FE EA 20 09 <file> 00 00 00 00.
  - Show it: FE EA 20 05 29 (the background face), or FE EA 20 06 19 <face> to pick a face.

What the background file is has no public write-up. MoYoung faces store pixels as RGB565
little-endian, so that is the default here; --endian be is the other half of the experiment.
It is a picture, not firmware: the worst a wrong guess does is a scrambled face 6, which
choosing another face in oraimo health (or --face 7) undoes.

Usage, from the repo root, with the watch free (the phone's Bluetooth off, or oraimo and Jarvis
disconnected — the watch takes one central at a time):

    uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py probe
    uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py bg --dry-run
    uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py bg --activate
    uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py bg --from-phone --activate
    uv run --no-project --with bleak --with pillow python scripts/watch/push_face.py face --face 7

Every packet in and out is printed; keep the output — it is the evidence for the phone build.
"""

from __future__ import annotations

import argparse
import asyncio
import subprocess
import sys
import time
import zlib
from pathlib import Path

MAC = "E3:02:87:C9:76:1B"
WIDTH, HEIGHT = 240, 296


def uuid16(short: int) -> str:
    return f"0000{short:04x}-0000-1000-8000-00805f9b34fb"


SERVICE = uuid16(0xFEEA)
COMMAND = uuid16(0xFEE2)
FILE_DATA = uuid16(0xFEE6)
NOTIFY = uuid16(0xFEE3)
BATTERY = uuid16(0x2A19)

FILE_USER_FACE = 0x6E
CHUNK = 244



def start_transfer(file_id: int, size: int) -> bytes:
    return bytes([0xFE, 0xEA, 0x20, 0x09, file_id]) + size.to_bytes(4, "big")


def finish_transfer(file_id: int) -> bytes:
    return bytes([0xFE, 0xEA, 0x20, 0x09, file_id, 0, 0, 0, 0])


def show_background() -> bytes:
    return bytes([0xFE, 0xEA, 0x20, 0x05, 0x29])


def pick_face(face: int) -> bytes:
    return bytes([0xFE, 0xEA, 0x20, 0x06, 0x19, face & 0xFF])


def rgb565(path: Path, endian: str) -> bytes:
    """The picture as 240×296 RGB565, row by row, 2 bytes a pixel."""
    from PIL import Image

    img = Image.open(path).convert("RGB")
    if img.size != (WIDTH, HEIGHT):
        # Cover, then centre-crop: the face is drawn at the watch's size already; anything else is scaled.
        scale = max(WIDTH / img.width, HEIGHT / img.height)
        img = img.resize((round(img.width * scale), round(img.height * scale)), Image.LANCZOS)
        left, top = (img.width - WIDTH) // 2, (img.height - HEIGHT) // 2
        img = img.crop((left, top, left + WIDTH, top + HEIGHT))
    out = bytearray()
    order = "little" if endian == "le" else "big"
    for r, g, b in img.getdata():
        value = ((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3)
        out += value.to_bytes(2, order)
    return bytes(out)


def face_from_phone(dest: Path) -> Path:
    """The newest face Jarvis put in the phone's photos (Pictures/Jarvis), pulled over adb."""
    adb = r"C:\JarvisAI\android\sdk\platform-tools\adb.exe"
    listing = subprocess.run([adb, "shell", "ls", "-t", "/sdcard/Pictures/Jarvis/"], capture_output=True, text=True, check=True).stdout.split("\n")
    names = [n.strip() for n in listing if n.strip().lower().endswith(".png")]
    if not names:
        raise SystemExit("no face in /sdcard/Pictures/Jarvis on the phone yet")
    subprocess.run([adb, "pull", f"/sdcard/Pictures/Jarvis/{names[0]}", str(dest)], check=True)
    print(f"pulled {names[0]}")
    return dest


def hexs(data: bytes) -> str:
    return data.hex(" ")


async def connect(mac: str):
    from bleak import BleakClient, BleakScanner

    print(f"looking for {mac} …")
    dev = await BleakScanner.find_device_by_address(mac, timeout=20.0)
    if dev is None:
        raise SystemExit("not found — is the phone still holding it? (turn the phone's Bluetooth off)")
    client = BleakClient(dev)
    await client.connect()
    print(f"connected; MTU {client.mtu_size}")
    return client


async def probe(mac: str) -> None:
    """Read-only: the services, the battery, and ten seconds of whatever the watch says."""
    client = await connect(mac)
    try:
        for s in client.services:
            print(f"service {s.uuid}")
            for c in s.characteristics:
                print(f"   {c.uuid} {','.join(c.properties)}")
        try:
            print("battery", (await client.read_gatt_char(BATTERY))[0], "%")
        except Exception as e:  # noqa: BLE001
            print("battery unreadable:", e)
        await client.start_notify(NOTIFY, lambda _c, d: print("  ←", hexs(bytes(d))))
        print("listening 10 s …")
        await asyncio.sleep(10)
    finally:
        await client.disconnect()


async def upload(mac: str, data: bytes, file_id: int, activate: bool, face: int | None) -> None:
    client = await connect(mac)
    inbox: asyncio.Queue[bytes] = asyncio.Queue()
    await client.start_notify(NOTIFY, lambda _c, d: inbox.put_nowait(bytes(d)))
    chunk = min(CHUNK, max(20, client.mtu_size - 3))
    if chunk != CHUNK:
        print(f"note: MTU {client.mtu_size} allows {chunk}-byte chunks; the watch may still ask in {CHUNK}s — its request numbers decide")
    total = (len(data) + CHUNK - 1) // CHUNK
    started = time.monotonic()
    first = start_transfer(file_id, len(data))
    print("→", hexs(first), f"(start file 0x{file_id:02x}, {len(data)} bytes, {total} chunks)")
    await client.write_gatt_char(COMMAND, first, response=False)
    sent = 0
    finished = False
    try:
        while True:
            try:
                msg = await asyncio.wait_for(inbox.get(), timeout=15.0)
            except asyncio.TimeoutError:
                print("!! the watch went quiet for 15 s" + (" before asking for anything — it may not take this file id" if sent == 0 else ""))
                break
            if msg[:5] == bytes([0xFE, 0xEA, 0x20, 0x07, file_id]) and len(msg) >= 7:
                n = int.from_bytes(msg[5:7], "big")
                piece = data[n * CHUNK : (n + 1) * CHUNK]
                if not piece:
                    print(f"!! the watch asked for chunk {n}, past the end ({total})")
                    continue
                await client.write_gatt_char(FILE_DATA, piece, response=False)
                sent += 1
                if n % 50 == 0 or n == total - 1:
                    print(f"   chunk {n + 1}/{total} ({100 * (n + 1) // total}%)")
            elif msg[:5] == bytes([0xFE, 0xEA, 0x20, 0x09, file_id]) and len(msg) >= 9:
                checksum = int.from_bytes(msg[5:9], "big")
                # Unknown algorithm: print candidates, so the next run knows which one it was.
                print(f"← done; watch checksum {checksum:08x} · sum {sum(data) & 0xFFFFFFFF:08x} · crc32 {zlib.crc32(data):08x}")
                await client.write_gatt_char(COMMAND, finish_transfer(file_id), response=False)
                finished = True
                break
            else:
                print("  ← (other)", hexs(msg))
        print(f"{'finished' if finished else 'stopped'} after {time.monotonic() - started:.1f} s, {sent} chunks sent")
        if finished and activate:
            print("→", hexs(show_background()), "(show the background face)")
            await client.write_gatt_char(COMMAND, show_background(), response=False)
        if face is not None:
            print("→", hexs(pick_face(face)), f"(pick face {face})")
            await client.write_gatt_char(COMMAND, pick_face(face), response=False)
        await asyncio.sleep(2)
    finally:
        await client.disconnect()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("mode", choices=["probe", "bg", "face"])
    ap.add_argument("--mac", default=MAC)
    ap.add_argument("--image", type=Path, default=Path(__file__).with_name("jarvis_face_240x296.png"))
    ap.add_argument("--from-phone", action="store_true", help="use the newest face Jarvis saved on the phone")
    ap.add_argument("--endian", choices=["le", "be"], default="le")
    ap.add_argument("--file", type=lambda s: int(s, 0), default=FILE_USER_FACE, help="file id (default 0x6E, the user face)")
    ap.add_argument("--activate", action="store_true", help="show the background face after a finished transfer")
    ap.add_argument("--face", type=int, default=None, help="pick this face number afterwards (or alone, in 'face' mode)")
    ap.add_argument("--dry-run", action="store_true", help="build everything, send nothing")
    args = ap.parse_args()

    if args.mode == "probe":
        asyncio.run(probe(args.mac))
        return
    if args.mode == "face":
        if args.face is None:
            raise SystemExit("face mode needs --face N")
        asyncio.run(upload_face_only(args.mac, args.face))
        return
    image = face_from_phone(Path(__file__).with_name("phone_face.png")) if args.from_phone else args.image
    data = rgb565(image, args.endian)
    print(f"{image.name}: {len(data)} bytes RGB565 {args.endian} ({(len(data) + CHUNK - 1) // CHUNK} chunks of {CHUNK}); first bytes {hexs(data[:8])}")
    print("start packet:", hexs(start_transfer(args.file, len(data))))
    if args.dry_run:
        print("dry run — nothing sent")
        return
    asyncio.run(upload(args.mac, data, args.file, args.activate, args.face))


async def upload_face_only(mac: str, face: int) -> None:
    client = await connect(mac)
    try:
        print("→", hexs(pick_face(face)))
        await client.write_gatt_char(COMMAND, pick_face(face), response=False)
        await asyncio.sleep(2)
    finally:
        await client.disconnect()


if __name__ == "__main__":
    sys.exit(main())
