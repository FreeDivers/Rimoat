"""Verify 16KB ELF PT_LOAD page alignment for Android shared libraries (.so) and APKs.

Checks that every PT_LOAD segment in every inspected ELF binary satisfies:
- p_align >= 0x4000 and is a power of two (exact 0x4000 for strict libraries)
- (p_vaddr - p_offset) % 0x4000 == 0
- For ZIP_STORED .so entries inside an APK, the ZIP data offset is aligned to 0x4000

Usage:
    python -B tools/verify_elf_page_size.py --apk app/build/outputs/apk/release/app-release-unsigned.apk
    python -B tools/verify_elf_page_size.py --file path/to/library.so
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import struct
import sys
from typing import Sequence
import zipfile


ELF_MAGIC = b"\x7fELF"
ELFCLASS32 = 1
ELFCLASS64 = 2
ELFDATA2LSB = 1
ELFDATA2MSB = 2
PT_LOAD = 1
PAGE_SIZE_16K = 0x4000
DEFAULT_EXACT_16K_LIBS: tuple[str, ...] = ()


def inspect_elf_bytes(
    data: bytes,
    label: str,
    *,
    require_exact_16k: bool = False,
) -> dict:
    """Inspect ELF program headers in memory and return structured alignment diagnostics."""
    errors: list[dict] = []
    segments: list[dict] = []

    if len(data) < 52 or data[:4] != ELF_MAGIC:
        return {
            "path": label,
            "size_bytes": len(data),
            "elf_class": None,
            "pt_load_segments": [],
            "errors": [{"kind": "not_an_elf", "path": label}],
        }

    ei_class = data[4]
    ei_data = data[5]
    if ei_data == ELFDATA2LSB:
        endian = "<"
    elif ei_data == ELFDATA2MSB:
        endian = ">"
    else:
        return {
            "path": label,
            "size_bytes": len(data),
            "elf_class": ei_class,
            "pt_load_segments": [],
            "errors": [{"kind": "unsupported_elf_endianness", "path": label, "ei_data": ei_data}],
        }

    if ei_class == ELFCLASS64:
        if len(data) < 64:
            return {
                "path": label,
                "size_bytes": len(data),
                "elf_class": 64,
                "pt_load_segments": [],
                "errors": [{"kind": "truncated_elf_header", "path": label}],
            }
        (e_phoff,) = struct.unpack_from(endian + "Q", data, 32)
        e_phentsize, e_phnum = struct.unpack_from(endian + "HH", data, 54)
        min_ph_size = 56
        ph_format = endian + "IIQQQQQQ"
    elif ei_class == ELFCLASS32:
        (e_phoff,) = struct.unpack_from(endian + "I", data, 28)
        e_phentsize, e_phnum = struct.unpack_from(endian + "HH", data, 42)
        min_ph_size = 32
        ph_format = endian + "IIIIIIII"
    else:
        return {
            "path": label,
            "size_bytes": len(data),
            "elf_class": ei_class,
            "pt_load_segments": [],
            "errors": [{"kind": "unsupported_elf_class", "path": label, "ei_class": ei_class}],
        }

    if e_phnum == 0 or e_phentsize < min_ph_size or e_phoff + e_phnum * e_phentsize > len(data):
        errors.append({
            "kind": "invalid_program_header_table",
            "path": label,
            "e_phoff": e_phoff,
            "e_phentsize": e_phentsize,
            "e_phnum": e_phnum,
        })
        return {
            "path": label,
            "size_bytes": len(data),
            "elf_class": 64 if ei_class == ELFCLASS64 else 32,
            "pt_load_segments": [],
            "errors": errors,
        }

    for idx in range(e_phnum):
        offset = e_phoff + idx * e_phentsize
        if ei_class == ELFCLASS64:
            p_type, _flags, p_offset, p_vaddr, _paddr, _filesz, _memsz, p_align = struct.unpack_from(ph_format, data, offset)
        else:
            p_type, p_offset, p_vaddr, _paddr, _filesz, _memsz, _flags, p_align = struct.unpack_from(ph_format, data, offset)

        if p_type != PT_LOAD:
            continue

        vaddr_offset_mod = (p_vaddr - p_offset) % PAGE_SIZE_16K
        seg_info = {
            "index": idx,
            "p_align": hex(p_align),
            "p_vaddr": hex(p_vaddr),
            "p_offset": hex(p_offset),
            "vaddr_minus_offset_mod_16k": vaddr_offset_mod,
        }
        segments.append(seg_info)

        is_power_of_two = p_align > 0 and (p_align & (p_align - 1)) == 0
        align_ok = (p_align == PAGE_SIZE_16K) if require_exact_16k else (
            p_align >= PAGE_SIZE_16K and is_power_of_two
        )
        if not align_ok:
            errors.append({
                "kind": "invalid_pt_load_alignment",
                "path": label,
                "segment_index": idx,
                "p_align": hex(p_align),
                "expected": "0x4000" if require_exact_16k else ">= 0x4000 (power of 2)",
            })
        if vaddr_offset_mod != 0:
            errors.append({
                "kind": "misaligned_vaddr_offset",
                "path": label,
                "segment_index": idx,
                "p_vaddr": hex(p_vaddr),
                "p_offset": hex(p_offset),
                "remainder": vaddr_offset_mod,
            })

    if not segments:
        errors.append({"kind": "no_pt_load_segments", "path": label})

    return {
        "path": label,
        "size_bytes": len(data),
        "elf_class": 64 if ei_class == ELFCLASS64 else 32,
        "pt_load_segments": segments,
        "errors": errors,
    }


def _basename(label: str) -> str:
    return label.rsplit("/", 1)[-1].rsplit("\\", 1)[-1]


def _zip_entry_data_offset(apk_file, info: zipfile.ZipInfo) -> int:
    """Compute the exact byte offset of an entry's payload from its ZIP local file header."""
    apk_file.seek(info.header_offset)
    header = apk_file.read(30)
    if len(header) != 30 or header[:4] != b"PK\x03\x04":
        raise ValueError(f"Invalid ZIP local file header for {info.filename!r}")
    name_len, extra_len = struct.unpack_from("<HH", header, 26)
    return info.header_offset + 30 + name_len + extra_len


