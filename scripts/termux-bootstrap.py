#!/usr/bin/env python3
"""Build a relocated Termux bootstrap tar.gz for ai.opencode.local.

Input: the bootstrap zip shipped inside the official termux-app APK
(lib/arm64-v8a/libtermux-bootstrap.so). Output tar entries are rooted at
the prefix (bin/, lib/, ...), ready to extract into files/usr.

Relocation work, beyond plain text replacement:
- ELF RUNPATH points at the old prefix lib dir (no $ORIGIN): rewritten with
  patchelf to <new-prefix>/lib when patchelf is available.
- The 1146 symlinks live in SYMLINKS.txt, not as zip entries: turned into
  real tar symlinks, absolute old-prefix targets made relative.
- A generated etc/apt/opencode.conf (via APT_CONFIG) points apt/dpkg at the
  new prefix (Dir::*, --admindir, --instdir).
- A symlink bridge data/data/com.termux/files/usr -> prefix root covers
  .deb payloads whose paths are rooted at the old prefix absolute path.
"""
import argparse
import contextlib
import gzip
import hashlib
import io
import json
import posixpath
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from pathlib import Path

OLD = "/data/data/com.termux/files/usr"
OLD_B = OLD.encode()
OLD_DATADIR_B = OLD_B + b"/etc/dpkg"


def is_text(data: bytes) -> bool:
    if b"\x00" in data[:8192]:
        return False
    try:
        data.decode("utf-8")
        return True
    except UnicodeDecodeError:
        return False


