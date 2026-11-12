#!/usr/bin/env python3
"""The system container's image (dsh-go fork), kept out of upstream's runtime/lib/rtbuild.py.

  system_image.py image --abi ABI --base ROOTFS.tar.xz [--deb DEB ...] --image-info JSON
                        [--launcher libdshns.so] --out OUT --report REPORT --manifest MANIFEST
  system_image.py status-base --keyring UBUNTU_BASE.tar.gz --status ROOTFS.tar.xz --out OUT.tar.gz

Called by runtime/container/build-system.sh. It borrows rtbuild's .deb and tar member helpers;
entries and the archive writer are its own (they keep owners), so upstream can change how it
writes the runtime's archives without touching this image.
"""
import argparse
import hashlib
import io
import json
import os
import posixpath
import subprocess
import sys
import tarfile
import gzip

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), os.pardir, "lib"))
import rtbuild as rt  # noqa: E402

# Owners and set-id bits the app cannot restore when it unpacks the image as its own uid:
# dshns applies this list as the container's root on the first boot.
SYSTEM_OWNERSHIP = "var/lib/dsh-go/ownership.tsv"
SYSTEM_HOSTNAME = "dsh-go"
# Shipped empty, as Ubuntu's own container images do: `apt-get update` fetches the index.
SYSTEM_APT_LISTS = "var/lib/apt/lists/"
# The app writes resolv.conf into the PRoot rootfs (atomically, so a file bind would go stale);
# dshns binds that rootfs's /etc here, read-only.
SYSTEM_PROOT_ETC = "/run/dsh-go/proot-etc"
# Units with nothing to do in the container: the host owns the network, sysfs and /proc/sys.
SYSTEM_MASKED_UNITS = (
    "systemd-resolved.service",  # resolv.conf follows the app's
    "systemd-networkd.service", "systemd-networkd.socket", "systemd-networkd-wait-online.service",
    "sys-kernel-config.mount", "sys-kernel-debug.mount", "sys-kernel-tracing.mount",
    "sys-fs-fuse-connections.mount",
    "systemd-sysctl.service",
    "proc-sys-fs-binfmt_misc.automount", "proc-sys-fs-binfmt_misc.mount", "systemd-binfmt.service",
    "motd-news.timer",
)


class Entry:
    """One member of the image: a dir, a regular file (data) or a symlink, with its owner."""
    __slots__ = ("kind", "mode", "data", "link", "origin", "uid", "gid")

    def __init__(self, kind, mode, data=None, link=None, origin="", uid=0, gid=0):
        self.kind, self.mode, self.data, self.link, self.origin = kind, mode, data, link, origin
        self.uid, self.gid = uid, gid