def verify_apk(
    apk_path: Path,
    *,
    exact_16k_libs: Sequence[str] = DEFAULT_EXACT_16K_LIBS,
    require_libs: Sequence[str] = (),
    forbid_libs: Sequence[str] = (),
    require_abis: Sequence[str] = (),
) -> dict:
    """Inspect all lib/<abi>/*.so files inside an APK archive."""
    errors: list[dict] = []
    libraries: list[dict] = []
    exact_set = set(exact_16k_libs)

    if not apk_path.is_file():
        return {
            "status": "FAIL",
            "source": str(apk_path),
            "libraries": [],
            "errors": [{"kind": "missing_apk", "path": str(apk_path)}],
        }

    found_by_abi: dict[str, set[str]] = {}
    try:
        with apk_path.open("rb") as raw_apk, zipfile.ZipFile(raw_apk, "r") as archive:
            so_infos = sorted(
                (info for info in archive.infolist()
                 if info.filename.startswith("lib/") and info.filename.endswith(".so")),
                key=lambda item: item.filename,
            )
            for info in so_infos:
                entry = info.filename
                parts = entry.split("/")
                abi = parts[1] if len(parts) >= 3 else "unknown"
                lib_name = parts[-1]
                found_by_abi.setdefault(abi, set()).add(lib_name)
                data = archive.read(info)
                result = inspect_elf_bytes(data, entry, require_exact_16k=(lib_name in exact_set))
                result["abi"] = abi
                result["zip_compress_type"] = info.compress_type
                if info.compress_type == zipfile.ZIP_STORED:
                    try:
                        data_offset = _zip_entry_data_offset(raw_apk, info)
                    except ValueError as exc:
                        result["errors"].append({
                            "kind": "invalid_zip_local_header",
                            "path": entry,
                            "detail": str(exc),
                        })
                    else:
                        result["zip_data_offset"] = hex(data_offset)
                        remainder = data_offset % PAGE_SIZE_16K
                        if remainder != 0:
                            result["errors"].append({
                                "kind": "misaligned_zip_entry",
                                "path": entry,
                                "data_offset": hex(data_offset),
                                "remainder": remainder,
                            })
                libraries.append(result)
                errors.extend(result["errors"])
    except zipfile.BadZipFile as exc:
        return {
            "status": "FAIL",
            "source": str(apk_path),
            "libraries": [],
            "errors": [{"kind": "invalid_apk_zip", "path": str(apk_path), "detail": str(exc)}],
        }

    if not libraries:
        errors.append({"kind": "no_native_libraries_found", "path": str(apk_path)})

    for abi in require_abis:
        if abi not in found_by_abi:
            errors.append({"kind": "missing_required_abi", "abi": abi})
            continue
        for req_lib in require_libs:
            if req_lib not in found_by_abi[abi]:
                errors.append({"kind": "missing_required_library", "abi": abi, "library": req_lib})

    if require_libs and not require_abis:
        all_libs = {lib for libs in found_by_abi.values() for lib in libs}
        for req_lib in require_libs:
            if req_lib not in all_libs:
                errors.append({"kind": "missing_required_library", "library": req_lib})

    if forbid_libs:
        forbid_set = set(forbid_libs)
        for abi, libs in sorted(found_by_abi.items()):
            for forbidden in sorted(libs & forbid_set):
                errors.append({"kind": "forbidden_library_present", "abi": abi, "library": forbidden})

    return {
        "status": "PASS" if not errors else "FAIL",
        "source": str(apk_path),
        "checked_libraries": len(libraries),
        "abis": sorted(found_by_abi.keys()),
        "libraries": libraries,
        "errors": errors,
    }


