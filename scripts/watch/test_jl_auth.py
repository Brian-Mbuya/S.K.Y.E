"""The JieLi handshake answer, checked against an exchange captured from a real device.

Run from the repo root:  uv run --no-project python scripts/watch/test_jl_auth.py
The vector is the one web-bluetooth-e87 verified its port with (protocol-understanding/emu_auth.py).
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import jl_auth  # noqa: E402

CHALLENGE = bytes([0x00, 0xB6, 0xE0, 0x80, 0xEC, 0xAF, 0xF3, 0x22, 0x91, 0x6D, 0x88, 0xFA, 0xD5, 0xAA, 0x34, 0xC2, 0xAC])
EXPECTED = bytes([0x01, 0x1D, 0x88, 0x97, 0xAC, 0x46, 0x04, 0xD3, 0x32, 0xE8, 0x17, 0x5E, 0x81, 0xBB, 0x29, 0x25, 0x24])


def test_answer_matches_the_captured_exchange() -> None:
    assert jl_auth.encrypted_auth_data(CHALLENGE) == EXPECTED


def test_step_one_is_seventeen_bytes_starting_zero() -> None:
    data = jl_auth.random_auth_data()
    assert len(data) == 17 and data[0] == 0


if __name__ == "__main__":
    test_answer_matches_the_captured_exchange()
    test_step_one_is_seventeen_bytes_starting_zero()
    print("jl_auth: captured exchange reproduced —", jl_auth.encrypted_auth_data(CHALLENGE).hex())