def file_mode(zinfo_mode: int, executable_hint: bool) -> int:
    perm = zinfo_mode & 0o7777
    if perm:
        return 0o755 if perm & 0o100 else 0o644
    return 0o755 if executable_hint else 0o644


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bootstrap-zip", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--prefix", default="/data/data/ai.opencode.local/files/usr")
    ap.add_argument("--version", default="v0.118.3")
    ap.add_argument("--patchelf", default="")
    ap.add_argument("--require-patchelf", action="store_true")
    ap.add_argument("--format", choices=("tar.gz", "tar"), default="tar.gz")
    args = ap.parse_args()

    new_b = args.prefix.encode()
    stats = {"text_files": 0, "text_replacements": 0, "elf_total": 0, "elf_patched": 0,
             "elf_patch_failed": [], "elf_skipped_no_patchelf": 0, "datadir_patched": 0,
             "symlinks": 0, "symlinks_converted_abs": 0, "symlinks_dropped_abs": 0}

    entries = []  # (name, kind, mode, data_or_target)
    seen = set()

    def add(name, kind, mode, payload):
        if name in seen:
            return
        seen.add(name)
        entries.append((name, kind, mode, payload))

    with zipfile.ZipFile(args.bootstrap_zip) as zf:
        links = []
        if "SYMLINKS.txt" in zf.namelist():
            raw = zf.read("SYMLINKS.txt").decode("utf-8", "replace")
            for line in raw.splitlines():
                if "←" not in line:
                    continue
                target, link = (p.strip() for p in line.split("←", 1))
                link = link[2:] if link.startswith("./") else link
                if link:
                    links.append((target, link))

        with tempfile.TemporaryDirectory() as td:
            tmp_elf = Path(td) / "elf.bin"
            for info in zf.infolist():
                name = info.filename
                if name.endswith("/"):
                    add(name.rstrip("/"), "dir", 0o755, b"")
                    continue
                if name == "SYMLINKS.txt":
                    add(name, "file", 0o644, zf.read(name).replace(OLD_B, new_b))
                    continue
                data = zf.read(name)
                zmode = (info.external_attr >> 16) & 0xFFFF
                if data[:4] == b"\x7fELF":
                    stats["elf_total"] += 1
                    if args.patchelf:
                        tmp_elf.write_bytes(data)
                        tmp_elf.chmod(0o755)
                        r = subprocess.run(
                            [args.patchelf, "--set-rpath", f"{args.prefix}/lib", str(tmp_elf)],
                            capture_output=True, text=True,
                        )
                        if r.returncode == 0:
                            data = tmp_elf.read_bytes()
                            stats["elf_patched"] += 1
                        else:
                            stats["elf_patch_failed"].append(name)
                    else:
                        stats["elf_skipped_no_patchelf"] += 1
                    if OLD_DATADIR_B in data and len(new_b) <= len(OLD_DATADIR_B):
                        patched = data.replace(OLD_DATADIR_B, new_b + b"\x00" * (len(OLD_DATADIR_B) - len(new_b)))
                        if patched != data:
                            data = patched
                            stats["datadir_patched"] += 1
                elif is_text(data) and OLD_B in data:
                    n = data.count(OLD_B)
                    data = data.replace(OLD_B, new_b)
                    stats["text_files"] += 1
                    stats["text_replacements"] += n
                add(name, "file", file_mode(zmode, False), data)

        for target, link in links:
            if link in seen:
                continue
            if target.startswith(OLD + "/"):
                rel = target[len(OLD) + 1:]
                target = posixpath.relpath(rel, posixpath.dirname(link) or ".")
                stats["symlinks_converted_abs"] += 1
            elif target.startswith("/"):
                stats["symlinks_dropped_abs"] += 1
                continue
            add(link, "symlink", 0o777, target)
            stats["symlinks"] += 1

    apt_conf = f"""Dir::Etc "{args.prefix}/etc/apt";
Dir::State "{args.prefix}/var/lib/apt";
Dir::State::lists "{args.prefix}/var/lib/apt/lists";
Dir::State::status "{args.prefix}/var/lib/dpkg/status";
Dir::Cache "{args.prefix}/var/cache/apt";
Dir::Log "{args.prefix}/var/log/apt";
Dir::Bin::dpkg "{args.prefix}/bin/dpkg";
Dir::Bin::apt-key "{args.prefix}/bin/apt-key";
Acquire::https::CaInfo "{args.prefix}/etc/tls/cert.pem";
Dir::Bin::methods "{args.prefix}/lib/apt/methods";
Dir::Bin::solvers "{args.prefix}/lib/apt/solvers";
Dir::Etc::trusted "{args.prefix}/etc/apt/trusted.gpg.d";
Dir::Etc::trustedparts "{args.prefix}/etc/apt/trusted.gpg.d";
DPkg::Options {{ "--admindir={args.prefix}/var/lib/dpkg"; "--instdir={args.prefix}"; }};
"""
    add("etc/apt/opencode.conf", "file", 0o644, apt_conf.encode())
    su_shim = f"""#!{args.prefix}/bin/sh
unset LD_LIBRARY_PATH LD_PRELOAD
for su_bin in /data/adb/ksu/bin/su /data/adb/magisk/su /data/adb/ap/bin/su /debug_ramdisk/su /sbin/su /system/sbin/su /system/bin/su /system/xbin/su /su/bin/su /magisk/.core/bin/su; do
  if [ -x "$su_bin" ]; then
    exec "$su_bin" "$@"
  fi
done
echo "su: root not available; grant root to ai.opencode.local in KernelSU/Magisk first" >&2
exit 1
"""
    entries[:] = [e for e in entries if e[0] != "bin/su"]
    seen.discard("bin/su")
    add("bin/su", "file", 0o755, su_shim.encode())
    add(".bootstrap-version", "file", 0o644, f"{args.version}\n".encode())
    for d in ("data", "data/data", "data/data/com.termux", "data/data/com.termux/files", "dpkg.cfg.d"):
        add(d, "dir", 0o755, b"")
    add("data/data/com.termux/files/usr", "symlink", 0o777, "../../../../")

    if stats["elf_patch_failed"] and args.require_patchelf:
        print("patchelf failed on:", stats["elf_patch_failed"][:10], file=sys.stderr)
        raise SystemExit(1)
    if not args.patchelf and args.require_patchelf:
        print("patchelf required but not provided", file=sys.stderr)
        raise SystemExit(1)

    entries.sort(key=lambda e: e[0])
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "wb") as raw_fh:
        fh_cm = (
            gzip.GzipFile(filename="", mode="wb", compresslevel=6, mtime=0, fileobj=raw_fh)
            if args.format == "tar.gz"
            else contextlib.nullcontext(raw_fh)
        )
        with fh_cm as fh:
            with tarfile.open(fileobj=fh, mode="w") as tf:
                for name, kind, mode, payload in entries:
                    ti = tarfile.TarInfo(name)
                    ti.mtime = 0
                    ti.uid = ti.gid = 0
                    ti.uname = ti.gname = ""
                    ti.mode = mode
                    if kind == "dir":
                        ti.type = tarfile.DIRTYPE
                        tf.addfile(ti)
                    elif kind == "symlink":
                        ti.type = tarfile.SYMTYPE
                        ti.linkname = payload
                        tf.addfile(ti)
                    else:
                        ti.size = len(payload)
                        tf.addfile(ti, io.BytesIO(payload))

    digest = hashlib.sha256(out.read_bytes()).hexdigest()
    stats["entries"] = len(entries)
    stats["out_bytes"] = out.stat().st_size
    stats["out_sha256"] = digest
    print(json.dumps(stats, indent=1, ensure_ascii=False))
    print(f"out: {out} ({out.stat().st_size} bytes) sha256={digest}")


if __name__ == "__main__":
    main()
