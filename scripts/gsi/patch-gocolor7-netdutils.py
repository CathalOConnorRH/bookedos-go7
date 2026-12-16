#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
import argparse
import hashlib
import re
import struct
import subprocess
import sys
import zipfile
from pathlib import Path

parser = argparse.ArgumentParser(description="Replace two Armv8.1 atomics in the Color 7 tethering APEX")
for argument in ("source", "work", "signing", "avbtool", "sdk_tools", "llvm"):
    parser.add_argument(argument, type=Path)
parser.add_argument("--e2fsprogs", type=Path, default=Path("/usr/sbin"))
parser.add_argument("--crypto-dir", type=Path, help="directory with the pinned Armv8-A tethering libcrypto and libssl")
parser.add_argument("--stage-aligned", action="store_true", help="pad the signed APEX to a sector boundary for ADB staging")
args = parser.parse_args()
source, work, signing = args.source, args.work, args.signing
debugfs = args.e2fsprogs / "debugfs"
objdump = args.llvm / "llvm-objdump"
avbtool, sdk_tools, llvm = args.avbtool, args.sdk_tools, args.llvm
work.mkdir(parents=True, exist_ok=True)

def run(*args):
    return subprocess.check_output(args, text=True, stderr=subprocess.PIPE)

def avb(*args):
    return run(sys.executable, avbtool, *args)

def elf_offset(data, address):
    phoff = struct.unpack_from("<Q", data, 32)[0]
    entry_size, count = struct.unpack_from("<HH", data, 54)
    for index in range(count):
        kind, flags, offset, virtual, _, size = struct.unpack_from(
            "<IIQQQQ", data, phoff + index * entry_size
        )
        if kind == 1 and flags & 1 and virtual <= address <= virtual + size - 4:
            return offset + address - virtual
    raise ValueError(f"{address:#x} is outside executable ELF segments")

with zipfile.ZipFile(source) as archive:
    entries = {item.filename: archive.read(item) for item in archive.infolist()
               if not item.filename.startswith("META-INF/")}
payload = work / "apex_payload.img"
payload.write_bytes(entries["apex_payload.img"])
info = avb("info_image", "--image", payload)
salt = re.search(r"(?m)^\s+Salt:\s+([0-9a-f]+)$", info)[1]
avb("erase_footer", "--image", payload)
assert "Block size:               4096" in run(debugfs, "-R", "stats", payload)

