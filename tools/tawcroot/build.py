#!/usr/bin/env python3
"""从固定 commit 编译 16 KiB 页对齐的 arm64-v8a libtawcroot.so 到 app/src/main/jniLibs/arm64-v8a/。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

HERE = Path(__file__).resolve().parent
REPO_ROOT = HERE.parent.parent
ARM64_BASE = 0x2000000000

COMPILE_FLAGS = [
    "-target", "aarch64-linux-android29",
    "-O2", "-fno-strict-aliasing", "-fno-stack-protector",
    "-fvisibility=hidden", "-fno-exceptions",
    "-fno-asynchronous-unwind-tables", "-ffreestanding",
    "-mno-outline-atomics",
    "-Wall", "-Wextra", "-Werror", "-Wframe-larger-than=1024", "-Iinclude",
]
LINK_FLAGS = [
    "-target", "aarch64-linux-android29",
    "-fuse-ld=lld", "-static", "-nostdlib", "-nostartfiles",
    "-Wl,--build-id=none", "-Wl,-z,noexecstack", "-Wl,-z,relro",
    "-Wl,-z,max-page-size=16384", f"-Wl,--image-base={hex(ARM64_BASE)}",
    "-Wl,-soname,libtawcroot.so",
]
HOSTS = {"linux": "linux-x86_64", "darwin": "darwin-x86_64", "win32": "windows-x86_64"}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(1 << 16)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def ensure_archive(source: dict, cache_dir: Path, supplied: Path | None, offline: bool) -> Path:
    cache_dir.mkdir(parents=True, exist_ok=True)
    target = cache_dir / f"{source['commit']}.zip"
    expected = source["archiveSha256"]
    if supplied is None and target.is_file():
        if sha256_file(target) == expected:
            return target
        target.unlink(missing_ok=True)
    if supplied is None and offline:
        raise RuntimeError(f"离线模式缺少已校验缓存 {target}")
    pending = cache_dir / f"{source['commit']}.zip.part"
    try:
        stream = supplied.open("rb") if supplied is not None else urllib.request.urlopen(source["archiveUrl"], timeout=60)
        with stream, pending.open("wb") as out:
            shutil.copyfileobj(stream, out)
        actual = sha256_file(pending)
        if actual != expected:
            raise ValueError(f"tawc 源码归档 SHA-256 不一致: expected={expected}, actual={actual}")
        os.replace(pending, target)
    finally:
        pending.unlink(missing_ok=True)
    return target


def extract_tawcroot(archive: Path, source: dict, dst: Path) -> Path:
    prefix = source["archiveRoot"] + "/"
    with zipfile.ZipFile(archive) as zf:
        for member in zf.infolist():
            if member.is_dir() or not member.filename.startswith(prefix):
                continue
            rel = member.filename[len(prefix):]
            if rel != "LICENSE.MIT" and not rel.startswith(("tawcroot/src/", "tawcroot/include/")):
                continue
            out = dst / rel
            out.parent.mkdir(parents=True, exist_ok=True)
            with zf.open(member) as src_s, out.open("wb") as dst_s:
                shutil.copyfileobj(src_s, dst_s)
    return dst / "tawcroot"


def parse_unified_diff(text: str) -> list[tuple[str, list[tuple[list[str], list[str]]]]]:
    files = []
    cur_file = None
    hunks = []
    old_block: list[str] | None = None
    new_block: list[str] | None = None
    for line in text.splitlines():
        if line.startswith("+++ "):
            if old_block is not None and new_block is not None:
                hunks.append((old_block, new_block))
                old_block, new_block = None, None
            if cur_file is not None and hunks:
                files.append((cur_file, hunks))
            cur_file = line[4:].removeprefix("b/").strip()
            hunks = []
        elif line.startswith("@@ "):
            if old_block is not None and new_block is not None:
                hunks.append((old_block, new_block))
            old_block, new_block = [], []
        elif old_block is not None and new_block is not None:
            if line.startswith("-"):
                old_block.append(line[1:])
            elif line.startswith("+"):
                new_block.append(line[1:])
            elif line.startswith(" "):
                old_block.append(line[1:])
                new_block.append(line[1:])
    if old_block is not None and new_block is not None:
        hunks.append((old_block, new_block))
    if cur_file is not None and hunks:
        files.append((cur_file, hunks))
    return files


def apply_patches(extracted: Path, patches: list[str]) -> list[str]:
    applied = []
    for name in patches:
        patch_path = HERE / name
        raw = patch_path.read_text(encoding="utf-8")
        for rel_file, hunks in parse_unified_diff(raw):
            target = extracted / rel_file
            text = target.read_text(encoding="utf-8")
            for old_lines, new_lines in hunks:
                old_str = "\n".join(old_lines)
                new_str = "\n".join(new_lines)
                if text.count(old_str) != 1:
                    raise RuntimeError(f"补丁 {name} 在 {rel_file} 匹配次数 != 1")
                text = text.replace(old_str, new_str, 1)
            target.write_text(text, encoding="utf-8")
        applied.append(name)
    return applied


def find_ndk(explicit: str | None) -> Path:
    if explicit:
        return Path(explicit).resolve()
    env_ndk = os.environ.get("ANDROID_NDK_HOME") or os.environ.get("ANDROID_NDK_ROOT")
    if env_ndk:
        return Path(env_ndk).resolve()
    sdk_candidates = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        str(Path.home() / "AppData/Local/Android/Sdk"),
    ]
    props = REPO_ROOT / "local.properties"
    if props.is_file():
        for line in props.read_text(encoding="utf-8").splitlines():
            if line.startswith("sdk.dir="):
                raw = line[len("sdk.dir="):].replace("\\\\", "\\").replace("\\:", ":")
                sdk_candidates.insert(0, raw)
    for sdk in sdk_candidates:
        if not sdk:
            continue
        ndk_dir = Path(sdk) / "ndk"
        if ndk_dir.is_dir():
            versions = sorted([p for p in ndk_dir.iterdir() if p.is_dir()], reverse=True)
            if versions:
                return versions[0]
    raise FileNotFoundError("未找到 Android NDK，请设置 ANDROID_NDK_HOME 或在 SDK 中安装 NDK")


def find_tools(ndk: Path) -> tuple[Path, Path]:
    host = HOSTS.get(sys.platform)
    if host is None:
        raise RuntimeError(f"不支持的宿主机平台: {sys.platform}/{platform.machine()}")
    bin_dir = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    ext = ".exe" if sys.platform == "win32" else ""
    clang = bin_dir / f"clang{ext}"
    strip = bin_dir / f"llvm-strip{ext}"
    if not clang.is_file() or not strip.is_file():
        raise FileNotFoundError(f"NDK 工具缺失: {clang} / {strip}")
    return clang, strip


def audit_elf64_arm64_16k(path: Path) -> dict:
    data = path.read_bytes()
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise ValueError("不是 64 位小端 ELF")
    e_type, e_machine = struct.unpack_from("<HH", data, 16)
    e_entry, e_phoff, _, _, _, e_phentsize, e_phnum = struct.unpack_from("<QQQIHHH", data, 24)
    if e_type != 2 or e_machine != 183:
        raise ValueError(f"必须是 arm64 ET_EXEC，实际 type={e_type}, machine={e_machine}")
    if not (ARM64_BASE <= e_entry <= ARM64_BASE + 0x100000):
        raise ValueError(f"入口地址异常: {hex(e_entry)}")
    loads = 0
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type, _, p_offset, p_vaddr, _, _, _, p_align = struct.unpack_from("<IIQQQQQQ", data, off)
        if p_type == 3:
            raise ValueError("不允许包含 PT_INTERP")
        if p_type == 2:
            raise ValueError("静态二进制不应依赖 PT_DYNAMIC")
        if p_type == 1:
            loads += 1
            if p_align < 16384 or (p_align % 16384) != 0 or ((p_vaddr - p_offset) % 16384) != 0:
                raise ValueError(f"PT_LOAD 未满足 16 KiB 对齐: vaddr={hex(p_vaddr)}, off={hex(p_offset)}, align={p_align}")
    if loads == 0:
        raise ValueError("未找到 PT_LOAD 段")
    return {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "entry": hex(e_entry)}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ndk", help="NDK 目录")
    parser.add_argument("--archive", type=Path, help="本地 tawc zip")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--out", type=Path, default=REPO_ROOT / "app/src/main/jniLibs/arm64-v8a/libtawcroot.so")
    args = parser.parse_args()

    source = json.loads((HERE / "source.json").read_text(encoding="utf-8"))
    ndk = find_ndk(args.ndk)
    clang, strip = find_tools(ndk)
    cache_dir = HERE / ".cache"
    archive = ensure_archive(source, cache_dir, args.archive, args.offline)

    with tempfile.TemporaryDirectory(prefix="tawcroot-build-") as tmp:
        scratch = Path(tmp)
        src_root = extract_tawcroot(archive, source, scratch)
        applied = apply_patches(src_root, source["patches"])
        obj_dir = scratch / "obj"
        obj_dir.mkdir(parents=True, exist_ok=True)
        sources = source["cSources"] + ["src/arch/aarch64_stub.S", "src/arch/aarch64_loader_jump.S"]
        objs = []
        for idx, rel in enumerate(sources):
            obj = obj_dir / f"{idx}.o"
            cmd = [str(clang), *COMPILE_FLAGS, "-c", rel, "-o", str(obj)]
            res = subprocess.run(cmd, cwd=src_root, capture_output=True, text=True)
            if res.returncode != 0:
                print(res.stdout)
                print(res.stderr, file=sys.stderr)
                return res.returncode
            objs.append(str(obj))

        staged = scratch / "libtawcroot.so"
        link_cmd = [str(clang), *LINK_FLAGS, *objs, "-o", str(staged)]
        res = subprocess.run(link_cmd, cwd=src_root, capture_output=True, text=True)
        if res.returncode != 0:
            print(res.stdout)
            print(res.stderr, file=sys.stderr)
            return res.returncode

        subprocess.run([str(strip), str(staged)], check=True)
        audit = audit_elf64_arm64_16k(staged)
        args.out.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(staged, args.out)
        print(f"Built {args.out} (patches={applied}, bytes={audit['bytes']}, sha256={audit['sha256']}, entry={audit['entry']}, ndk={ndk.name})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
