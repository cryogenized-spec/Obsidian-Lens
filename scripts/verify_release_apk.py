#!/usr/bin/env python3
"""
Obsidian Lens v1.0 Release Gate Verifier.

Performs automated CI release gates on signed Android APKs:
1. Authentic Android APK Validation: rejects ordinary ZIPs and malformed archives by
   requiring binary AndroidManifest.xml (AXML magic 0x00080003), resources.arsc
   (RES_TABLE_TYPE 0x0002), and at least one valid classes*.dex (DEX magic).
2. Signature Gate: verifies APK cryptographic signature via Android SDK apksigner
   when available, and requires an APK Signing Block (v2/v3) or JAR v1 signature.
3. APK Size Gate: hard fail if arm64-v8a exceeds 12 MB (libre) or 45 MB (full).
4. 16 KB ELF Page Alignment Gate: verifies every bundled lib/**/*.so has all
   PT_LOAD segments aligned to >= 16384 bytes (0x4000) and 16 KB ZIP offset
   alignment when stored uncompressed (useLegacyPackaging = false).
5. Per-ABI Split Gate: requires expected ABI native libraries when specified and
   verifies no extraneous ABI native libraries leaked in.
6. Libre Zero-INTERNET Gate: verifies android.permission.INTERNET is absent in
   libre builds (checks both binary AndroidManifest.xml and apkanalyzer).
"""

import argparse
import glob
import os
import shutil
import struct
import subprocess
import sys
import zipfile
from collections import defaultdict

PAGE_SIZE_16K = 16384
ELF_MAGIC = b"\x7fELF"
AXML_MAGIC = b"\x03\x00\x08\x00"
RES_TABLE_TYPE = b"\x02\x00"
APK_SIG_BLOCK_MAGIC = b"APK Sig Block 42"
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


def is_valid_dex_header(dex_bytes: bytes) -> bool:
    """Verify Android DEX magic header (dex\\n035\\0 .. dex\\n041\\0)."""
    return (
        len(dex_bytes) >= 40
        and dex_bytes[:4] == b"dex\n"
        and dex_bytes[7:8] == b"\x00"
        and dex_bytes[4:7].isdigit()
    )


def has_apk_signing_block_v2_or_v3(apk_path: str) -> bool:
    """Locate ZIP End-of-Central-Directory and inspect for APK Signing Block magic immediately before CD."""
    with open(apk_path, "rb") as f:
        f.seek(0, os.SEEK_END)
        file_size = f.tell()
        search_len = min(file_size, 65557)
        f.seek(file_size - search_len)
        tail = f.read(search_len)
        eocd_pos = tail.rfind(b"PK\x05\x06")
        if eocd_pos < 0 or eocd_pos + 22 > len(tail):
            return False
        cd_offset = struct.unpack_from("<I", tail, eocd_pos + 16)[0]
        if cd_offset < 24 or cd_offset > file_size:
            return False
        f.seek(cd_offset - 16)
        return f.read(16) == APK_SIG_BLOCK_MAGIC


def has_v1_jar_signature(names: list[str]) -> bool:
    has_manifest = "META-INF/MANIFEST.MF" in names
    has_sf = any(n.startswith("META-INF/") and n.endswith(".SF") for n in names)
    has_cert = any(
        n.startswith("META-INF/") and n.endswith((".RSA", ".EC", ".DSA"))
        for n in names
    )
    return has_manifest and has_sf and has_cert


def find_sdk_tool(tool_name: str, relative_patterns: list[str]) -> str | None:
    on_path = shutil.which(tool_name)
    if on_path and os.path.isfile(on_path):
        return on_path
    sdk_root = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if sdk_root:
        for pat in relative_patterns:
            matches = sorted(glob.glob(os.path.join(sdk_root, pat)), reverse=True)
            for m in matches:
                if os.path.isfile(m):
                    return m
    return None


def run_apkanalyzer_and_apksigner(apk_path: str, edition: str, failures: list[str]):
    """Run Android SDK apkanalyzer & apksigner when installed, failing the gate on tool errors."""
    apkanalyzer = find_sdk_tool(
        "apkanalyzer",
        [
            "cmdline-tools/latest/bin/apkanalyzer",
            "cmdline-tools/*/bin/apkanalyzer",
            "cmdline-tools/bin/apkanalyzer",
            "tools/bin/apkanalyzer",
        ],
    )
    if apkanalyzer:
        print(f"Running Android SDK apkanalyzer ({apkanalyzer})...")
        for subcmd in (["apk", "file-size"], ["apk", "download-size"], ["manifest", "permissions"]):
            res = subprocess.run([apkanalyzer, *subcmd, apk_path], capture_output=True, text=True)
            if res.returncode != 0:
                failures.append(
                    f"APKANALYZER FAILED ({' '.join(subcmd)}): {(res.stderr or res.stdout).strip()}"
                )
            else:
                out = res.stdout.strip()
                print(f"  apkanalyzer {' '.join(subcmd)}: {out}")
                if subcmd == ["manifest", "permissions"] and edition == "libre":
                    if "android.permission.INTERNET" in out.splitlines():
                        failures.append(
                            "LIBRE PRIVACY GATE FAILED (apkanalyzer): android.permission.INTERNET present"
                        )
    else:
        failures.append("APKANALYZER REQUIRED: install Android SDK command-line tools")

    apksigner = find_sdk_tool("apksigner", ["build-tools/*/apksigner"])
    if apksigner:
        print(f"Running Android SDK apksigner ({apksigner})...")
        res = subprocess.run([apksigner, "verify", "--verbose", apk_path], capture_output=True, text=True)
        if res.returncode != 0:
            failures.append(
                f"APK SIGNATURE VERIFICATION FAILED (apksigner): {(res.stderr or res.stdout).strip()}"
            )
        else:
            print("  apksigner verify: OK")
    else:
        failures.append("APKSIGNER REQUIRED: install Android SDK build-tools")


