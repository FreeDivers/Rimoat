"""Bidirectional AC101v2 protocol spec converter and round-trip verifier.

Exports `AcProtocolSpecData.SPEC_ZLIB_BASE64` to human-readable JSON, repacks edited JSON back
into the deflated Base64 `AC101v2` descriptor stream, and verifies exact binary round-trip
fidelity and consistency against `app/src/main/assets/ac_features.json` and `ac_index.json`.

Usage:
  python -B tools/ac_protocol_spec_tool.py --check
  python -B tools/ac_protocol_spec_tool.py --export out.json
  python -B tools/ac_protocol_spec_tool.py --repack in.json [--write-kt]
  python -B tools/ac_protocol_spec_tool.py --sync-features
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
import zlib


ROOT = Path(__file__).resolve().parents[1]
DEFAULT_SPEC_KT = ROOT / "core-data/src/main/java/org/qinyan/rimoat/data/ac/AcProtocolSpecData.kt"
DEFAULT_FEATURES_JSON = ROOT / "app/src/main/assets/ac_features.json"
DEFAULT_INDEX_JSON = ROOT / "app/src/main/assets/ac_index.json"

MAGIC = b"AC101v2\x00"

KEY_TYPES: tuple[int, ...] = (
    800, 804, 811, 812, 832, 833, 834, 835, 870, 871, 872, 873,
    874, 875, 876, 877, 878, 879, 880, 881, 882, 883, 884,
)
KEY_TYPE_TO_BIT: dict[int, int] = {kt: idx for idx, kt in enumerate(KEY_TYPES)}

MODE_NATIVE_NAMES: dict[int, str] = {
    0: "AUTO",
    1: "FAN",
    2: "DRY",
    3: "HEAT",
    4: "COOL",
}

CHECKSUM_KIND_NAMES: dict[int, str] = {
    0: "CS_NONE",
    1: "CS_NIB_SUM4_28",
    2: "CS_NIB_NEGSUM4_52",
    3: "CS_KELVINATOR_134",
    4: "CS_DAIKIN_157",
    5: "CS_LSB_SUM_LAST",
    6: "CS_LSB_SUM_ADD3",
    7: "CS_LSB_SUM_ADDE0",
    8: "CS_LSB_SUM_ADDC2",
    9: "CS_LSB_SUM_ADDF4",
    10: "CS_DUAL_14B_LSB_SUM",
    11: "CS_MITSUBISHI_5_18",
    12: "CS_LSB_SUM_XOR53",
    13: "CS_SHARP_669",
    14: "CS_LSB_FF_MINUS_SUM",
    15: "CS_FUJITSU_645",
    16: "CS_MIDEA_632",
    17: "CS_LSB_NIB8_B5",
    18: "CS_LSB_NIB8_F8",
    19: "CS_LSB_NIB8_00",
    20: "CS_LSB_NIB4_HI",
    21: "CS_MSB_SUM_LAST",
    22: "CS_HAIER_160_SUM",
    23: "CS_HAIER_136_SUM",
    24: "CS_SAMSUNG_638",
    25: "CS_BOSCH_676",
    26: "CS_WHIRLPOOL_21B",
    27: "CS_SUBBLOCK3_629",
    28: "CS_LSB_XOR_LAST",
    29: "CS_LSB_XOR_FROM3",
    30: "CS_HITACHI_PAIRS_3",
    31: "CS_COOLIX_BLOCKS",
    32: "CS_MSB_XOR_LAST",
    33: "CS_TOSHIBA_9BX2",
    34: "CS_FUJITSU_ARRAH2E",
    35: "CS_TECHNIBEL_56",
}


def extract_spec_base64(kt_path: Path) -> str:
    text = kt_path.read_text(encoding="utf-8")
    const_idx = text.find("SPEC_ZLIB_BASE64")
    if const_idx < 0:
        raise ValueError(f"SPEC_ZLIB_BASE64 not found in {kt_path}")
    chunks = re.findall(r'"([A-Za-z0-9+/=]+)"', text[const_idx:])
    if not chunks:
        raise ValueError(f"No Base64 string literal chunks found in {kt_path}")
    return "".join(chunks)


def decode_base64_to_raw(spec_b64: str) -> bytes:
    deflated = base64.b64decode(spec_b64, validate=True)
    return zlib.decompress(deflated)


def encode_raw_to_base64(raw: bytes) -> str:
    deflated = zlib.compress(raw, level=9)
    return base64.b64encode(deflated).decode("ascii")


def feat_mask_to_keys(feat_mask: int) -> list[int]:
    return [kt for idx, kt in enumerate(KEY_TYPES) if (feat_mask & (1 << idx)) != 0]


def keys_to_feat_mask(keys: list[int]) -> int:
    mask = 0
    for kt in keys:
        if kt not in KEY_TYPE_TO_BIT:
            raise ValueError(f"Unsupported AC feature keyType: {kt}")
        mask |= 1 << KEY_TYPE_TO_BIT[kt]
    return mask


def parse_ac101v2(raw: bytes) -> dict:
    if len(raw) < 10 or raw[:8] != MAGIC:
        raise ValueError("Invalid AC101v2 header magic")

    pos = 8
    (protocol_count,) = struct.unpack_from("<H", raw, pos)
    pos += 2

    protocols: list[dict] = []
    for _ in range(protocol_count):
        pid, freq, cs_kind, quirks, modes_mask, phys_count, feat_mask, reserved = struct.unpack_from(
            "<HHBBBBIB", raw, pos
        )
        pos += 13

        templates: list[dict] = []
        for _ in range(phys_count):
            (kind,) = struct.unpack_from("<B", raw, pos)
            pos += 1
            if kind in (1, 2):
                (nbits,) = struct.unpack_from("<H", raw, pos)
                pos += 2
                templates.append({
                    "kind": kind,
                    "bit_count": nbits,
                })
            else:
                (
                    plen,
                    nbits,
                    s0,
                    s1,
                    dmark,
                    dep_kind,
                    dep_m0,
                    dep_m1,
                    fixed_odd_count,
                    special_even_count,
                ) = struct.unpack_from("<HHHHHBHHBB", raw, pos)
                pos += 17
                fixed_odd: list[list[int]] = []
                for _ in range(fixed_odd_count):
                    idx, val = struct.unpack_from("<HI", raw, pos)
                    pos += 6
                    fixed_odd.append([idx, val])
                special_even: list[list[int]] = []
                for _ in range(special_even_count):
                    idx, val = struct.unpack_from("<HH", raw, pos)
                    pos += 4
                    special_even.append([idx, val])
                templates.append({
                    "kind": kind,
                    "pulse_count": plen,
                    "bit_count": nbits,
                    "zero_space_us": s0,
                    "one_space_us": s1,
                    "default_mark_us": dmark,
                    "mark_dependency": dep_kind,
                    "mark_for_zero_us": dep_m0,
                    "mark_for_one_us": dep_m1,
                    "fixed_odd": fixed_odd,
                    "special_even": special_even,
                })

        slot_to_group = list(raw[pos : pos + 35])
        pos += 35
        group_count, temp_count, fan_count, swing_count = struct.unpack_from("<BBBB", raw, pos)
        pos += 4

        groups: list[dict] = []
        for _ in range(group_count):
            tmpl_idx, base_len, t_id, f_id, s_id = struct.unpack_from("<BBBBB", raw, pos)
            pos += 5
            base_hex = raw[pos : pos + base_len].hex()
            pos += base_len
            groups.append({
                "template_index": tmpl_idx,
                "temp_table_index": t_id,
                "fan_table_index": f_id,
                "swing_mask_index": s_id,
                "base_hex": base_hex,
            })

        temp_tables: list[list[str]] = []
        for _ in range(temp_count):
            (row_len,) = struct.unpack_from("<B", raw, pos)
            pos += 1
            rows: list[str] = []
            for _ in range(14):
                rows.append(raw[pos : pos + row_len].hex())
                pos += row_len
            temp_tables.append(rows)

        fan_tables: list[list[str]] = []
        for _ in range(fan_count):
            (row_len,) = struct.unpack_from("<B", raw, pos)
            pos += 1
            rows = []
            for _ in range(3):
                rows.append(raw[pos : pos + row_len].hex())
                pos += row_len
            fan_tables.append(rows)

        swing_masks: list[str] = []
        for _ in range(swing_count):
            (mask_len,) = struct.unpack_from("<B", raw, pos)
            pos += 1
            swing_masks.append(raw[pos : pos + mask_len].hex())
            pos += mask_len

        entry: dict = {
            "protocol_id": pid,
            "frequency_hz": freq,
            "checksum_kind": cs_kind,
            "checksum_name": CHECKSUM_KIND_NAMES.get(cs_kind, f"UNKNOWN_{cs_kind}"),
            "quirks": quirks,
            "modes_mask": modes_mask,
            "supported_modes": [
                MODE_NATIVE_NAMES[m] for m in sorted(MODE_NATIVE_NAMES) if (modes_mask & (1 << m)) != 0
            ],
            "feat_mask": feat_mask,
            "declared_key_types": feat_mask_to_keys(feat_mask),
            "reserved": reserved,
            "physical_templates": templates,
            "slot_to_group": slot_to_group,
            "groups": groups,
            "temp_tables": temp_tables,
            "fan_tables": fan_tables,
            "swing_masks": swing_masks,
        }

        if pid == 147:
            entry["p147_auto_table_hex"] = raw[pos : pos + 300].hex()
            pos += 300
        if pid == 185:
            entry["p185_on_template_hex"] = raw[pos : pos + 15].hex()
            pos += 15
            entry["p185_off_template_hex"] = raw[pos : pos + 15].hex()
            pos += 15

        protocols.append(entry)

    (remote_count,) = struct.unpack_from("<H", raw, pos)
    pos += 2
    remotes: list[dict] = []
    for _ in range(remote_count):
        (id_len,) = struct.unpack_from("<B", raw, pos)
        pos += 1
        remote_id = raw[pos : pos + id_len].decode("utf-8")
        pos += id_len
        (r_pid,) = struct.unpack_from("<H", raw, pos)
        pos += 2
        remotes.append({"remote_id": remote_id, "protocol_id": r_pid})

    if pos != len(raw):
        raise ValueError(f"Unexpected trailing bytes in AC101v2 stream: parsed {pos} of {len(raw)}")

    return {
        "format": "AC101v2",
        "protocol_count": len(protocols),
        "remote_count": len(remotes),
        "protocols": protocols,
        "remotes": remotes,
    }


def pack_ac101v2(doc: dict) -> bytes:
    if doc.get("format") != "AC101v2":
        raise ValueError(f"Unsupported spec JSON format: {doc.get('format')!r}")

    protocols = doc["protocols"]
    remotes = doc["remotes"]
    out = bytearray(MAGIC)
    out += struct.pack("<H", len(protocols))

    for p in protocols:
        pid = int(p["protocol_id"])
        freq = int(p["frequency_hz"])
        cs_kind = int(p["checksum_kind"])
        quirks = int(p["quirks"])
        modes_mask = int(p["modes_mask"])
        templates = p["physical_templates"]
        if "declared_key_types" in p:
            feat_mask = keys_to_feat_mask([int(k) for k in p["declared_key_types"]])
        else:
            feat_mask = int(p["feat_mask"])
        reserved = int(p.get("reserved", 0))

        out += struct.pack(
            "<HHBBBBIB",
            pid,
            freq,
            cs_kind,
            quirks,
            modes_mask,
            len(templates),
            feat_mask,
            reserved,
        )

        for t in templates:
            kind = int(t["kind"])
            out += struct.pack("<B", kind)
            if kind in (1, 2):
                out += struct.pack("<H", int(t["bit_count"]))
            else:
                fixed_odd = t["fixed_odd"]
                special_even = t["special_even"]
                out += struct.pack(
                    "<HHHHHBHHBB",
                    int(t["pulse_count"]),
                    int(t["bit_count"]),
                    int(t["zero_space_us"]),
                    int(t["one_space_us"]),
                    int(t["default_mark_us"]),
                    int(t["mark_dependency"]),
                    int(t["mark_for_zero_us"]),
                    int(t["mark_for_one_us"]),
                    len(fixed_odd),
                    len(special_even),
                )
                for idx, val in fixed_odd:
                    out += struct.pack("<HI", int(idx), int(val))
                for idx, val in special_even:
                    out += struct.pack("<HH", int(idx), int(val))

        slots = p["slot_to_group"]
        if len(slots) != 35:
            raise ValueError(f"Protocol {pid}: expected 35 slots, got {len(slots)}")
        out += bytes(int(s) for s in slots)

        groups = p["groups"]
        temp_tables = p["temp_tables"]
        fan_tables = p["fan_tables"]
        swing_masks = p["swing_masks"]
        out += struct.pack("<BBBB", len(groups), len(temp_tables), len(fan_tables), len(swing_masks))

        for g in groups:
            base_bytes = bytes.fromhex(g["base_hex"])
            out += struct.pack(
                "<BBBBB",
                int(g["template_index"]),
                len(base_bytes),
                int(g["temp_table_index"]),
                int(g["fan_table_index"]),
                int(g["swing_mask_index"]),
            )
            out += base_bytes

        for tt in temp_tables:
            if len(tt) != 14:
                raise ValueError(f"Protocol {pid}: expected 14 temp rows, got {len(tt)}")
            row_bytes = [bytes.fromhex(r) for r in tt]
            row_len = len(row_bytes[0])
            out += struct.pack("<B", row_len)
            for rb in row_bytes:
                if len(rb) != row_len:
                    raise ValueError(f"Protocol {pid}: inconsistent temp table row length")
                out += rb

        for ft in fan_tables:
            if len(ft) != 3:
                raise ValueError(f"Protocol {pid}: expected 3 fan rows, got {len(ft)}")
            row_bytes = [bytes.fromhex(r) for r in ft]
            row_len = len(row_bytes[0])
            out += struct.pack("<B", row_len)
            for rb in row_bytes:
                if len(rb) != row_len:
                    raise ValueError(f"Protocol {pid}: inconsistent fan table row length")
                out += rb

        for sm in swing_masks:
            mask_bytes = bytes.fromhex(sm)
            out += struct.pack("<B", len(mask_bytes))
            out += mask_bytes

        if pid == 147:
            tbl = bytes.fromhex(p["p147_auto_table_hex"])
            if len(tbl) != 300:
                raise ValueError(f"Protocol 147: expected 300-byte auto table, got {len(tbl)}")
            out += tbl
        if pid == 185:
            on_tpl = bytes.fromhex(p["p185_on_template_hex"])
            off_tpl = bytes.fromhex(p["p185_off_template_hex"])
            if len(on_tpl) != 15 or len(off_tpl) != 15:
                raise ValueError("Protocol 185: expected 15-byte on/off templates")
            out += on_tpl
            out += off_tpl

    out += struct.pack("<H", len(remotes))
    for r in remotes:
        rid_bytes = str(r["remote_id"]).encode("utf-8")
        out += struct.pack("<B", len(rid_bytes))
        out += rid_bytes
        out += struct.pack("<H", int(r["protocol_id"]))

    return bytes(out)


def render_kotlin_spec_file(spec_b64: str, line_width: int = 96) -> str:
    chunks = [spec_b64[i : i + line_width] for i in range(0, len(spec_b64), line_width)]
    lines = [
        "package org.qinyan.rimoat.data.ac",
        "",
        "/** Deflated Base64 protocol descriptor stream for all 101 bundled AC protocols (`AC101v2`). */",
        "internal object AcProtocolSpecData {",
        "    const val SPEC_ZLIB_BASE64: String =",
    ]
    for idx, chunk in enumerate(chunks):
        suffix = " +" if idx < len(chunks) - 1 else ""
        lines.append(f'        "{chunk}"{suffix}')
    lines.append("}")
    lines.append("")
    return "\n".join(lines)


def check_spec(
    kt_path: Path,
    features_path: Path | None = DEFAULT_FEATURES_JSON,
    index_path: Path | None = DEFAULT_INDEX_JSON,
) -> dict:
    errors: list[dict] = []
    spec_b64 = extract_spec_base64(kt_path)
    raw_bytes = decode_base64_to_raw(spec_b64)
    doc = parse_ac101v2(raw_bytes)

    # Full JSON text -> parse -> binary repack round-trip fidelity check
    json_text = json.dumps(doc, ensure_ascii=False, indent=2)
    doc_reloaded = json.loads(json_text)
    repacked_raw = pack_ac101v2(doc_reloaded)
    if repacked_raw != raw_bytes:
        errors.append({
            "kind": "binary_round_trip_mismatch",
            "original_len": len(raw_bytes),
            "repacked_len": len(repacked_raw),
        })

    repacked_b64 = encode_raw_to_base64(repacked_raw)
    if decode_base64_to_raw(repacked_b64) != raw_bytes:
        errors.append({"kind": "base64_zlib_round_trip_mismatch"})

    spec_by_pid = {p["protocol_id"]: p for p in doc["protocols"]}
    if features_path is not None and features_path.is_file():
        features = json.loads(features_path.read_text(encoding="utf-8"))
        feat_pids = {int(k) for k in features}
        if feat_pids != set(spec_by_pid):
            errors.append({"kind": "features_protocol_set_mismatch"})
        else:
            for pid_str, entry in features.items():
                pid = int(pid_str)
                expected_keys = sorted(int(k) for k in entry["keys"])
                actual_keys = sorted(spec_by_pid[pid]["declared_key_types"])
                if expected_keys != actual_keys:
                    errors.append({
                        "kind": "feature_keys_mismatch",
                        "protocol_id": pid,
                        "ac_features_keys": expected_keys,
                        "spec_keys": actual_keys,
                    })

    if index_path is not None and index_path.is_file():
        index_doc = json.loads(index_path.read_text(encoding="utf-8"))
        spec_remotes = {r["remote_id"]: r["protocol_id"] for r in doc["remotes"]}
        if spec_remotes != index_doc.get("remotes"):
            errors.append({"kind": "index_remotes_mismatch"})
        modes_map = index_doc.get("modes", {})
        for pid_str, mode_list in modes_map.items():
            pid = int(pid_str)
            p = spec_by_pid.get(pid)
            if p is None:
                errors.append({"kind": "missing_protocol_in_spec", "protocol_id": pid})
                continue
            spec_modes = [m for m in range(5) if (p["modes_mask"] & (1 << m)) != 0]
            if sorted(int(x) for x in mode_list) != spec_modes:
                errors.append({
                    "kind": "supported_modes_mismatch",
                    "protocol_id": pid,
                    "ac_index_modes": sorted(int(x) for x in mode_list),
                    "spec_modes": spec_modes,
                })

    return {
        "mode": "check",
        "status": "PASS" if not errors else "FAIL",
        "format": doc["format"],
        "protocol_count": doc["protocol_count"],
        "remote_count": doc["remote_count"],
        "raw_bytes": len(raw_bytes),
        "raw_sha256": hashlib.sha256(raw_bytes).hexdigest(),
        "base64_length": len(spec_b64),
        "round_trip_exact": repacked_raw == raw_bytes,
        "errors": errors,
    }


def sync_features_into_kt(kt_path: Path, features_path: Path) -> dict:
    spec_b64 = extract_spec_base64(kt_path)
    raw_bytes = decode_base64_to_raw(spec_b64)
    doc = parse_ac101v2(raw_bytes)
    features = json.loads(features_path.read_text(encoding="utf-8"))

    updated_pids: list[int] = []
    for p in doc["protocols"]:
        pid = p["protocol_id"]
        feat_entry = features.get(str(pid))
        if feat_entry is None:
            continue
        target_keys = sorted(int(k) for k in feat_entry["keys"])
        target_mask = keys_to_feat_mask(target_keys)
        if p["feat_mask"] != target_mask:
            p["feat_mask"] = target_mask
            p["declared_key_types"] = target_keys
            updated_pids.append(pid)

    new_raw = pack_ac101v2(doc)
    new_b64 = encode_raw_to_base64(new_raw)
    if decode_base64_to_raw(new_b64) != new_raw:
        raise RuntimeError("Repacked Base64 stream failed verification")

    kt_path.write_text(render_kotlin_spec_file(new_b64), encoding="utf-8", newline="\n")
    return {
        "mode": "sync-features",
        "status": "PASS",
        "updated_protocols": updated_pids,
        "raw_bytes": len(new_raw),
        "base64_length": len(new_b64),
    }


def main(argv: list[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(
        description="Export, repack, and verify Rimoat's AC101v2 protocol spec descriptor stream."
    )
    parser.add_argument("--kt", type=Path, default=DEFAULT_SPEC_KT, help="Path to AcProtocolSpecData.kt.")
    parser.add_argument("--features", type=Path, default=DEFAULT_FEATURES_JSON, help="Path to ac_features.json.")
    parser.add_argument("--index", type=Path, default=DEFAULT_INDEX_JSON, help="Path to ac_index.json.")
    parser.add_argument("--check", action="store_true", help="Verify exact JSON/binary round-trip and asset alignment.")
    parser.add_argument("--export", type=str, default=None, help="Export human-readable JSON to path (or '-' for stdout).")
    parser.add_argument("--repack", type=Path, default=None, help="Repack human-readable JSON back into Base64.")
    parser.add_argument("--write-kt", action="store_true", help="With --repack, overwrite --kt with the repacked Base64.")
    parser.add_argument(
        "--sync-features",
        action="store_true",
        help="Sync declared key masks from --features into --kt via AC101v2 repack.",
    )
    args = parser.parse_args(argv)

    if args.export is not None:
        raw_bytes = decode_base64_to_raw(extract_spec_base64(args.kt))
        doc = parse_ac101v2(raw_bytes)
        payload = json.dumps(doc, ensure_ascii=False, indent=2) + "\n"
        if args.export == "-":
            sys.stdout.write(payload)
        else:
            out_path = Path(args.export)
            out_path.parent.mkdir(parents=True, exist_ok=True)
            out_path.write_text(payload, encoding="utf-8", newline="\n")
            print(json.dumps({"mode": "export", "status": "PASS", "output": str(out_path), "protocol_count": doc["protocol_count"]}))
        return 0

    if args.repack is not None:
        doc = json.loads(args.repack.read_text(encoding="utf-8"))
        new_raw = pack_ac101v2(doc)
        new_b64 = encode_raw_to_base64(new_raw)
        if pack_ac101v2(parse_ac101v2(decode_base64_to_raw(new_b64))) != new_raw:
            raise RuntimeError("Repacked AC101v2 stream failed round-trip check")
        if args.write_kt:
            args.kt.write_text(render_kotlin_spec_file(new_b64), encoding="utf-8", newline="\n")
            print(json.dumps({
                "mode": "repack",
                "status": "PASS",
                "written_kt": str(args.kt),
                "raw_bytes": len(new_raw),
                "base64_length": len(new_b64),
            }, indent=2))
        else:
            print(new_b64)
        return 0

    if args.sync_features:
        report = sync_features_into_kt(args.kt, args.features)
        print(json.dumps(report, ensure_ascii=False, indent=2))
        return 0

    report = check_spec(args.kt, args.features, args.index)
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
