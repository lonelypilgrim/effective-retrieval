"""Offline agent lookup over CLI or newline-delimited MCP stdio."""
import argparse
import json
import math
import os
from pathlib import Path
import sys

from callers import Callers, TOOL as CALLERS_TOOL
from guidance import GUIDE
from recovery import recover
from compact import bounded_file
from project import MANIFEST, Choice, ProjectStatus, TOOL as PROJECT_TOOL, changed, select
from usages import Usages, TOOL as USAGES_TOOL
from lookup_service import Backend, Lookup, MODES, SCHEMA, FILE_MATCH, encode, error

TOOL = dict(name="er_lookup", description=(
    "Locate code by file, symbol, literal text or description in this project. "
    "Use mode to override auto. Description results are leads. "
    "Returns JSON with mode, scope, status, rows, truncation, diagnostics and next action."),
    inputSchema=SCHEMA)
MAX_FRAME = 65536


def failure(code, message, identifier=None):
    return dict(jsonrpc="2.0", id=identifier, error=dict(code=code, message=message))


class Session:
    def __init__(self, engine, guide=False, selection=None):
        self.selection = selection or select(engine.root)
        self.guide = guide
        self.engine = engine
        self.tools = [TOOL, CALLERS_TOOL, USAGES_TOOL, PROJECT_TOOL]
        self.services = {PROJECT_TOOL["name"]:ProjectStatus(self.selection, engine.backend),
                         TOOL["name"]:engine, CALLERS_TOOL["name"]:Callers(engine.root, engine.backend),
                         USAGES_TOOL["name"]:Usages(engine.root, engine.backend)}
        self.state = "new"
        self.snapshots = {}
        self.services["find_callers"].snapshots = self.snapshots
        self.services["find_usages"].callers.snapshots = self.snapshots
        self.stamp = None

    def discard(self):
        self.snapshots.clear()
        self.engine.backend.stop()
        self.stamp = None

    def dispatch(self,name,args):
        return recover(name,args,self._dispatch(name,args))

    def _dispatch(self,name,args):
        if not self.selection.valid():
            self.discard()
            return changed()
        before = bounded_file(self.selection.root, MANIFEST, 16384)
        if self.stamp is not None and self.stamp != before:
            self.discard()
        data = self.services[name].call(args)
        if not self.selection.valid():
            self.discard()
            return changed()
        if before != bounded_file(self.selection.root, MANIFEST, 16384):
            self.discard()
            return error("publication_changed","Index changed during retrieval. Repeat the request.")
        if (not before or len(before)>16384 or data["status"]=="error"
                or data.get("freshness") in ("UNKNOWN","STALE","MISSING")
                or data.get("graph") not in (None,"disabled","verified","ambiguous","no_target","no_verified_sites")):
            self.discard()
        else:
            self.stamp = before
        return data

    def batch(self,msg):
        if (not isinstance(msg,dict) or msg.keys()-{"name","arguments"}
                or not isinstance(msg.get("name"),str) or msg["name"] not in self.services
                or not isinstance(msg.get("arguments",{}),dict)):
            return error("invalid_request","Supply a companion tool name and named arguments.")
        return self.dispatch(msg["name"],msg.get("arguments",{}))

    def request(self, msg):
        if (not isinstance(msg, dict) or msg.get("jsonrpc") != "2.0"
                or not isinstance(msg.get("method"), str)):
            return failure(-32600, "Invalid request")
        method, params = msg["method"], msg.get("params", {})
        if "id" not in msg:
            if method == "notifications/initialized" and self.state == "starting":
                self.state = "ready"
            return None
        key = msg["id"]
        if type(key) not in (str, int):
            return failure(-32600, "Invalid request ID")
        if not isinstance(params, dict):
            return failure(-32602, "Expected named arguments", key)
        if method == "initialize" and self.state == "new":
            if not isinstance(params.get("protocolVersion"), str):
                return failure(-32602, "Supply protocolVersion", key)
            result = dict(protocolVersion="2024-11-05", capabilities={"tools": {}},
                          serverInfo={"name": "er-agent", "version": "1"})
            if self.guide:
                result["instructions"] = GUIDE
            self.state = "starting"
        elif method == "ping":
            result = {}
        elif self.state != "ready":
            return failure(-32002, "Initialize the session first", key)
        elif method == "tools/list":
            result = {"tools": self.tools}
        elif method == "tools/call":
            name = params.get("name")
            if not isinstance(name,str) or name not in self.services:
                return failure(-32602, "Unknown tool", key)
            data = self.dispatch(name,params.get("arguments",{}))
            result = dict(content=[dict(type="text", text=encode(data))], isError=data["status"] == "error")
        else:
            return failure(-32601, "Unknown method", key)
        return dict(jsonrpc="2.0", id=key, result=result)


def distinct(pairs):
    result = dict(pairs)
    if len(pairs) != len(result):
        raise ValueError("duplicate field")
    return result


def reject_constant(text):
    raise ValueError("non-finite number")