def branch(source, target):
    delta = target - source
    assert delta % 4 == 0 and -(1 << 27) <= delta < (1 << 27)
    return struct.pack("<I", 0x14000000 | ((delta // 4) & 0x3ffffff))

for name, digest in (
    ("libnetdutils.so", "60bb3ee0e4e5bc8af3464abdbb8c8d4eea61a14836cac0f849cb409d7efa9478"),
):
    inside = f"/lib64/{name}"
    original_lib = work / name
    run(debugfs, "-R", f'dump {inside} "{original_lib}"', payload)
    binary = original_lib.read_bytes()
    assert hashlib.sha256(binary).hexdigest() == digest
    phoff = struct.unpack_from("<Q", binary, 32)[0]
    entry_size, count = struct.unpack_from("<HH", binary, 54)
    headers = [phoff + n * entry_size for n in range(count)]
    loads = [(header, struct.unpack_from("<IIQQQQQ", binary, header)) for header in headers
             if struct.unpack_from("<I", binary, header)[0] == 1]
    header, (_, flags, file_start, virtual_start, _, size, mem_size) = next(
        entry for entry in loads if entry[1][1] == 5
    )
    assert flags == 5 and size == mem_size
    patch_text = (
        (0x14d70, 0xc8e8fe60, """
        stp x16, x17, [sp, #-16]!
    1:  ldaxr x16, [x19]
        eor x17, x16, x8
        cbnz x17, 2f
        stlxr w17, x0, [x19]
        cbnz w17, 1b
        b 3f
    2:  clrex
    3:  mov x8, x16
        ldp x16, x17, [sp], #16
        nop
        """),
        (0x14dc4, 0xf8e18000, """
        stp x16, x17, [sp, #-16]!
    1:  ldaxr x16, [x0]
        stlxr w17, x1, [x0]
        cbnz w17, 1b
        mov x0, x16
        ldp x16, x17, [sp], #16
        nop
        """),
    )
    patched = bytearray(binary)
    delta = []
    audit = []
    code_size = 0
    for site, instruction, code_text in patch_text:
        site_offset = elf_offset(binary, site)
        assert struct.unpack_from("<I", binary, site_offset)[0] == instruction
        assembly = work / f"{site:x}.s"
        obj = work / f"{site:x}.o"
        stub = work / f"{site:x}.bin"
        assembly.write_text(".text\n" + code_text)
        run(llvm / "llvm-mc", "-triple=aarch64", "-mattr=+v8a", "-filetype=obj", assembly, "-o", obj)
        run(llvm / "llvm-objcopy", "-O", "binary", "--only-section=.text", obj, stub)
        code = stub.read_bytes()
        stub_offset = file_start + size + code_size
        stub_address = virtual_start + size + code_size
        assert stub_offset % 4 == 0
        assert stub_offset + len(code) <= min(entry[1][2] for entry in loads if entry[1][2] > file_start)
        assert stub_address + len(code) <= (virtual_start + size + 4095) & ~4095
        assert binary[stub_offset:stub_offset + len(code)] == bytes(len(code))
        jump = branch(site, stub_address)
        body = code[:-4] + branch(stub_address + len(code) - 4, site + 4)
        delta.extend(((site_offset, jump), (stub_offset, body)))
        patched[site_offset:site_offset+4] = jump
        patched[stub_offset:stub_offset+len(code)] = body
        code_size += len(code)
        audit.append(f"Site {site:#x} branches to {stub_address:#x} and returns to {site+4:#x}\n"
                     + run(objdump, "-d", obj))
    struct.pack_into("<QQ", patched, header + 32, size + code_size, size + code_size)
    delta.append((header + 32, patched[header + 32:header + 48]))
    with payload.open("r+b") as image:
        for pos, data in delta:
            block, within = divmod(pos, 4096)
            assert within + len(data) <= 4096
            physical_block = int(run(debugfs, "-R", f"bmap {inside} {block}", payload).strip())
            assert physical_block > 0
            physical = physical_block * 4096 + within
            image.seek(physical)
            assert image.read(len(data)) == binary[pos:pos + len(data)]
            image.seek(physical)
            image.write(data)
    patched_lib = work / f"patched-{name}"
    run(debugfs, "-R", f'dump {inside} "{patched_lib}"', payload)
    assert patched_lib.read_bytes() == patched
    (work / f"{name}.disassembly.txt").write_text("\n".join(audit))
    disassembly = run(objdump, "-d", patched_lib)
    assert not re.search(r"\b(casal|swpal)\s", disassembly)
    print(f"{name}: verified CASAL and SWPAL replacements")

def elf_interface(path):
    report = run(llvm / "llvm-readelf", "-d", "--dyn-syms", "-W", path)
    dependencies = set(re.findall(r"\(NEEDED\).*\[([^\]]+)\]", report))
    exports, imports = set(), set()
    for line in report.splitlines():
        fields = line.split()
        if len(fields) >= 8 and fields[0].endswith(":") and fields[0][:-1].isdigit():
            (imports if fields[6] == "UND" else exports).add(fields[7])
    return dependencies, exports, imports


if args.crypto_dir is not None:
    atomic = re.compile(r"(?m)^\s*([0-9a-f]+):\s+[0-9a-f]+\s+"
                        r"(?:cas|swp|ldadd|ldclr|ldset|ldeor|ldsmax|ldsmin|ldumax|ldumin|ldapr|"
                        r"stadd|stclr|stset|steor|stsmax|stsmin|stumax|stumin)[a-z]*\s")
    for library, digest, sites, added_imports in (
        ("libcrypto.so", "4498d017a4a0d22b0e8d81765ae3897489695a0d2f8f5795a76606b060017c4b",
         (0x137f80, 0x179bf0, 0x19b980, 0x19ffc0), {"__system_property_get@LIBC"}),
        ("libssl.so", "55ca664d007ab195edcd794af4f4567647801eda0eaa501eaab511a7c72fdb27",
         (0x43700, 0x43ab0, 0x6a790, 0x6a7d0), set()),
    ):
        source_lib = args.crypto_dir / library
        binary = source_lib.read_bytes()
        if hashlib.sha256(binary).hexdigest() != digest:
            raise ValueError(f"{library} is not the pinned Armv8-A build")
        if tuple(int(match[1], 16) for match in atomic.finditer(run(objdump, "-d", source_lib))) != sites:
            raise ValueError(f"unexpected atomic instructions in {library}")
        patched = bytearray(binary)
        for site in sites:
            offset = elf_offset(binary, site)
            # Clang emitted a capability check, the LSE fast path, then its Armv8-A fallback.
            if binary[offset - 4:offset] != bytes.fromhex("70000034") or \
                    binary[offset + 4:offset + 8] != bytes.fromhex("c0035fd6"):
                raise ValueError(f"unexpected outlined atomic at {library}:{site:#x}")
            fallback = run(objdump, "-d", f"--start-address={site+8:#x}", f"--stop-address={site+32:#x}", source_lib)
            if not re.search(r"\bld(?:a)?xr\b", fallback) or "stlxr" not in fallback:
                raise ValueError(f"missing exclusive load/store fallback at {library}:{site:#x}")
            patched[offset:offset+4] = branch(site, site + 8)

        inside = f"/lib64/{library}"
        previous = work / f"previous-{library}"
        updated = work / f"patched-{library}"
        run(debugfs, "-R", f'dump {inside} "{previous}"', payload)
        updated.write_bytes(patched)
        old_dependencies, old_exports, old_imports = elf_interface(previous)
        dependencies, exports, imports = elf_interface(updated)
        if dependencies != old_dependencies or exports != old_exports or imports - old_imports != added_imports:
            raise ValueError(f"unexpected ABI changes in {library}")
        if atomic.search(run(objdump, "-d", updated)):
            raise ValueError(f"{library} still contains audited LSE or RCpc operations")

        label = work / "crypto-selinux.label"
        label.write_bytes(b"u:object_r:system_lib_file:s0\0")
        commands = work / "crypto-debugfs.commands"
        commands.write_text(
            f'rm {inside}\nwrite "{updated}" {inside}\n'
            f'set_inode_field {inside} mode 0100644\n'
            f'set_inode_field {inside} uid 1000\n'
            f'set_inode_field {inside} gid 1000\n'
            f'ea_set -f "{label}" {inside} security.selinux\n'
        )
        run(debugfs, "-w", "-f", commands, payload)
        readback = work / f"readback-{library}"
        run(debugfs, "-R", f'dump {inside} "{readback}"', payload)
        if readback.read_bytes() != patched or "u:object_r:system_lib_file:s0" not in run(
            debugfs, "-R", f"ea_list {inside}", payload
        ):
            raise ValueError(f"{library} payload readback failed")
        print(f"{library}: verified Armv8-A fallback branches, ABI, and payload readback")

run(args.e2fsprogs / "e2fsck", "-fn", payload)
key = signing / "test-key.pem"
cert = signing / "test-cert.pem"
public = work / "apex_pubkey"
avb("add_hashtree_footer", "--image", payload, "--algorithm", "SHA256_RSA4096",
    "--key", key, "--hash_algorithm", "sha256", "--salt", salt, "--do_not_generate_fec")
avb("verify_image", "--image", payload, "--key", key)
avb("extract_public_key", "--key", key, "--output", public)
assert entries["apex_pubkey"] == public.read_bytes()
entries["apex_payload.img"] = payload.read_bytes()
entries["apex_pubkey"] = public.read_bytes()
unsigned = work / "unsigned.apex"
signed = work / "com.android.tethering.apex"
with zipfile.ZipFile(unsigned, "w") as archive:
    for name, data in entries.items():
        entry = zipfile.ZipInfo(name)
        entry.compress_type = zipfile.ZIP_STORED
        if name == "apex_payload.img":
            offset = archive.fp.tell() + 30 + len(name) + 4
            padding = -offset % 4096
            entry.extra = struct.pack("<HH", 0xd935, padding) + bytes(padding)
        archive.writestr(entry, data)
aligned = work / "aligned.apex"
run(sdk_tools / "zipalign", "-f", "4096", unsigned, aligned)
def sign():
    run(sdk_tools / "apksigner", "sign", "--alignment-preserved", "true", "--min-sdk-version", "30",
        "--v1-signing-enabled", "false", "--v4-signing-enabled", "false",
        "--key", signing / "test-key.pk8", "--cert", cert, "--out", signed, aligned)


sign()
if args.stage_aligned and signed.stat().st_size % 512:
    # Pad the ZIP comment before signing so apexd can map the full staged file.
    with zipfile.ZipFile(aligned, "a") as archive:
        archive.comment += bytes(-signed.stat().st_size % 512)
    sign()
    if signed.stat().st_size % 512:
        raise ValueError("the signed staged APEX does not end on a sector boundary")
run(sdk_tools / "apksigner", "verify", "--min-sdk-version", "30", signed)
run(sdk_tools / "zipalign", "-c", "4096", signed)
with zipfile.ZipFile(signed) as archive:
    assert archive.testzip() is None
    item = archive.getinfo("apex_payload.img")
    name_size, extra_size = struct.unpack_from("<HH", signed.read_bytes(), item.header_offset + 26)
    assert (item.header_offset + 30 + name_size + extra_size) % 4096 == 0
    assert archive.read(item) == entries["apex_payload.img"]
    assert archive.read("apex_pubkey") == entries["apex_pubkey"]
    assert archive.read("apex_manifest.pb") == entries["apex_manifest.pb"]
print(f"{hashlib.sha256(signed.read_bytes()).hexdigest()}  {signed}")