def register_deb(entries, deb, report):
    """Unpacks one .deb into entries (members keep their owners) and registers it in the dpkg
    database the entries hold. Maintainer scripts are installed, never run."""
    ctl_tar, data_tar = rt.read_deb(deb)
    with tarfile.open(fileobj=io.BytesIO(ctl_tar), mode="r:") as t:
        ctl = {rt.norm_member(m.name): t.extractfile(m).read() for m in t if m.isreg()}
    fields = ctl["control"].decode()
    pkg = fields.split("\n", 1)[0].split(": ", 1)[1].strip()
    listed = ["/."]
    with tarfile.open(fileobj=io.BytesIO(data_tar), mode="r:") as t:
        for m in t:
            p = rt.norm_member(m.name)
            if not p:
                continue
            if m.isdir():
                entries.setdefault(p, Entry("dir", m.mode, origin="deb", uid=m.uid, gid=m.gid))
            elif m.isreg():
                entries[p] = Entry("file", m.mode, data=t.extractfile(m).read(), origin="deb", uid=m.uid, gid=m.gid)
            elif m.issym():
                entries[p] = Entry("symlink", 0o777, link=m.linkname, origin="deb", uid=m.uid, gid=m.gid)
            elif m.islnk():  # hard link -> independent copy (target precedes it in the tar)
                src = entries.get(rt.norm_member(m.linkname))
                if src is None or src.kind != "file":
                    raise SystemExit("hard link %s -> %s without target in %s" % (m.name, m.linkname, deb))
                entries[p] = Entry("file", m.mode, data=src.data, origin="deb", uid=m.uid, gid=m.gid)
                report["convertedHardlinks"].append("%s -> %s" % (p, rt.norm_member(m.linkname)))
            else:
                raise SystemExit("unsupported member %s in %s" % (m.name, deb))
            listed.append("/" + p)
    meta = dict(l.split(": ", 1) for l in fields.splitlines() if ": " in l and not l.startswith(" "))
    qualified = pkg + (":" + meta["Architecture"] if meta.get("Multi-Arch") == "same" else "")
    info = "var/lib/dpkg/info/%s." % qualified
    entries[info + "list"] = Entry("file", 0o644, data=("\n".join(listed) + "\n").encode(), origin="deb")
    if "md5sums" in ctl:
        keep = set(x[1:] for x in listed)
        lines = [l for l in ctl["md5sums"].decode().splitlines() if l.split("  ", 1)[-1] in keep]
        entries[info + "md5sums"] = Entry("file", 0o644, data=("\n".join(lines) + "\n").encode(), origin="deb")
    conffiles = [c.strip() for c in ctl.get("conffiles", b"").decode().splitlines() if c.strip()]
    conf_lines = []
    for c in conffiles:
        e = entries.get(c.lstrip("/"))
        if e is not None and e.kind == "file":
            conf_lines.append(" %s %s" % (c, hashlib.md5(e.data).hexdigest()))
    scripts = sorted(k for k in ctl if k in ("preinst", "postinst", "prerm", "postrm", "triggers"))
    status = entries["var/lib/dpkg/status"]
    stanzas = [x for x in status.data.decode().split("\n\n") if x.strip()]
    stanzas = [x for x in stanzas if not x.startswith("Package: %s\n" % pkg)]
    head, rest = fields.rstrip("\n").split("\n", 1)
    stanza = head + "\nStatus: install ok installed\n" + rest
    if conf_lines:
        stanza += "\nConffiles:\n" + "\n".join(conf_lines)
    stanzas.append(stanza)
    status.data = ("\n\n".join(stanzas) + "\n").encode()
    for k in scripts:
        entries[info + k] = Entry("file", 0o755 if k != "triggers" else 0o644, data=ctl[k], origin="deb")
    report.setdefault("extraDebs", []).append({"package": pkg, "deb": os.path.basename(deb),
                                                "files": len(listed) - 1,
                                                "maintainerScriptsNotRun": scripts})


def normalize_tree(entries, report):
    """Adds implicit parent directories, refuses members under a symlink or a non-directory,
    and makes every symlink relative, refusing one that escapes the root (as rtbuild does for
    the runtime)."""
    for p in list(entries):
        parent = posixpath.dirname(p)
        while parent and parent not in entries:
            entries[parent] = Entry("dir", 0o755, origin="implicit")
            parent = posixpath.dirname(parent)
    symlinks = {p for p, e in entries.items() if e.kind == "symlink"}
    for p in entries:
        anc = posixpath.dirname(p)
        while anc:
            if anc in symlinks:
                raise SystemExit("member %s lies under symlink %s" % (p, anc))
            if entries[anc].kind != "dir":
                raise SystemExit("member %s lies under non-directory %s" % (p, anc))
            anc = posixpath.dirname(anc)
    for p in symlinks:
        e = entries[p]
        target = e.link
        here = posixpath.dirname(p)
        if target.startswith("/"):
            resolved = posixpath.normpath(target.lstrip("/")) if target.strip("/") else "."
            report["relativizedSymlinks"] += 1
        else:
            stack = here.split("/") if here else []
            for part in target.split("/"):
                if part in ("", "."):
                    continue
                if part == "..":
                    if stack:
                        stack.pop()
                else:
                    stack.append(part)
            resolved = "/".join(stack) or "."
        rel = posixpath.relpath(resolved, here or ".")
        if rel != target:
            e.link = rel
        if posixpath.normpath(posixpath.join(here, e.link)).startswith(".."):
            raise SystemExit("symlink escapes root: %s -> %s" % (p, e.link))