def finite(raw):
    value = float(raw)
    if not math.isfinite(value):
        raise ValueError("non-finite number")
    return value


def serve(engine, source, sink, guide=False, selection=None, batch=False):
    session = Session(engine, guide, selection)
    while line := source.readline(MAX_FRAME + 1):
        if len(line) > MAX_FRAME:
            while line and not line.endswith(b"\n"):
                line = source.readline(MAX_FRAME + 1)
            reply = (error("frame_limit","Limit each line to 65536 bytes.") if batch else
                     failure(-32600, "Request exceeds 64 KiB"))
        else:
            try:
                msg = json.loads(line.decode("utf-8"), object_pairs_hook=distinct, parse_constant=reject_constant, parse_float=finite)
                reply = session.batch(msg) if batch else session.request(msg)
            except (ValueError, RecursionError):
                reply = error("invalid_json","Supply one JSON object per line.") if batch else failure(-32700, "Invalid JSON")
        if reply is not None:
            sink.write((encode(reply) if batch else json.dumps(reply, separators=(",", ":"))).encode() + b"\n")
            sink.flush()


class Once(argparse.Action):
    def __call__(self, parser, namespace, values, option_string=None):
        if getattr(namespace, self.dest) is not None:
            parser.error(f"Supply {option_string} only once.")
        setattr(namespace, self.dest, values)


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--root", action=Once, help="Override environment and ancestor detection")
    parser.add_argument("--project", action="store_true", help="Show selected project and publication freshness")
    parser.add_argument("--jar", action=Once, type=Path, required=True)
    parser.add_argument("--fast-start", action="store_true", help="Use a small initial Java heap and tier 1 compilation")
    parser.add_argument("--batch", action="store_true", help="Run companion requests from JSON lines on stdin")
    parser.add_argument("--mcp", action="store_true", help="Serve companion tools over stdio")
    parser.add_argument("--agent-guide", action="store_true",
                        help="With --mcp, suggest first actions and source checks during initialization")
    parser.add_argument("--mode", action=Once, choices=MODES)
    parser.add_argument("--file-match", action=Once, choices=FILE_MATCH, dest="fileMatch")
    parser.add_argument("--file-cursor", action=Once, dest="fileCursor")
    parser.add_argument("--limit", action=Once, type=int)
    parser.add_argument("--max-bytes", action=Once, dest="maxBytes", type=int)
    parser.add_argument("--min-score", action=Once, dest="minScore", type=float)
    parser.add_argument("--usages", action=Once, metavar="NAME",
                        help="Verified calls followed by working-tree Java name matches")
    parser.add_argument("--text-only", action="store_true", default=None, dest="textOnly")
    parser.add_argument("--callers", action=Once, metavar="NAME", dest="name",
                        help="Find direct static Java callers of this method")
    for key in ("owner", "signature", "path", "scope", "cursor"):
        parser.add_argument("--" + key, action=Once)
    parser.add_argument("--line", action=Once, type=int)
    parser.add_argument("query", nargs="?")
    args = vars(parser.parse_args(argv))
    root, jar, mcp = args.pop("root"), args.pop("jar"), args.pop("mcp")
    batch, fast = args.pop("batch"), args.pop("fast_start")
    if batch and mcp:
        parser.error("Choose --batch or --mcp.")
    project = args.pop("project")
    guide = args.pop("agent_guide")
    if guide and not mcp:
        parser.error("--agent-guide requires --mcp")
    request = {key: value for key, value in args.items() if value is not None}
    callers = "name" in request
    usages = "usages" in request
    if usages:
        if callers:
            parser.error("Choose one search operation.")
        request["name"] = request.pop("usages")
    tool = USAGES_TOOL if usages else CALLERS_TOOL if callers else TOOL
    fields = tool["inputSchema"]["properties"]
    if project and (mcp or batch or request):
        parser.error("Use --project by itself with --jar and optional --root.")
    if (((mcp or batch) and request) or (not project and not batch and not mcp and not callers and not usages and "query" not in request)
            or request.keys() - fields.keys()):
        parser.error("Choose one of --batch, --mcp, --usages NAME, --callers NAME or a lookup query with its own arguments.")
    try:
        selection = select(root, os.environ.get("EFFECTIVE_RETRIEVAL_ROOT"))
    except Choice as exc:
        print(encode(exc.detail),file=sys.stderr if mcp else sys.stdout)
        return 2
    backend = None
    try:
        backend = Backend(jar=str(jar.resolve()), heap="2g",fast_start=fast)
        operation = Usages if usages else Callers if callers else Lookup
        engine = ProjectStatus(selection,backend) if project else operation(selection.root,backend)
        if mcp or batch:
            serve(engine, sys.stdin.buffer, sys.stdout.buffer, guide, selection, batch)
            return 0
        result = engine.call(request) if selection.valid() else changed()
        result = recover(PROJECT_TOOL["name"] if project else tool["name"],request,result)
        print(encode(result))
        return 2 if result["status"] == "error" else 0
    finally:
        selection.close()
        if backend is not None:
            backend.stop()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
