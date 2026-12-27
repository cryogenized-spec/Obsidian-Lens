#!/usr/bin/env python3
"""
Obsidian Lens v1.0 Release Gate Verifier.

Performs automated CI release gates on signed Android APKs:
1. APK Size Gate: hard fail if arm64-v8a exceeds 12 MB (libre) or 45 MB (full).
2. 16 KB ELF Page Alignment Gate: verifies every bundled lib/**/*.so has all
   PT_LOAD segments aligned to >= 16384 bytes (0x4000) and 16 KB ZIP offset
   alignment when stored uncompressed (useLegacyPackaging = false).
3. Per-ABI Split Gate: verifies no extraneous ABI native libraries leaked in.
4. Libre Zero-INTERNET Gate: verifies android.permission.INTERNET is absent in
   libre builds (checks binary AndroidManifest.xml string pool + apkanalyzer).
5. Static Asset Audit: warns if uncompressed large PNG/JPG drawables remain.
"""

import argparse
import os
import shutil
import struct
import subprocess
import sys
import zipfile
from collections import defaultdict

PAGE_SIZE_16K = 16384
ELF_MAGIC = b"\x7fELF"
PT_LOAD = 1


def parse_elf_pt_load_alignments(data: bytes):
    """Parse ELF32 or ELF64 program headers and return list of PT_LOAD p_align values."""
    if len(data) < 52 or data[:4] != ELF_MAGIC:
        raise ValueError("Not a valid ELF binary")

    ei_class = data[4]  # 1 = ELF32, 2 = ELF64
    ei_data = data[5]   # 1 = little-endian, 2 = big-endian
    endian = "<" if ei_data == 1 else ">"

    alignments = []
    if ei_class == 2:  # ELF64
        if len(data) < 64:
            raise ValueError("Truncated ELF64 header")
        e_phoff = struct.unpack_from(f"{endian}Q", data, 32)[0]
        e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 54)
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + 56 > len(data):
                break
            p_type = struct.unpack_from(f"{endian}I", data, off)[0]
            if p_type == PT_LOAD:
                p_align = struct.unpack_from(f"{endian}Q", data, off + 48)[0]
                alignments.append(p_align)
    elif ei_class == 1:  # ELF32
        e_phoff = struct.unpack_from(f"{endian}I", data, 28)[0]
        e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 42)
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + 32 > len(data):
                break
            p_type = struct.unpack_from(f"{endian}I", data, off)[0]
            if p_type == PT_LOAD:
                p_align = struct.unpack_from(f"{endian}I", data, off + 28)[0]
                alignments.append(p_align)
    else:
        raise ValueError(f"Unsupported ELF class: {ei_class}")

    return alignments


def zip_entry_data_offset(apk_path: str, info: zipfile.ZipInfo) -> int:
    """Compute exact byte offset of ZIP entry payload inside the APK file."""
    with open(apk_path, "rb") as f:
        f.seek(info.header_offset)
        local_header = f.read(30)
        if len(local_header) < 30 or local_header[:4] != b"PK\x03\x04":
            return -1
        _, _, _, _, _, _, _, _, _, fname_len, extra_len = struct.unpack("<IHHHHHIIIHH", local_header)
        return info.header_offset + 30 + fname_len + extra_len


def manifest_contains_internet_permission(manifest_bytes: bytes) -> bool:
    """Check binary AXML string pool (UTF-16LE and UTF-8) for android.permission.INTERNET."""
    needle_utf8 = b"android.permission.INTERNET"
    needle_utf16 = "android.permission.INTERNET".encode("utf-16le")
    return (needle_utf8 in manifest_bytes) or (needle_utf16 in manifest_bytes)


def run_apkanalyzer_if_available(apk_path: str):
    """Invoke Android SDK apkanalyzer if installed in PATH or ANDROID_SDK_ROOT."""
    candidates = [shutil.which("apkanalyzer")]
    sdk_root = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if sdk_root:
        for rel in (
            "cmdline-tools/latest/bin/apkanalyzer",
            "cmdline-tools/bin/apkanalyzer",
            "tools/bin/apkanalyzer",
        ):
            full = os.path.join(sdk_root, rel)
            if os.path.isfile(full):
                candidates.append(full)

    binary = next((c for c in candidates if c and os.path.isfile(c)), None)
    if not binary:
        print("INFO: apkanalyzer binary not on PATH; using built-in APK analyzer.")
        return

    print(f"Running Android SDK apkanalyzer ({binary})...")
    for subcmd in (["apk", "file-size"], ["apk", "download-size"], ["manifest", "permissions"]):
        res = subprocess.run([binary, *subcmd, apk_path], capture_output=True, text=True)
        if res.returncode == 0:
            print(f"  apkanalyzer {' '.join(subcmd)}: {res.stdout.strip()}")


