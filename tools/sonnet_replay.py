#!/usr/bin/env python3
"""Local-only by default. Send synthetic Sonnet v1 + original G text to one G FLOW UDP port."""
import argparse
import json
import math
from pathlib import Path
import socket
import time

FIXTURES = Path(__file__).resolve().parents[1] / "app/src/test/resources/sonnet"
HZ, COUNT, G = 30, 240, 9.80665


def encode(obj):
    return json.dumps(obj, separators=(",", ":"), allow_nan=False)


def stream(mode):
    vehicle = mode != "legacy"
    legacy = mode != "vehicle"
    full = json.loads((FIXTURES / "full.json").read_text(encoding="utf-8"))
    values = full["sig"]
    if legacy:
        yield 0, "VENUE SIM\nDRILL HOLD\n"
    if vehicle:
        yield 0, encode(json.loads((FIXTURES / "hello.json").read_text(encoding="utf-8")))
    heading, lat, lon = 0.0, values["gps_lat_deg"], values["gps_lon_deg"]
    for i in range(COUNT):
        t = i / HZ
        # One 4 s left hold at 0.40 G, with cosine ramps and level coasting.
        u = max(0.0, min(1.0, t - 1, 7 - t))
        gx = -0.2 * (1.0 - math.cos(math.pi * u))
        if legacy:
            yield t, f"G {gx:.4f} 0.0000\n"
        if not vehicle:
            continue
        yaw = -gx * G / 20.0
        heading = (heading - math.degrees(yaw) / HZ) % 360
        lat += 20.0 * math.cos(math.radians(heading)) / HZ / 110940
        lon += 20.0 * math.sin(math.radians(heading)) / HZ / (111320 * math.cos(math.radians(lat)))
        values.update(accel_lat_mps2=round(gx * G, 2), accel_long_mps2=0.0,
                      yaw_rate_rps=round(yaw, 3), pitch_rate_rps=0.0, roll_rate_rps=0.0,
                      gps_lat_deg=round(lat, 7), gps_lon_deg=round(lon, 7),
                      gps_heading_deg=round(heading, 1) % 360)
        snapshot = i % (HZ * 5) == 0
        sig = {}
        for key, value in values.items():
            if key.startswith(("accel_", "yaw_", "pitch_", "roll_")):
                period = 1
            elif key.startswith("gps_") or key in ("speed_kmh", "gear"):
                period = 3
            elif key == "parking_brake":
                period = 15
            elif key == "outside_temp_c":
                period = HZ * 5
            else:
                period = HZ
            if snapshot or i % period == 0:
                sig[key] = value
        yield t, encode(dict(t="veh", v=1, seq=i+1, ms=round(t*1000), full=snapshot, sig=sig))
    if legacy:
        # Leave enough silence to observe the independent 3 s vehicle timeout.
        yield COUNT / HZ + 4, "FINISH\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1", help="local emulator redirect or authorized test host")
    parser.add_argument("--port", type=int, default=47474)
    parser.add_argument("--mode", choices=("mixed", "vehicle", "legacy"), default="mixed")
    parser.add_argument("--dry-run", action="store_true", help="check the stream without opening a socket")
    parser.add_argument("--jsonl", action="store_true", help="print replay events instead of sending")
    args = parser.parse_args()
    events = list(stream(args.mode))
    if args.jsonl:
        for seconds, packet in events:
            print(encode({"at_ms": round(seconds * 1000), "packet": packet}))
        return
    counts = {kind: 0 for kind in ("G", "veh", "veh_hello", "DRILL", "VENUE", "FINISH")}
    for _, packet in events:
        if packet.startswith("{"):
            counts[json.loads(packet)["t"]] += 1
        else:
            for line in packet.splitlines():
                counts[line.split()[0]] += 1
        assert len(packet.encode("utf-8")) <= 2048
    print("Synthetic only.", counts, flush=True)
    if args.dry_run:
        return
    # GFlowLink and GFlowVehicle use different sender sockets.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as score, \
            socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as vehicle:
        for sock in (score, vehicle):
            sock.connect((args.host, args.port))
        start = time.monotonic()
        for offset, packet in events:
            time.sleep(max(0.0, start + offset - time.monotonic()))
            (vehicle if packet.startswith("{") else score).send(packet.encode("utf-8"))
    print("Sent. UDP does not confirm delivery. Check G FLOW SIM on the receiver.")


if __name__ == "__main__":
    main()