def write_archive(entries, out, args):
    """GNU tar of the entries in path order, owners kept, compressed; returns its statistics."""
    out_tmp = out + ".tmp"
    if args.compress == "xz":
        with open(out_tmp, "wb") as compressed:
            comp = subprocess.Popen(["xz", "-T%d" % args.threads, "-%s" % args.xz_preset, "-c"],
                                    stdin=subprocess.PIPE, stdout=compressed)
        sink = comp.stdin
    else:
        comp = None
        raw = open(out_tmp, "wb")
        sink = gzip.GzipFile(filename="", mode="wb", fileobj=raw, compresslevel=args.gzip_level, mtime=0)
    hw = rt.HashingWriter(sink)
    counts = {"dir": 0, "file": 0, "symlink": 0}
    file_bytes = 0
    with tarfile.open(fileobj=hw, mode="w|", format=tarfile.GNU_FORMAT) as tar:
        for p in sorted(entries, key=lambda p: p.split("/")):
            e = entries[p]
            ti = tarfile.TarInfo(p)
            ti.uid, ti.gid = e.uid, e.gid
            ti.uname = "root" if ti.uid == 0 else ""
            ti.gname = "root" if ti.gid == 0 else ""
            ti.mtime = args.epoch
            ti.mode = e.mode
            counts[e.kind] += 1
            if e.kind == "dir":
                ti.type = tarfile.DIRTYPE
                tar.addfile(ti)
            elif e.kind == "symlink":
                ti.type = tarfile.SYMTYPE
                ti.linkname = e.link
                tar.addfile(ti)
            else:
                ti.size = len(e.data)
                file_bytes += len(e.data)
                tar.addfile(ti, io.BytesIO(e.data))
    if comp is not None:
        comp.stdin.close()
        if comp.wait() != 0:
            raise SystemExit("xz failed")
    else:
        sink.close()
        raw.close()
    os.replace(out_tmp, out)
    with open(out, "rb") as f:
        archive_sha = hashlib.sha256(f.read()).hexdigest()
    return {
        "archive": os.path.basename(out),
        "archiveBytes": os.path.getsize(out),
        "archiveSha256": archive_sha,
        "tarBytes": hw.n,
        "tarSha256": hw.h.hexdigest(),
        "uncompressedBytes": file_bytes,
        "counts": counts,
    }


def system_overlay_entries(info):
    """Files dsh-go adds to the system image."""
    E = {}

    def f(path, text, mode=0o644):
        E[path] = Entry("file", mode, data=text.encode(), origin="overlay")

    f("etc/hostname", SYSTEM_HOSTNAME + "\n")
    E["etc/resolv.conf"] = Entry("symlink", 0o777, link=SYSTEM_PROOT_ETC + "/resolv.conf", origin="overlay")
    for unit in SYSTEM_MASKED_UNITS:
        E["etc/systemd/system/" + unit] = Entry("symlink", 0o777, link="/dev/null", origin="overlay")
    f("etc/profile.d/dsh-app.sh",
      "# dsh-app defaults for login shells, as in the PRoot runtime.\n"
      "export DSH_HOME=\"${DSH_HOME:-/root/.dsh}\"\n"
      "export pnpm_config_registry=\"${pnpm_config_registry:-%s}\"\n" % rt.NPMMIRROR)
    f("etc/pip.conf",
      "# dsh-app: PyPI mirror for users in China (change or delete to use pypi.org).\n"
      "[global]\nindex-url = https://pypi.tuna.tsinghua.edu.cn/simple\n"
      "disable-pip-version-check = true\n")
    f("var/lib/dsh-go/image.json", json.dumps(info, indent=2, sort_keys=True) + "\n")
    return E