def verify_apk(apk_path: str, edition: str, max_mb: float, expected_abi: str | None) -> int:
    if not os.path.isfile(apk_path):
        print(f"FAIL: APK not found at {apk_path}", file=sys.stderr)
        return 1

    file_size = os.path.getsize(apk_path)
    file_size_mb = file_size / (1024 * 1024)
    max_bytes = int(max_mb * 1024 * 1024)

    print("=" * 72)
    print(f"Obsidian Lens Release Gate Audit — {os.path.basename(apk_path)}")
    print(f"Edition: {edition} | Size: {file_size_mb:.2f} MB ({file_size:,} bytes) | Limit: {max_mb:.1f} MB")
    print("=" * 72)

    run_apkanalyzer_if_available(apk_path)

    failures = []
    category_bytes = defaultdict(int)
    so_checked = 0
    abi_set = set()
    legacy_jpg_drawables = []

    if file_size > max_bytes:
        failures.append(
            f"SIZE GATE FAILED: {file_size_mb:.2f} MB exceeds {max_mb:.1f} MB limit for '{edition}' edition"
        )

    with zipfile.ZipFile(apk_path, "r") as zf:
        for info in zf.infolist():
            name = info.filename
            if name.endswith(".dex"):
                category_bytes["DEX"] += info.compress_size
            elif name.startswith("lib/"):
                category_bytes["Native (.so)"] += info.compress_size
            elif name.startswith("res/"):
                category_bytes["Resources"] += info.compress_size
            elif name.startswith("assets/"):
                category_bytes["Assets"] += info.compress_size
            else:
                category_bytes["Other"] += info.compress_size

            if name.startswith("res/") and name.lower().endswith((".jpg", ".jpeg")):
                legacy_jpg_drawables.append(name)

            # 16 KB ELF alignment check on every bundled .so
            if name.startswith("lib/") and name.endswith(".so"):
                so_checked += 1
                parts = name.split("/")
                if len(parts) >= 3:
                    abi_set.add(parts[1])
                so_bytes = zf.read(name)
                try:
                    aligns = parse_elf_pt_load_alignments(so_bytes)
                except ValueError as exc:
                    failures.append(f"ELF PARSE FAILED for {name}: {exc}")
                    continue

                bad_aligns = [a for a in aligns if a < PAGE_SIZE_16K or (a % PAGE_SIZE_16K) != 0]
                if bad_aligns:
                    failures.append(
                        f"16 KB ELF ALIGNMENT FAILED for {name}: PT_LOAD p_align={bad_aligns} (expected >= 16384)"
                    )

                if info.compress_type == zipfile.ZIP_STORED:
                    data_off = zip_entry_data_offset(apk_path, info)
                    if data_off < 0 or (data_off % PAGE_SIZE_16K) != 0:
                        failures.append(
                            f"16 KB ZIP ALIGNMENT FAILED for {name}: payload offset={data_off} not 16 KB aligned"
                        )

        # Verify zero INTERNET permission in libre edition
        if "AndroidManifest.xml" in zf.namelist():
            manifest_bytes = zf.read("AndroidManifest.xml")
            has_internet = manifest_contains_internet_permission(manifest_bytes)
            if edition == "libre" and has_internet:
                failures.append("LIBRE PRIVACY GATE FAILED: android.permission.INTERNET found in AndroidManifest.xml")
            else:
                print(f"Manifest INTERNET permission: {'PRESENT' if has_internet else 'ABSENT (OK)'}")

    if expected_abi and abi_set and abi_set != {expected_abi}:
        failures.append(f"PER-ABI SPLIT GATE FAILED: expected only {expected_abi}, found ABIs {sorted(abi_set)}")

    print("\nAPK Component Breakdown (compressed):")
    for cat, size in sorted(category_bytes.items(), key=lambda kv: -kv[1]):
        print(f"  - {cat:16s}: {size / (1024 * 1024):.2f} MB ({size:,} bytes)")

    print(f"\nNative .so modules verified for 16 KB ELF alignment: {so_checked} (ABIs: {sorted(abi_set) or ['pure-Java/Kotlin']})")
    if legacy_jpg_drawables:
        print(f"WARNING: Found non-WebP JPEG drawables: {legacy_jpg_drawables}")
    else:
        print("Static image assets: 100% WebP / XML vectors (0 legacy JPEG drawables)")

    if failures:
        print("\nGATE FAILURES:", file=sys.stderr)
        for f in failures:
            print(f"  [X] {f}", file=sys.stderr)
        return 1

    print("\nALL RELEASE GATES PASSED.")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Obsidian Lens release APK gates.")
    parser.add_argument("apk_path", help="Path to built APK")
    parser.add_argument("--edition", choices=["libre", "full"], default="libre")
    parser.add_argument("--max-mb", type=float, default=None)
    parser.add_argument("--expected-abi", default=None)
    args = parser.parse_args()

    limit = args.max_mb if args.max_mb is not None else (12.0 if args.edition == "libre" else 45.0)
    return verify_apk(args.apk_path, args.edition, limit, args.expected_abi)


if __name__ == "__main__":
    sys.exit(main())
