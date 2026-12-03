#!/usr/bin/env python3
"""Release helpers for .github/workflows/release.yml (stdlib only).

  python3 packaging/release.py check-version 1.5.0   # tag version == app, PixelWin and MCP server versions
  python3 packaging/release.py sha256sums dist        # write dist/SHA256SUMS (sha256sum -c format)
  python3 packaging/release.py manifests --version 1.5.0 --repo owner/pixel --dist dist
                                                      # Homebrew cask + winget manifests for the assets in dist
  python3 packaging/release.py --self-test
"""
import argparse
import hashlib
import plistlib
import re
import string
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SEMVER_RX = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+$")
REPO_RX = re.compile(r"^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$")


def mac_asset(version: str) -> str:
    return f"Pixel-{version}-macos-universal.zip"


def win_asset(version: str) -> str:
    return f"PixelWin-{version}-win-x64.exe"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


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
            lines.append(f"{sha256_file(p)}  {p.name}\n")
    if not lines:
        raise SystemExit(f"no release files in {dist}")
    out = dist / "SHA256SUMS"
    out.write_text("".join(lines), encoding="utf-8", newline="\n")
    return out


def render_manifests(version: str, repo: str, dist: Path, out: Path, winget_id: str = "") -> list:
    """Render the Homebrew cask and winget manifests for the release assets in `dist` into `out`."""
    if not SEMVER_RX.match(version):
        raise SystemExit(f"{version!r} is not MAJOR.MINOR.PATCH")
    if not REPO_RX.match(repo):
        raise SystemExit(f"{repo!r} is not OWNER/NAME")
    owner = repo.split("/", 1)[0]
    winget_id = winget_id or f"{owner}.PixelWin"
    values = {
        "version": version,
        "repo": repo,
        "publisher": owner,
        "winget_id": winget_id,
        "mac_sha256": sha256_file(dist / mac_asset(version)),
        # winget documents InstallerSha256 in upper case.
        "win_sha256": sha256_file(dist / win_asset(version)).upper(),
    }
    tmpl = ROOT / "packaging"
    jobs = [
        (tmpl / "homebrew/pixel.rb.tmpl", "pixel.rb"),
        (tmpl / "winget/version.yaml.tmpl", f"{winget_id}.yaml"),
        (tmpl / "winget/locale.en-US.yaml.tmpl", f"{winget_id}.locale.en-US.yaml"),
        (tmpl / "winget/installer.yaml.tmpl", f"{winget_id}.installer.yaml"),
    ]
    out.mkdir(parents=True, exist_ok=True)
    written = []
    for src, name in jobs:
        text = string.Template(src.read_text(encoding="utf-8")).substitute(values)
        (out / name).write_text(text, encoding="utf-8", newline="\n")
        written.append(out / name)
    return written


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
    with tempfile.TemporaryDirectory() as td:
        d = Path(td)
        (d / mac_asset(v)).write_bytes(b"abc")
        (d / win_asset(v)).write_bytes(b"")
        files = {p.name: p.read_text(encoding="utf-8") for p in render_manifests(v, "example/pixel", d, d / "m")}
        assert set(files) == {"pixel.rb", "example.PixelWin.yaml", "example.PixelWin.locale.en-US.yaml",
                              "example.PixelWin.installer.yaml"}, sorted(files)
        cask = files["pixel.rb"]
        assert f'version "{v}"' in cask
        assert 'sha256 "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"' in cask
        assert "https://github.com/example/pixel/releases/download/v#{version}/Pixel-#{version}-macos-universal.zip" in cask
        inst = files["example.PixelWin.installer.yaml"]
        assert "InstallerSha256: E3B0C44298FC1C149AFBF4C8996FB92427AE41E4649B934CA495991B7852B855" in inst
        assert f"InstallerUrl: https://github.com/example/pixel/releases/download/v{v}/{win_asset(v)}" in inst
        for name, text in files.items():
            assert "${" not in text, f"unrendered placeholder in {name}"
            if name.endswith(".yaml"):
                assert "PackageIdentifier: example.PixelWin\n" in text and f"PackageVersion: {v}\n" in text, name
                assert "\t" not in text, f"tab in {name}"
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
    mf = sub.add_parser("manifests", help="render the Homebrew cask and winget manifests")
    mf.add_argument("--version", required=True)
    mf.add_argument("--repo", required=True, help="OWNER/NAME of the GitHub repository")
    mf.add_argument("--dist", type=Path, required=True, help="directory with the release assets")
    mf.add_argument("--out", type=Path, help="output directory (default: --dist)")
    mf.add_argument("--winget-id", default="", help="winget PackageIdentifier (default: OWNER.PixelWin)")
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
    if args.cmd == "manifests":
        for path in render_manifests(args.version, args.repo, args.dist, args.out or args.dist, args.winget_id):
            print(f"wrote {path}")
        return 0
    ap.print_help()
    return 2


if __name__ == "__main__":
    sys.exit(main())
