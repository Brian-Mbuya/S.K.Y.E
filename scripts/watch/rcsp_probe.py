"""Knock on the watch's JieLi door: the RCSP handshake on AE00, and nothing else.

2026-09-29. The Oraimo Watch 5 Max runs on JieLi silicon and exposes JieLi's RCSP service
(AE00: AE01 write, AE02 notify) beside MoYoung's FEEA. RCSP is the channel JieLi's own tools use
for files, watch faces and firmware — the road to Jarvis's own face, and further, Jarvis on the
watch. Nothing goes through it until the phone passes JieLi's mutual authentication, which is
now reproduced (scripts/watch/jl_auth.py, checked against a captured exchange).

This probe does only the six handshake steps and reports each byte. It writes no file, no
setting and no firmware. If the watch answers "pass", the next step (a separate script, read-only
first: target info, the file list) is safe to write.

    1. phone → watch   00 + 16 random bytes
    2. watch → phone   01 + 16 bytes   (checked: must equal our own encryption of step 1)
    3. phone → watch   02 "pass"
    4. watch → phone   00 + 16 bytes   (its challenge)
    5. phone → watch   01 + encrypt(challenge)
    6. watch → phone   02 "pass"

Usage, from the repo root, with the watch free (the phone's Bluetooth off):

    uv run --no-project --with bleak python scripts/watch/rcsp_probe.py
"""

from __future__ import annotations

import argparse
import asyncio
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import jl_auth  # noqa: E402

MAC = "E3:02:87:C9:76:1B"


def uuid16(short: int) -> str:
    return f"0000{short:04x}-0000-1000-8000-00805f9b34fb"


RCSP_WRITE = uuid16(0xAE01)
RCSP_NOTIFY = uuid16(0xAE02)


async def run(mac: str, response: bool) -> bool:
    from bleak import BleakClient, BleakScanner

    print(f"looking for {mac} …")
    dev = await BleakScanner.find_device_by_address(mac, timeout=20.0)
    if dev is None:
        print("not found — is the phone still holding it?")
        return False
    client = BleakClient(dev)
    await client.connect()
    print(f"connected; MTU {client.mtu_size}")
    inbox: asyncio.Queue[bytes] = asyncio.Queue()
    try:
        await client.start_notify(RCSP_NOTIFY, lambda _c, d: inbox.put_nowait(bytes(d)))

        async def send(label: str, data: bytes) -> None:
            print(f"→ {label}: {data.hex(' ')}")
            await client.write_gatt_char(RCSP_WRITE, data, response=response)

        async def expect(label: str, first: int, size: int) -> bytes | None:
            while True:
                try:
                    msg = await asyncio.wait_for(inbox.get(), timeout=6.0)
                except asyncio.TimeoutError:
                    print(f"!! no {label} within 6 s")
                    return None
                print(f"← {label}: {msg.hex(' ')}")
                if len(msg) >= size and msg[0] == first:
                    return msg
                print("   (not the expected shape; waiting for the next)")

        ours = jl_auth.random_auth_data()
        await send("1 our random", ours)
        answer = await expect("2 its answer", 0x01, 17)
        if answer is None:
            return False
        mine = jl_auth.encrypted_auth_data(ours)
        print("   its answer " + ("MATCHES our cipher — the watch speaks JieLi's auth" if answer[:17] == mine else f"differs from ours ({mine.hex()}) — carrying on, the watch decides"))
        await send("3 pass", jl_auth.PASS)
        challenge = await expect("4 its challenge", 0x00, 17)
        if challenge is None:
            return False
        await send("5 our answer", jl_auth.encrypted_auth_data(challenge[:17]))
        verdict = await expect("6 verdict", 0x02, 5)
        ok = verdict is not None and verdict[1:5] == b"pass"
        print("RESULT:", "authenticated — RCSP is open" if ok else "not authenticated")
        return ok
    finally:
        await client.disconnect()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--mac", default=MAC)
    ap.add_argument("--with-response", action="store_true", help="write with response (try if plain writes are ignored)")
    args = ap.parse_args()
    return 0 if asyncio.run(run(args.mac, args.with_response)) else 1


if __name__ == "__main__":
    sys.exit(main())
