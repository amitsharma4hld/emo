#!/usr/bin/env python3
"""Summarise EmoPal's Gemini Live proof CSVs (pulled from the phone) into the proof-slide table.

    adb pull /sdcard/Android/data/com.amit.emopal/files/metrics ./live-metrics
    python3 scripts/live_report.py ./live-metrics --conditions N0,N1,N2,N3,N4,N5

Sessions are matched to --conditions in start-time order. Without --conditions, each session is
its own row. Also prints a fleet cost estimate per driver shift from the measured sessions.
Standard library only.
"""
import argparse
import csv
import math
import os
import sys
from collections import OrderedDict


def pct(values, p):
    if not values:
        return None
    s = sorted(values)
    rank = max(1, min(len(s), math.ceil(p / 100 * len(s))))
    return s[rank - 1]


def fmt(v, unit="ms"):
    return "—" if v is None else f"{v:.0f} {unit}"


def num(row, key):
    v = row.get(key, "")
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


# USD per 1M tokens: audio in, text in, audio out, text out. Matches LiveCostModel; confirmed
# against the project's Vertex AI bill on 2026-12-06.
PRICES = {"3.8": (3.00, 0.75, 12.00, 4.50), "2.5": (3.00, 0.50, 12.00, 2.00)}


def billed_cost(s):
    """Cost the way Vertex bills it. Text out is reply text only (response minus audio): the
    model's thinking isn't billed, though rows before 2026-12-06 counted it in est_cost_usd."""
    p = PRICES["2.5" if "2.5" in s.get("model", "") else "3.8"]
    ai, ti, ao = (num(s, k) or 0 for k in ("input_audio_tokens", "input_text_tokens", "output_audio_tokens"))
    to = max(0, (num(s, "response_tokens") or 0) - ao)
    return (ai * p[0] + ti * p[1] + ao * p[2] + to * p[3]) / 1e6


def read_sessions(path):
    """Rows from before 2026-12-06 left out empty latency columns, so later values shifted left.
    Columns up to false_interruptions are always in place; take the cost from second to last."""
    with open(path, newline="") as f:
        rows = list(csv.reader(f))
    if not rows:
        return []
    header, out = rows[0], []
    for r in rows[1:]:
        if len(r) == len(header):
            out.append(dict(zip(header, r)))
        elif len(r) >= 26:
            d = dict(zip(header[:23], r[:23]))
            d["est_cost_usd"] = r[-2]
            out.append(d)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("folder")
    ap.add_argument("--conditions", default="")
    ap.add_argument("--talk-minutes", type=float, default=20.0, help="talk time per shift")
    ap.add_argument("--shift-hours", type=float, default=10.0)
    ap.add_argument("--usd-inr", type=float, default=92.0, help="Google's bill used ₹92.4 in Dec 2026")
    args = ap.parse_args()

    turns_path = os.path.join(args.folder, "live_turns.csv")
    sessions_path = os.path.join(args.folder, "live_sessions.csv")
    if not os.path.exists(turns_path):
        sys.exit(f"no {turns_path}: run a Live session on a debug build first")

    with open(turns_path, newline="") as f:
        turns = list(csv.DictReader(f))
    sessions = []
    if os.path.exists(sessions_path):
        sessions = read_sessions(sessions_path)

    order = OrderedDict()
    for t in sorted(turns, key=lambda r: r["started_at"]):
        order.setdefault(t["session_id"], []).append(t)
    labels = [c for c in args.conditions.split(",") if c]
    names = {sid: (labels[i] if i < len(labels) else sid[:8]) for i, sid in enumerate(order)}

    lines = [
        "| Condition | Route | Turns | Reply p50 | Reply p90 | Cut p50 | Cut p90 | Cuts | False cuts | Tools ok |",
        "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
    ]
    all_lat = []
    for sid, rows in order.items():
        lat = [num(r, "latency_ms") or num(r, "transcript_latency_ms") for r in rows]
        lat = [v for v in lat if v is not None]
        all_lat += lat
        cut = [v for v in (num(r, "interrupt_to_silence_ms") for r in rows) if v is not None]
        cuts = sum(r["interrupted"] == "true" for r in rows)
        false_cuts = sum(r["false_interruption"] == "true" for r in rows)
        tools = sum(int(r["tool_calls"] or 0) for r in rows)
        bad = sum(int(r["tool_failures"] or 0) for r in rows)
        lines.append(
            f"| {names[sid]} | {rows[0]['route']}{' AEC' if rows[0]['aec'] == 'true' else ''} | {len(rows)} | "
            f"{fmt(pct(lat, 50))} | {fmt(pct(lat, 90))} | {fmt(pct(cut, 50))} | {fmt(pct(cut, 90))} | "
            f"{cuts} | {false_cuts} | {tools - bad}/{tools} |"
        )
    lines.append("")
    lines.append(f"All sessions: reply p50 {fmt(pct(all_lat, 50))}, p90 {fmt(pct(all_lat, 90))}, n={len(all_lat)}")

    if sessions:
        cost = sum(billed_cost(s) for s in sessions)
        minutes = sum((num(s, "duration_s") or 0) for s in sessions) / 60
        talk = sum((num(s, "input_audio_s") or 0) for s in sessions) / 60
        if minutes > 0:
            per_session_minute = cost / minutes
            shift = per_session_minute * args.talk_minutes
            lines += [
                "",
                "Fleet cost (measured token counts × Vertex prices, thinking not billed):",
                f"- {len(sessions)} sessions, {minutes:.1f} session-minutes, {talk:.1f} mic-minutes, ${cost:.4f} total",
                f"- ${per_session_minute:.4f} per session-minute",
                f"- {args.talk_minutes:.0f} talk-minutes per {args.shift_hours:.0f} h shift → "
                f"${shift:.3f} (₹{shift * args.usd_inr:.0f}) per shift, "
                f"${shift / args.shift_hours:.3f} per driver-hour",
            ]

    report = "\n".join(lines)
    print(report)
    with open(os.path.join(args.folder, "report.md"), "w") as f:
        f.write(report + "\n")


if __name__ == "__main__":
    main()