def cmd_image(args):
    entries = {}
    report = {"abi": args.abi, "dropped": {}, "droppedSamples": {}, "convertedHardlinks": [],
              "relativizedSymlinks": 0, "xattrsNotKept": []}

    def drop(reason, path, size):
        report["dropped"][reason] = report["dropped"].get(reason, 0) + size
        samples = report["droppedSamples"].setdefault(reason, [])
        if len(samples) < 12:
            samples.append(path)

    # 1. The prebuilt image, owners and modes as published
    hardlinks = []
    with tarfile.open(args.base, "r:*") as t:
        for m in t:
            p = rt.norm_member(m.name)
            if not p:
                continue
            if any(k.startswith("SCHILY.xattr.") for k in m.pax_headers):
                report["xattrsNotKept"].append(p)
            kw = dict(origin="image", uid=m.uid, gid=m.gid)
            if m.isdir():
                entries[p] = Entry("dir", m.mode, **kw)
            elif m.isreg() and p.startswith(SYSTEM_APT_LISTS):
                # The image build's apt index is stale by the time anyone installs, and the app
                # unpacks with fresh mtimes: apt's If-Modified-Since then gets "not modified"
                # and keeps the stale index, whose versions the archive has deleted (404).
                drop("apt-lists", p, m.size)
            elif m.isreg():
                entries[p] = Entry("file", m.mode, data=t.extractfile(m).read(), **kw)
            elif m.issym():
                entries[p] = Entry("symlink", 0o777, link=m.linkname, **kw)
            elif m.islnk():
                hardlinks.append((p, rt.norm_member(m.linkname), m))
            else:
                drop("device-or-fifo", p, 0)
    for p, target, m in hardlinks:  # hard links become independent copies
        src = entries.get(target)
        if src is None or src.kind != "file":
            raise SystemExit("hard link %s -> %s has no regular-file target" % (p, target))
        entries[p] = Entry("file", m.mode, data=src.data, origin="image", uid=m.uid, gid=m.gid)
        report["convertedHardlinks"].append("%s -> %s" % (p, target))
    if entries.get("usr/lib/systemd/systemd") is None:
        raise SystemExit("no systemd in " + args.base)

    # 2. Extra packages, registered in the image's dpkg database (maintainer scripts not run)
    for deb in args.deb or []:
        register_deb(entries, deb, report)

    # 3. Overlay
    info = json.loads(args.image_info)
    hosts = entries.get("etc/hosts")
    if hosts is not None and hosts.kind == "file":
        hosts.data = hosts.data.replace(b"LXC_NAME", SYSTEM_HOSTNAME.encode())
    for p, e in system_overlay_entries(info).items():
        entries[p] = e
    normalize_tree(entries, report)

    # 4. Owners and set-id bits move to the ownership list: the app unpacks as its own uid
    rows = []
    for p in sorted(entries, key=lambda p: p.split("/")):
        e = entries[p]
        if e.uid or e.gid or (e.kind != "symlink" and e.mode & 0o6000):
            if "\n" in p:
                raise SystemExit("ownership list cannot hold " + repr(p))
            rows.append("%d %d %o %s" % (e.uid, e.gid, e.mode & 0o7777, p))
        if e.kind != "symlink":
            e.mode &= ~0o6000
    entries[SYSTEM_OWNERSHIP] = Entry("file", 0o644, data=("\n".join(rows) + "\n").encode(), origin="overlay")

    stats = write_archive(entries, args.out, args)
    report.update(stats)
    report["ownershipEntries"] = len(rows)
    report["droppedBytes"] = sum(report["dropped"].values())
    with open(args.report, "w") as f:
        json.dump(report, f, indent=2, sort_keys=True)
        f.write("\n")
    manifest = dict(info)
    manifest.update({
        "schema": 1,
        "abi": args.abi,
        "image": stats["archive"],
        "imageFormat": "tar.xz" if stats["archive"].endswith(".xz") else "tar.gz",
        "imageSha256": stats["archiveSha256"],
        "imageBytes": stats["archiveBytes"],
        "tarBytes": stats["tarBytes"],
        "tarSha256": stats["tarSha256"],
        "uncompressedBytes": stats["uncompressedBytes"],
        "entries": stats["counts"],
        "ownership": "/" + SYSTEM_OWNERSHIP,
        "ownershipEntries": len(rows),
        "archiveNotes": "GNU tar; names relative (no ./); only dirs, regular files and symlinks; hard links "
                        "converted to copies; every symlink relative and inside the root; set-id bits cleared, "
                        "owners and full modes of non-root or set-id entries listed in the ownership file",
        "extraDebs": [{"package": d["package"], "deb": d["deb"]} for d in report.get("extraDebs", [])],
        "maskedUnits": list(SYSTEM_MASKED_UNITS),
    })
    if args.launcher:
        with open(args.launcher, "rb") as f:
            data = f.read()
        manifest["launcher"] = {"jniLib": os.path.basename(args.launcher),
                                "sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data)}
    with open(args.manifest, "w") as f:
        json.dump(manifest, f, indent=2, sort_keys=True)
        f.write("\n")
    print("system image %s: %d files, %d dirs, %d symlinks, %d ownership rows, %.1f MiB unpacked, %.1f MiB archive" % (
        args.out, stats["counts"]["file"], stats["counts"]["dir"], stats["counts"]["symlink"], len(rows),
        stats["uncompressedBytes"] / 2**20, stats["archiveBytes"] / 2**20))


def cmd_status_base(args):
    """A small tar.gz standing in for a base tarball in rtbuild's resolve-debs (and the archive
    keyring step before it): Ubuntu Base's archive keyring, the image's dpkg status."""
    wanted = {"usr/share/keyrings/ubuntu-archive-keyring.gpg": args.keyring, "var/lib/dpkg/status": args.status}
    found = {}
    for path, tarball in wanted.items():
        with tarfile.open(tarball, "r:*") as t:
            for m in t:
                if rt.norm_member(m.name) == path:
                    found[path] = t.extractfile(m).read()
                    break
            else:
                raise SystemExit("no %s in %s" % (path, tarball))
    with tarfile.open(args.out, "w:gz") as t:
        for path, data in found.items():
            ti = tarfile.TarInfo(path)
            ti.size = len(data)
            t.addfile(ti, io.BytesIO(data))


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("image")
    p.add_argument("--abi", required=True, choices=sorted(rt.ABI))
    p.add_argument("--base", required=True, help="prebuilt image rootfs tarball (linuxcontainers.org)")
    p.add_argument("--deb", action="append", help="extra .deb to unpack and register (no maintainer scripts)")
    p.add_argument("--image-info", required=True, help="JSON: version and provenance, kept in the image and manifest")
    p.add_argument("--launcher", help="the dshns jniLib, hashed into the manifest")
    p.add_argument("--out", required=True)
    p.add_argument("--report", required=True)
    p.add_argument("--manifest", required=True)
    p.add_argument("--compress", choices=("xz", "gz"), default="xz")
    p.add_argument("--xz-preset", default="6")
    p.add_argument("--gzip-level", type=int, default=9)
    p.add_argument("--threads", type=int, default=0)
    p.add_argument("--epoch", type=int, default=1767225600)
    p.set_defaults(fn=cmd_image)
    p = sub.add_parser("status-base")
    p.add_argument("--keyring", required=True, help="Ubuntu Base tarball (its archive keyring)")
    p.add_argument("--status", required=True, help="the image's rootfs tarball (its dpkg status)")
    p.add_argument("--out", required=True)
    p.set_defaults(fn=cmd_status_base)
    args = ap.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