def verify_paths(
    *,
    apk_paths: Sequence[Path] = (),
    dir_paths: Sequence[Path] = (),
    file_paths: Sequence[Path] = (),
    exact_16k_libs: Sequence[str] = DEFAULT_EXACT_16K_LIBS,
    require_libs: Sequence[str] = (),
    forbid_libs: Sequence[str] = (),
    require_abis: Sequence[str] = (),
) -> dict:
    """Verify one or more APKs, directories, and/or individual .so files."""
    errors: list[dict] = []
    libraries: list[dict] = []
    exact_set = set(exact_16k_libs)

    for apk_path in apk_paths:
        apk_report = verify_apk(
            apk_path,
            exact_16k_libs=exact_16k_libs,
            require_libs=require_libs,
            forbid_libs=forbid_libs,
            require_abis=require_abis,
        )
        libraries.extend(apk_report["libraries"])
        errors.extend(apk_report["errors"])

    for dir_path in dir_paths:
        if not dir_path.is_dir():
            errors.append({"kind": "missing_directory", "path": str(dir_path)})
            continue
        so_files = sorted(p for p in dir_path.rglob("*.so") if p.is_file())
        if not so_files:
            errors.append({"kind": "no_native_libraries_found", "path": str(dir_path)})
            continue
        found_libs = set()
        for so_file in so_files:
            rel = so_file.relative_to(dir_path).as_posix()
            lib_name = so_file.name
            found_libs.add(lib_name)
            result = inspect_elf_bytes(
                so_file.read_bytes(),
                rel,
                require_exact_16k=(lib_name in exact_set),
            )
            libraries.append(result)
            errors.extend(result["errors"])
        for req_lib in require_libs:
            if req_lib not in found_libs:
                errors.append({"kind": "missing_required_library", "path": str(dir_path), "library": req_lib})
        for forbidden in sorted(found_libs & set(forbid_libs)):
            errors.append({"kind": "forbidden_library_present", "path": str(dir_path), "library": forbidden})

    for file_path in file_paths:
        if not file_path.is_file():
            errors.append({"kind": "missing_file", "path": str(file_path)})
            continue
        lib_name = _basename(file_path.as_posix())
        result = inspect_elf_bytes(
            file_path.read_bytes(),
            file_path.as_posix(),
            require_exact_16k=(lib_name in exact_set),
        )
        libraries.append(result)
        errors.extend(result["errors"])

    if not apk_paths and not dir_paths and not file_paths:
        errors.append({"kind": "no_targets_specified"})

    return {
        "status": "PASS" if not errors else "FAIL",
        "checked_libraries": len(libraries),
        "libraries": libraries,
        "errors": errors,
    }


def main(argv: Sequence[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Verify 16KB ELF PT_LOAD alignment of Android .so libraries and APKs.")
    parser.add_argument("--apk", type=Path, action="append", default=[], help="APK file to inspect.")
    parser.add_argument("--dir", type=Path, action="append", default=[], help="Directory of .so files to scan recursively.")
    parser.add_argument("--file", type=Path, action="append", default=[], help="Individual .so file to inspect.")
    parser.add_argument(
        "--exact-16k-lib",
        action="append",
        default=None,
        help="Library basename requiring exact p_align == 0x4000.",
    )
    parser.add_argument(
        "--require-lib",
        action="append",
        default=[],
        help="Library basename that must be present in each inspected APK/directory.",
    )
    parser.add_argument(
        "--forbid-lib",
        action="append",
        default=[],
        help="Library basename that must NOT be present in any inspected APK/directory.",
    )
    parser.add_argument(
        "--require-abi",
        action="append",
        default=[],
        help="ABI that must be present in each inspected APK (e.g. arm64-v8a).",
    )
    args = parser.parse_args(argv)

    exact_libs = tuple(args.exact_16k_lib) if args.exact_16k_lib is not None else DEFAULT_EXACT_16K_LIBS
    report = verify_paths(
        apk_paths=args.apk,
        dir_paths=args.dir,
        file_paths=args.file,
        exact_16k_libs=exact_libs,
        require_libs=args.require_lib,
        forbid_libs=args.forbid_lib,
        require_abis=args.require_abi,
    )
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
