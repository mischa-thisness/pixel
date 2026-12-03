#!/usr/bin/env python3
"""Cross-server MCP contract test.

Feeds the same JSON-RPC script to one of the three stdio MCP servers and compares a normalised view of
the answers with tests/contract/golden.json:

    python3 tests/contract/mcp_contract.py -- python3 mcp/pixel_mcp.py
    python3 tests/contract/mcp_contract.py -- macos/PixelApp/dist/Pixel.app/Contents/MacOS/Pixel mcp
    python  tests/contract/mcp_contract.py -- windows/PixelWin/publish_stage/PixelWin.exe --mcp

Every phase starts the server with its own temporary PIXEL_CONFIG_PATH, PIXEL_TRANSFER_DIR and
PIXEL_NO_PROXY=1 (so the stdio server never forwards to a running tray / menu-bar app), plus
PIXEL_SELFTEST_OFFLINE=1 for the Python server's network probes. The script only uses calls that need
no phone: discovery lists, guardrail and read-only-profile refusals, path validation and the sessions /
status shapes. Values that legitimately differ per platform (versions, paths, timestamps, codec
defaults) are reduced to their keys or types.

--update rewrites the golden file from the server given (do that with the Python server, then make the
other two match). Stdlib only, Python 3.9+.
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

GOLDEN = Path(__file__).with_name("golden.json")
TIMEOUT_S = 180

Projector = Callable[[Dict[str, Any]], Any]


def rpc(rid: int, method: str, params: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
    req: Dict[str, Any] = {"jsonrpc": "2.0", "id": rid, "method": method}
    if params is not None:
        req["params"] = params
    return req


def call(rid: int, tool: str, arguments: Dict[str, Any]) -> Dict[str, Any]:
    return rpc(rid, "tools/call", {"name": tool, "arguments": arguments})


# --- projections -----------------------------------------------------------------------------------

def _result(resp: Dict[str, Any]) -> Dict[str, Any]:
    if "result" not in resp:
        raise AssertionError(f"expected a result, got {json.dumps(resp)[:400]}")
    return resp["result"]


def p_initialize(resp: Dict[str, Any]) -> Any:
    r = _result(resp)
    return {
        "protocolVersion": r.get("protocolVersion"),
        "capabilities": r.get("capabilities"),
        "serverInfo.name": (r.get("serverInfo") or {}).get("name"),
        "has_instructions": bool(r.get("instructions")),
    }


def p_tools(resp: Dict[str, Any]) -> Any:
    out = []
    for t in _result(resp).get("tools", []):
        schema = t.get("inputSchema") or {}
        props = {}
        for pname, pdef in sorted((schema.get("properties") or {}).items()):
            ptype = pdef.get("type")
            props[pname] = {"type": sorted(ptype) if isinstance(ptype, list) else ptype}
            if "enum" in pdef:
                props[pname]["enum"] = list(pdef["enum"])
        ann = t.get("annotations") or {}
        out.append({
            "name": t.get("name"),
            "has_title": bool(t.get("title")),
            "has_description": bool(t.get("description")),
            "schema_type": schema.get("type"),
            "required": sorted(schema.get("required") or []),
            "properties": props,
            "annotations": {k: ann.get(k) for k in ("readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint")},
        })
    return sorted(out, key=lambda t: t["name"])


def p_resources(resp: Dict[str, Any]) -> Any:
    return sorted(({"uri": r.get("uri"), "mimeType": r.get("mimeType")} for r in _result(resp).get("resources", [])),
                  key=lambda r: r["uri"])


def p_prompts(resp: Dict[str, Any]) -> Any:
    return sorted(({"name": p.get("name"), "arguments": sorted(a.get("name") for a in p.get("arguments") or [])}
                   for p in _result(resp).get("prompts", [])), key=lambda p: p["name"])


def p_ping(resp: Dict[str, Any]) -> Any:
    return _result(resp)


def p_rpc_error(resp: Dict[str, Any]) -> Any:
    return {"error.code": (resp.get("error") or {}).get("code")}


def p_rpc_error_message(resp: Dict[str, Any]) -> Any:
    err = resp.get("error") or {}
    return {"error.code": err.get("code"), "error.message": err.get("message")}


def p_tool_error(resp: Dict[str, Any]) -> Any:
    r = _result(resp)
    sc = r.get("structuredContent") or {}
    return {"isError": r.get("isError"), "ok": sc.get("ok"), "error": str(sc.get("error", "")).split(":")[0]}


def _type(v: Any) -> str:
    return {bool: "boolean", int: "number", float: "number", str: "string", type(None): "null",
            list: "array", dict: "object"}.get(type(v), type(v).__name__)


def _sessions_view(sc: Dict[str, Any]) -> Any:
    return {
        "keys": sorted(sc),
        "active_mirror": sc.get("active_mirror"),
        "video_codec": _type(sc.get("video_codec")),
        "mirror_includes_audio": _type(sc.get("mirror_includes_audio")),
        "beam_audio": {k: _type(v) for k, v in sorted((sc.get("beam_audio") or {}).items())},
    }


def p_sessions_tool(resp: Dict[str, Any]) -> Any:
    r = _result(resp)
    return {"isError": r.get("isError"), "sessions": _sessions_view(r.get("structuredContent") or {})}


def _resource_json(resp: Dict[str, Any]) -> Dict[str, Any]:
    contents = _result(resp).get("contents") or [{}]
    return json.loads(contents[0].get("text") or "{}")


def p_sessions_resource(resp: Dict[str, Any]) -> Any:
    return _sessions_view(_resource_json(resp))


def p_status_resource(resp: Dict[str, Any]) -> Any:
    st = _resource_json(resp)
    sessions = dict(st.get("sessions") or {})
    return {
        "keys": sorted(st),
        "sessions": _sessions_view(sessions),
        "desk_presence": {k: _type(v) for k, v in sorted((st.get("desk_presence") or {}).items())},
        "agent_guardrails": sorted(st.get("agent_guardrails") or {}),
    }


def p_devices_resource(resp: Dict[str, Any]) -> Any:
    # No phone in CI: the lists are empty and preferred is null or a serial, so only keys and list types count.
    dv = _resource_json(resp)
    return {
        "keys": sorted(dv),
        "ok": dv.get("ok"),
        "devices": _type(dv.get("devices")),
        "stale_offline": _type(dv.get("stale_offline")),
    }


def p_config_set(resp: Dict[str, Any]) -> Any:
    r = _result(resp)
    sc = r.get("structuredContent") or {}
    return {
        "isError": r.get("isError"),
        "ok": sc.get("ok"),
        "applied": sorted(sc.get("applied") or {}),
        "rejected": sorted(sc.get("rejected") or []),
        "has_hint": bool(sc.get("hint")),
    }


# --- the script ------------------------------------------------------------------------------------

Step = Tuple[str, Dict[str, Any], Optional[Projector]]

READ_ONLY_PHASE: List[Step] = [
    ("initialize", rpc(1, "initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                         "clientInfo": {"name": "contract-test", "version": "1"}}), p_initialize),
    ("notifications/initialized", {"jsonrpc": "2.0", "method": "notifications/initialized"}, None),
    ("ping", rpc(2, "ping"), p_ping),
    ("tools/list", rpc(3, "tools/list"), p_tools),
    ("resources/list", rpc(4, "resources/list"), p_resources),
    ("prompts/list", rpc(5, "prompts/list"), p_prompts),
    ("unknown method", rpc(6, "no/such/method"), p_rpc_error),
    ("unknown tool", call(7, "pixel_no_such_tool", {}), p_tool_error),
    ("pixel_input tap (read_only profile)", call(8, "pixel_input", {"action": "tap", "x": 1, "y": 1}), p_tool_error),
    ("pixel_config set (read_only profile)", call(9, "pixel_config", {"action": "set", "updates": {"tasker_port": 1822}}), p_tool_error),
    ("pixel_files list outside /sdcard", call(10, "pixel_files", {"action": "list", "remote_path": "/etc"}), p_tool_error),
    ("pixel_sessions status", call(11, "pixel_sessions", {"action": "status"}), p_sessions_tool),
    ("resources/read pixel://sessions", rpc(12, "resources/read", {"uri": "pixel://sessions"}), p_sessions_resource),
    ("resources/read pixel://status", rpc(13, "resources/read", {"uri": "pixel://status"}), p_status_resource),
    ("resources/read pixel://devices", rpc(14, "resources/read", {"uri": "pixel://devices"}), p_devices_resource),
]

FULL_PROFILE_PHASE: List[Step] = [
    ("initialize", rpc(1, "initialize", {"protocolVersion": "2025-11-25", "capabilities": {}}), p_initialize),
    ("pixel_input tap (agent_allow_input=false)", call(2, "pixel_input", {"action": "tap", "x": 1, "y": 1}), p_tool_error),
    ("pixel_files list (agent_allow_file_transfer=false)", call(3, "pixel_files", {"action": "list"}), p_tool_error),
    ("pixel_sessions start webcam (camera off by default)", call(4, "pixel_sessions", {"action": "start", "session": "webcam"}), p_tool_error),
    ("pixel_mesh_command set_host (user-only)", call(5, "pixel_mesh_command", {"action": "set_host", "alias": "peer", "url": "https://peer.example:8443"}), p_tool_error),
    ("pixel_config set guardrail key", call(6, "pixel_config", {"action": "set", "updates": {"agent_allow_input": True}}), p_config_set),
    ("pixel_config set token and transfer_dir (user-only)",
     call(7, "pixel_config", {"action": "set", "updates": {"agent_remote_token": "x" * 40, "transfer_dir": "/tmp"}}), p_config_set),
    ("pixel_sessions unknown action", call(8, "pixel_sessions", {"action": "restart"}), p_tool_error),
    ("pixel_sessions unknown session", call(9, "pixel_sessions", {"action": "start", "session": "mirorr"}), p_tool_error),
]

# SECURITY.md "Master Kill Switch": the stdio servers refuse tools and resources when they run standalone.
KILL_SWITCH_PHASE: List[Step] = [
    ("initialize", rpc(1, "initialize", {"protocolVersion": "2025-06-18", "capabilities": {}}), p_initialize),
    ("pixel_status (agent_mcp_enabled=false)", call(2, "pixel_status", {"refresh": False}), p_tool_error),
    ("pixel_config set agent_mcp_enabled (agent_mcp_enabled=false)", call(3, "pixel_config", {"action": "set", "updates": {"agent_mcp_enabled": True}}), p_tool_error),
    ("resources/read pixel://config (agent_mcp_enabled=false)", rpc(4, "resources/read", {"uri": "pixel://config"}), p_rpc_error_message),
]

# SECURITY.md "Fail Closed on a Broken Config File": an unparsable file disables the agent API.
INVALID_CONFIG_PHASE: List[Step] = [
    ("initialize", rpc(1, "initialize", {"protocolVersion": "2025-06-18", "capabilities": {}}), p_initialize),
    ("pixel_status (invalid config file)", call(2, "pixel_status", {"refresh": False}), p_tool_error),
    ("resources/read pixel://status (invalid config file)", rpc(3, "resources/read", {"uri": "pixel://status"}), p_rpc_error_message),
]

# A phase config is the JSON object written to the config file, or (str) the raw file text.
PHASES: List[Tuple[str, Any, List[Step]]] = [
    ("read_only_default", {}, READ_ONLY_PHASE),
    ("full_profile_guardrails", {"agent_tool_profile": "full", "agent_allow_input": False, "agent_allow_file_transfer": False}, FULL_PROFILE_PHASE),
    ("kill_switch", {"agent_mcp_enabled": False, "agent_tool_profile": "full"}, KILL_SWITCH_PHASE),
    ("invalid_config_file", "{ this is not json", INVALID_CONFIG_PHASE),
]


def run_phase(cmd: List[str], config: Any, steps: List[Step]) -> Dict[str, Any]:
    tmp = tempfile.mkdtemp(prefix="pixel-contract-")
    try:
        cfg_path = Path(tmp) / "config.json"
        cfg_path.write_text(config if isinstance(config, str) else json.dumps(config), encoding="utf-8")
        transfer = Path(tmp) / "transfers"
        transfer.mkdir()
        env = dict(os.environ)
        env.update({
            "PIXEL_CONFIG_PATH": str(cfg_path),
            "PIXEL_TRANSFER_DIR": str(transfer),
            "PIXEL_NO_PROXY": "1",
            "PIXEL_SELFTEST_OFFLINE": "1",
            "PIXEL_MESH_ENV": str(Path(tmp) / "mesh.env"),
        })
        env.pop("PIXEL_MCP_URL", None)
        in_path, out_path, err_path = (Path(tmp) / n for n in ("stdin.jsonl", "stdout.jsonl", "stderr.txt"))
        in_path.write_bytes("".join(json.dumps(req) + "\n" for _, req, _ in steps).encode("utf-8"))
        # Files, not pipes: an adb server the server may start inherits its handles and would keep a pipe
        # open long after the server exited. Only the server process itself is awaited.
        with open(in_path, "rb") as fin, open(out_path, "wb") as fout, open(err_path, "wb") as ferr:
            proc = subprocess.Popen(cmd, stdin=fin, stdout=fout, stderr=ferr, env=env)
            try:
                returncode = proc.wait(timeout=TIMEOUT_S)
            except subprocess.TimeoutExpired:
                proc.kill()
                raise AssertionError(f"server did not exit within {TIMEOUT_S} s after stdin closed")
        stdout = out_path.read_bytes().decode("utf-8", errors="replace")
        stderr = err_path.read_bytes().decode("utf-8", errors="replace")
    finally:
        # A lingering adb server can still hold the redirected files open on Windows.
        shutil.rmtree(tmp, ignore_errors=True)

    by_id: Dict[Any, Dict[str, Any]] = {}
    for line in stdout.splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except ValueError:
            raise AssertionError(f"server wrote a non-JSON line to stdout: {line[:200]!r}")
        if "id" not in msg:
            raise AssertionError(f"server sent a message without id: {line[:200]}")
        if msg["id"] in by_id:
            raise AssertionError(f"two responses for id {msg['id']}")
        by_id[msg["id"]] = msg

    out: Dict[str, Any] = {}
    expected_ids = set()
    for label, req, projector in steps:
        if projector is None:
            continue
        expected_ids.add(req["id"])
        resp = by_id.get(req["id"])
        if resp is None:
            raise AssertionError(f"no response for {label!r} (id {req['id']}); exit={returncode}; stderr tail:\n{stderr[-2000:]}")
        out[label] = projector(resp)
    extra = set(by_id) - expected_ids
    if extra:
        raise AssertionError(f"unexpected responses (a notification must not be answered): ids {sorted(extra, key=str)}")
    return out


def diff(expected: Any, actual: Any, path: str = "") -> List[str]:
    if isinstance(expected, dict) and isinstance(actual, dict):
        lines: List[str] = []
        for k in sorted(set(expected) | set(actual), key=str):
            if k not in actual:
                lines.append(f"{path}/{k}: missing (expected {json.dumps(expected[k])[:300]})")
            elif k not in expected:
                lines.append(f"{path}/{k}: unexpected {json.dumps(actual[k])[:300]}")
            else:
                lines += diff(expected[k], actual[k], f"{path}/{k}")
        return lines
    if isinstance(expected, list) and isinstance(actual, list) and len(expected) == len(actual):
        lines = []
        for i, (e, a) in enumerate(zip(expected, actual)):
            name = e.get("name") if isinstance(e, dict) and "name" in e else i
            lines += diff(e, a, f"{path}[{name}]")
        return lines
    if expected != actual:
        return [f"{path}: expected {json.dumps(expected)[:300]}, got {json.dumps(actual)[:300]}"]
    return []


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--update", action="store_true", help="rewrite golden.json from this server")
    ap.add_argument("cmd", nargs=argparse.REMAINDER, help="-- <server command>")
    a = ap.parse_args()
    cmd = a.cmd[1:] if a.cmd[:1] == ["--"] else a.cmd
    if not cmd:
        ap.error("give the server command after --")
    if Path(cmd[0]).is_file():
        cmd = [str(Path(cmd[0]).resolve())] + cmd[1:]

    actual = {name: run_phase(cmd, cfg, steps) for name, cfg, steps in PHASES}
    if a.update:
        GOLDEN.write_text(json.dumps(actual, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        print(f"wrote {GOLDEN}")
        return 0

    expected = json.loads(GOLDEN.read_text(encoding="utf-8"))
    problems = diff(expected, actual)
    if problems:
        print(f"MCP contract mismatch for: {' '.join(cmd)}", file=sys.stderr)
        for p in problems:
            print("  " + p, file=sys.stderr)
        return 1
    checks = sum(len(v) for v in actual.values())
    print(f"MCP contract OK ({checks} checks across {len(actual)} phases): {' '.join(cmd)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