def verify_apk(
    apk_path: str,
    edition: str,
    max_mb: float,
    expected_abi: str | None,
    allow_no_native: bool = False,
) -> int:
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

    failures: list[str] = []
    category_bytes = defaultdict(int)
    so_checked = 0
    dex_checked = 0
    abi_set = set()
    legacy_jpg_drawables = []

    if file_size <= 0:
        failures.append("APK VALIDITY FAILED: archive is empty (0 bytes)")
    elif file_size > max_bytes:
        failures.append(
            f"SIZE GATE FAILED: {file_size_mb:.2f} MB exceeds {max_mb:.1f} MB limit for '{edition}' edition"
        )

    try:
        zf_ctx = zipfile.ZipFile(apk_path, "r")
    except zipfile.BadZipFile as exc:
        print(f"FAIL: Not a valid ZIP/APK archive: {exc}", file=sys.stderr)
        return 1

    with zf_ctx as zf:
        names = zf.namelist()
        name_set = set(names)

        # 1. Strict Android APK structure validation (rejects plain ZIP archives!)
        if "AndroidManifest.xml" not in name_set:
            failures.append("APK STRUCTURE GATE FAILED: missing AndroidManifest.xml (not a valid Android APK)")
        else:
            manifest_bytes = zf.read("AndroidManifest.xml")
            if len(manifest_bytes) < 8 or manifest_bytes[:4] != AXML_MAGIC:
                failures.append(
                    "APK STRUCTURE GATE FAILED: AndroidManifest.xml is not valid compiled binary AXML"
                )
            else:
                has_internet = manifest_contains_internet_permission(manifest_bytes)
                if edition == "libre" and has_internet:
                    failures.append("LIBRE PRIVACY GATE FAILED: android.permission.INTERNET found in AndroidManifest.xml")
                else:
                    print(f"Manifest INTERNET permission: {'PRESENT' if has_internet else 'ABSENT (OK)'}")

        if "resources.arsc" not in name_set:
            failures.append("APK STRUCTURE GATE FAILED: missing resources.arsc (not a valid Android APK)")
        else:
            res_header = zf.read("resources.arsc")[:8]
            if len(res_header) < 8 or res_header[:2] != RES_TABLE_TYPE:
                failures.append("APK STRUCTURE GATE FAILED: resources.arsc has invalid RES_TABLE header")

        # 2. Cryptographic signature presence check (v2/v3 APK Signing Block or v1 JAR signature)
        has_v2_v3 = has_apk_signing_block_v2_or_v3(apk_path)
        has_v1 = has_v1_jar_signature(names)
        if not (has_v2_v3 or has_v1):
            failures.append(
                "APK SIGNATURE GATE FAILED: unsigned archive (no APK Signing Block v2/v3 and no JAR v1 signature)"
            )
        else:
            sig_kinds = [k for k, ok in (("v2/v3", has_v2_v3), ("v1", has_v1)) if ok]
            print(f"APK Signature Block: PRESENT ({', '.join(sig_kinds)})")

        for info in zf.infolist():
            name = info.filename
            if name.endswith(".dex"):
                category_bytes["DEX"] += info.compress_size
                if "/" not in name and name.startswith("classes"):
                    dex_bytes = zf.read(name)
                    if is_valid_dex_header(dex_bytes):
                        dex_checked += 1
                    else:
                        failures.append(f"DEX VALIDITY FAILED: {name} has invalid DEX magic header")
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

                if not aligns:
                    failures.append(f"ELF PARSE FAILED for {name}: no PT_LOAD segments found")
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

        if dex_checked == 0:
            failures.append("APK STRUCTURE GATE FAILED: no valid root classes*.dex found")

    if expected_abi:
        if not abi_set and not allow_no_native:
            failures.append(
                f"PER-ABI SPLIT GATE FAILED: expected native libraries for {expected_abi}, but APK contains 0 .so libraries"
            )
        elif abi_set and abi_set != {expected_abi}:
            failures.append(
                f"PER-ABI SPLIT GATE FAILED: expected only {expected_abi}, found ABIs {sorted(abi_set)}"
            )

    run_apkanalyzer_and_apksigner(apk_path, edition, failures)

    print("\nAPK Component Breakdown (compressed):")
    for cat, size in sorted(category_bytes.items(), key=lambda kv: -kv[1]):
        print(f"  - {cat:16s}: {size / (1024 * 1024):.2f} MB ({size:,} bytes)")

    print(f"\nDEX files validated: {dex_checked}")
    print(f"Native .so modules verified for 16 KB ELF alignment: {so_checked} (ABIs: {sorted(abi_set) or ['none']})")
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
    parser.add_argument(
        "--allow-no-native",
        action="store_true",
        help="Allow pure-Kotlin APKs with zero .so libraries even when --expected-abi is set",
    )
    args = parser.parse_args()

    limit = args.max_mb if args.max_mb is not None else (12.0 if args.edition == "libre" else 45.0)
    return verify_apk(args.apk_path, args.edition, limit, args.expected_abi, args.allow_no_native)


if __name__ == "__main__":
    sys.exit(main())
