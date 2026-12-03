#!/usr/bin/env python3
"""Release helpers for .github/workflows/release.yml (stdlib only).

  python3 packaging/release.py check-version 1.5.0   # tag version == app, PixelWin and MCP server versions
  python3 packaging/release.py sha256sums dist        # write dist/SHA256SUMS (sha256sum -c format)
  python3 packaging/release.py --self-test
"""
import argparse
import hashlib
import plistlib
import re
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SEMVER_RX = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+$")


def source_versions(root: Path = ROOT) -> dict:
    """The version each shipped component declares in its own source."""
    out = {}
    csproj = (root / "windows/PixelWin/PixelWin.csproj").read_text(encoding="utf-8")
    m = re.search(r"<Version>([^<]+)</Version>", csproj)
    out["windows/PixelWin/PixelWin.csproj <Version>"] = m.group(1).strip() if m else None
    with open(root / "macos/PixelApp/Info.plist", "rb") as f:
        out["macos/PixelApp/Info.plist CFBundleShortVersionString"] = plistlib.load(f).get("CFBundleShortVersionString")
    mcp = (root / "mcp/pixel_mcp.py").read_text(encoding="utf-8")
    m = re.search(r'^SERVER_VERSION\s*=\s*"([^"]+)"', mcp, re.M)
    out["mcp/pixel_mcp.py SERVER_VERSION"] = m.group(1) if m else None
    return out


def check_version(version: str, root: Path = ROOT) -> list:
    """Problems that stop a release of `version` (empty when it may be released)."""
    if not SEMVER_RX.match(version):
        return [f"{version!r} is not MAJOR.MINOR.PATCH"]
    return [f"{where} is {found!r}, the tag says {version!r}"
            for where, found in source_versions(root).items() if found != version]


def write_sha256sums(dist: Path) -> Path:
    lines = []
    for p in sorted(dist.iterdir()):
        if p.is_file() and p.name != "SHA256SUMS":
            lines.append(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n")
    if not lines:
        raise SystemExit(f"no release files in {dist}")
    out = dist / "SHA256SUMS"
    out.write_text("".join(lines), encoding="utf-8", newline="\n")
    return out


def self_test() -> int:
    current = source_versions()
    versions = set(current.values())
    assert len(versions) == 1 and None not in versions, f"source versions disagree: {current}"
    v = versions.pop()
    assert check_version(v) == [], check_version(v)
    assert check_version("v" + v), "a leading v must be rejected"
    major, minor, patch = v.split(".")
    assert len(check_version(f"{major}.{minor}.{int(patch) + 1}")) == 3
    with tempfile.TemporaryDirectory() as td:
        d = Path(td)
        (d / "a.zip").write_bytes(b"abc")
        (d / "b.exe").write_bytes(b"")
        (d / "SHA256SUMS").write_text("stale\n", encoding="utf-8")
        text = write_sha256sums(d).read_text(encoding="utf-8")
        assert text == ("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad  a.zip\n"
                        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  b.exe\n"), text
    print(f"release.py self-test passed (version {v})")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--self-test", action="store_true")
    sub = ap.add_subparsers(dest="cmd")
    cv = sub.add_parser("check-version", help="fail unless every component declares this version")
    cv.add_argument("version")
    ss = sub.add_parser("sha256sums", help="write SHA256SUMS for the files in a directory")
    ss.add_argument("dist", type=Path)
    args = ap.parse_args()

    if args.self_test:
        return self_test()
    if args.cmd == "check-version":
        problems = check_version(args.version)
        for p in problems:
            print(f"version mismatch: {p}", file=sys.stderr)
        if not problems:
            print(f"all components declare {args.version}")
        return 1 if problems else 0
    if args.cmd == "sha256sums":
        print(write_sha256sums(args.dist).read_text(encoding="utf-8"), end="")
        return 0
    ap.print_help()
    return 2


if __name__ == "__main__":
    sys.exit(main())
