"""Offline agent lookup over CLI or newline-delimited MCP stdio."""
import argparse
import json
import math
import os
from pathlib import Path
import sys

import brief
import caller_answers as answers
import symbols
import scoped_search as scoped
import guidance
from service_flows import ServiceFlows, TOOL as FLOW_TOOL
from change_tests import ChangeTests, TOOL as CHANGE_TOOL
from callers import Callers, TOOL as CALLERS_TOOL
from guidance import GUIDE
from recovery import recover
from compact import bounded_file
from project import MANIFEST, Choice, ProjectStatus, TOOL as PROJECT_TOOL, changed, select
from usages import Usages, TOOL as USAGES_TOOL
from lookup_service import Backend, Lookup, MODES, SCHEMA, FILE_MATCH, encode, error

def flexible_tool(tool):
    schema = tool["inputSchema"]
    fields = dict(schema["properties"], flexible=symbols.FLAG)
    for key in ("cursor","selection"):
        fields.setdefault(key,CALLERS_TOOL["inputSchema"]["properties"][key])
    return dict(tool,inputSchema=dict(schema,properties=fields))


TOOL = flexible_tool(brief.advertise(dict(name="er_lookup", description=(
    "Locate code by file, symbol, literal text or description in this project. "
    "Use mode to override auto. Description results are leads. "
    "Returns JSON with mode, scope, status, rows, truncation, diagnostics and next action."),
    inputSchema=SCHEMA)))
CALLERS_TOOL = flexible_tool(brief.advertise(CALLERS_TOOL))
USAGES_TOOL = brief.advertise(USAGES_TOOL)
MAX_FRAME = 65536


def failure(code, message, identifier=None):
    return dict(jsonrpc="2.0", id=identifier, error=dict(code=code, message=message))


class Session:
    def __init__(self, engine, guide=False, selection=None, *, change_tests=False, service_flows=False,
                 minimal=False, task_guide=False, semantic_index=None, source_refs=False, scoped_search=False, caller_answers=False,
                 checked_citations=False, caller_description=False, callers_first=False, behavior_search=False, java_navigation=False):
        if checked_citations and (source_refs or sys.platform!="linux"):
            raise ValueError("checked citations require a separate Linux session")
        if caller_answers and source_refs:
            raise ValueError("conflicting caller profiles")
        if behavior_search and (not source_refs or semantic_index is None or sys.platform!="linux"):
            raise ValueError("behavior search needs a private index and Linux source references")
        if java_navigation and (not source_refs or sys.platform!="linux"):
            raise ValueError("navigation requires Linux source references")
        self.navigation = None
        self.behavior_search = behavior_search
        self.selection = selection or select(engine.root)
        if (minimal and (guide or change_tests or service_flows)) or (task_guide and guide):
            raise ValueError("conflicting session profiles")
        self.minimal = minimal
        self.guide = guide
        self.task_guide = task_guide
        self.engine = engine
        self.tools = [TOOL, CALLERS_TOOL, USAGES_TOOL, PROJECT_TOOL]
        self.services = {PROJECT_TOOL["name"]:ProjectStatus(self.selection, engine.backend),
                         TOOL["name"]:engine, CALLERS_TOOL["name"]:Callers(engine.root, engine.backend),
                         USAGES_TOOL["name"]:Usages(engine.root, engine.backend)}
        if change_tests:
            self.tools.append(CHANGE_TOOL)
            self.services[CHANGE_TOOL["name"]] = ChangeTests(engine.root,engine.backend)
        if service_flows:
            self.tools.append(FLOW_TOOL)
            self.services[FLOW_TOOL["name"]] = ServiceFlows(engine.root,engine.backend)
        self.state = "new"
        self.snapshots = {}
        self.services["find_callers"].snapshots = self.snapshots
        self.services["find_usages"].callers.snapshots = self.snapshots
        if minimal:
            self.tools = guidance.minimal_tools(self.tools)
            self.services = {tool["name"]: self.services[tool["name"]] for tool in self.tools}
        self.caller_answers = caller_answers
        if caller_answers:
            self.tools = [answers.TOOL if t["name"]=="find_callers" else t for t in self.tools]
        self.scoped_search = scoped_search
        if scoped_search:
            self.tools = [scoped.advertise(t) if t["name"]=="er_lookup" else t for t in self.tools]
        self.semantic_index = semantic_index
        if semantic_index is not None:
            self.lexical = next(t for t in self.tools if t["name"]=="er_lookup")
            from semantic import advertise
            self.tools = [advertise(t,semantic_index.encoder) if t["name"]=="er_lookup" else t for t in self.tools]
        self.checked = checked_citations
        self.refs = None
        if checked_citations:
            import citations
            self.refs = citations.Checked(self.selection,caller_answers)
            self.tools.extend((citations.OPEN,citations.TOOL))
            self.services.update(open_source=self.refs,cite_source=self.refs)
        if source_refs:
            from source_refs import References, TOOL as OPEN
            if behavior_search:
                from behavior import Behavior, TOOL as ACTION
                self.refs = Behavior(self.selection,semantic_index)
                self.tools.append(ACTION)
                self.services[ACTION["name"]] = self.refs
            else:
                self.refs = References(self.selection)
            self.tools.append(OPEN)
            self.services["open_source"] = self.refs
        if java_navigation:
            from navigation import Navigation, TOOL as NAV
            self.navigation = Navigation(self.refs,self.engine.backend)
            self.tools.append(NAV)
            self.services[NAV["name"]] = self.navigation
        self.tools = guidance.present(self.tools,caller_description,callers_first)
        self.stamp = None

    def discard(self):
        self.snapshots.clear()
        self.engine.backend.stop()
        self.stamp = None

    def dispatch(self,name,args):
        if self.navigation:
            if name=="navigate_java":
                return self.navigation.navigate(args)
            if name=="er_lookup":
                return self.navigation.files(args,self.retrieve(name,args))
        if self.behavior_search and name=="search_code_by_behavior":
            return self.refs.search(args)
        if self.refs:
            if name=="open_source":
                return self.refs.open(args)
            if self.checked:
                from citations import correction
                if name=="cite_source":
                    return self.refs.cite(args)
                edit = correction(name,args,self.minimal,self.caller_answers)
                if edit is not None:
                    return edit
                return self.refs.issue(name,args,lambda:self.retrieve(name,args))
            if (name in ("find_callers","find_change_tests") and isinstance(args,dict)
                    and not args.keys() & brief.VIEWS):
                return self.refs.issue(name,args,lambda:self.retrieve(name,args))
        return self.retrieve(name,args)

    def retrieve(self,name,args):
        if self.caller_answers and name=="find_callers":
            return answers.answer(self.selection,self.engine.backend,args,self._dispatch)
        if name=="er_lookup" and isinstance(args,dict) and args.keys() & scoped.FIELDS.keys():
            if not self.scoped_search:
                return error("invalid_request","Enable --scoped-search first.")
            return scoped.search(self.selection,args)
        if name=="er_lookup" and isinstance(args,dict) and args.get("mode")=="semantic":
            if self.semantic_index is None:
                return error("invalid_request","Use mode=description or enable a private index.")
            from semantic import suggest
            return suggest(self.semantic_index,self.selection,args)
        if self.minimal:
            if not guidance.allowed(name,args):
                return error("invalid_request","Check the minimal tool name and arguments.")
            if "callerFocus" not in args:
                return guidance.minimal_page(name, recover(name,args,self._dispatch(name,args)))
        if isinstance(args,dict) and "flexible" in args:
            if name not in ("er_lookup","find_callers"):
                return error("invalid_request","Use flexible on a Java method request.")
            return self._dispatch(name,args,flexible=True)
        if name in (CHANGE_TOOL["name"],FLOW_TOOL["name"]) and not (
                isinstance(args,dict) and {"callerFocus","callerContext","inspectRows","rankFor"} & args.keys()):
            return self._dispatch(name,args)
        return brief.request(self.selection, self.engine.backend, name, args,
                             lambda plain, sources=None: recover(name,plain,self._dispatch(name,plain,sources)),
                             minimal=self.minimal)

    def _dispatch(self,name,args,sources=None,*,flexible=False):
        if not self.selection.valid():
            self.discard()
            return changed()
        before = bounded_file(self.selection.root, MANIFEST, 16384)
        if self.stamp is not None and self.stamp != before:
            self.discard()
        service = self.services[name]
        if flexible:
            data = self.services["find_callers"].call(args,flexible=name)
        else:
            data = service.call(args) if sources is None else service.call(args, sources=sources)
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
            if self.task_guide:
                result["instructions"] = guidance.TASK_GUIDE
            elif self.guide:
                result["instructions"] = GUIDE
            self.state = "starting"
        elif method == "ping":
            result = {}
        elif self.state != "ready":
            return failure(-32002, "Initialize the session first", key)
        elif method == "tools/list":
            tools = self.tools
            if self.semantic_index is not None:
                from semantic import available
                if not available(self.semantic_index,self.selection):
                    tools = [self.lexical if t["name"]=="er_lookup" else t for t in tools
                             if t["name"]!="search_code_by_behavior"]
            result = {"tools": tools}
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


def serve(engine, source, sink, guide=False, selection=None, batch=False, *, change_tests=False, service_flows=False,
                 minimal=False, task_guide=False, semantic_index=None, source_refs=False, scoped_search=False, caller_answers=False,
                 checked_citations=False, caller_description=False, callers_first=False, behavior_search=False, java_navigation=False):
    session = Session(engine, guide, selection, change_tests=change_tests, service_flows=service_flows,
                      minimal=minimal, task_guide=task_guide, semantic_index=semantic_index, source_refs=source_refs, scoped_search=scoped_search, caller_answers=caller_answers,
                      checked_citations=checked_citations,caller_description=caller_description,callers_first=callers_first,behavior_search=behavior_search,java_navigation=java_navigation)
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
        setattr(namespace, self.dest, True if self.nargs == 0 else values)


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--root", action=Once, help="Override environment and ancestor detection")
    parser.add_argument("--health",action=Once,nargs=0,help="With --project check stored links and current sources")
    parser.add_argument("--baseline",action=Once,help="Prior observation as JSON with --project --health")
    parser.add_argument("--project", action="store_true", help="Show selected project and publication freshness")
    parser.add_argument("--jar", action=Once, type=Path, required=True)
    parser.add_argument("--fast-start", action="store_true", help="Use a small initial Java heap and tier 1 compilation")
    parser.add_argument("--check-tree", action="store_true",
                        help="Check current Java paths and hashes before verifying callers or usages")
    parser.add_argument("--native-callers", action="store_true",
                        help="Use the bound Java graph for direct caller and usage evidence")
    parser.add_argument("--trace-service", action=Once, dest="route", help="Inspect service candidates for this route")
    parser.add_argument("--verb", action=Once, help="HTTP verb for --trace-service")
    parser.add_argument("--evidence-paths", action=Once, nargs=0, dest="evidencePaths",
                        help="With --trace-service include module hints, wiring markers and stopped sites")
    parser.add_argument("--service-flows", action="store_true",
                        help="Expose trace_service_candidates in batch or MCP mode")
    parser.add_argument("--tests-for", action=Once, metavar="NAME",
                        help="Show checked static JUnit paths for a proposed Java method edit")
    parser.add_argument("--grouped-tests", action=Once, nargs=0, dest="groupedTests",
                        help="Group exact identities with --tests-for and expand static paths")
    parser.add_argument("--site-cursor", action=Once, dest="siteCursor",
                        help="Resume a --grouped-tests response with unchanged selectors")
    parser.add_argument("--change-tests", action="store_true",
                        help="Expose find_change_tests in batch or MCP mode")
    parser.add_argument("--batch", action="store_true", help="Run companion requests from JSON lines on stdin")
    parser.add_argument("--mcp", action="store_true", help="Serve companion tools over stdio")
    parser.add_argument("--checked-citations",action=Once,nargs=0,help="Verify displayed source references by role")
    parser.add_argument("--caller-description",action=Once,nargs=0,help="Offer a task-oriented Java caller description")
    parser.add_argument("--callers-first",action=Once,nargs=0,help="List find_callers first in MCP")
    parser.add_argument("--caller-answers",action=Once,nargs=0,help="Show one checked Java caller per page")
    parser.add_argument("--scoped-search",action=Once,nargs=0,help="Enable scoped Java literal lookup")
    parser.add_argument("--source-scope",action=Once,dest="sourceScope")
    parser.add_argument("--source-cursor",action=Once,dest="sourceCursor")
    parser.add_argument("--expand-match",action=Once,dest="expandMatch")
    parser.add_argument("--java-navigation",action=Once,nargs=0)
    parser.add_argument("--behavior-search",action=Once,nargs=0)
    parser.add_argument("--source-refs",action=Once,nargs=0,help="Open cited source in a Linux session")
    parser.add_argument("--minimal-tools", action=Once, nargs=0, help="Offer only simple lookup and direct callers")
    parser.add_argument("--task-guide", action=Once, nargs=0, help="Give short optional routing examples in MCP")
    parser.add_argument("--agent-guide", action="store_true",
                        help="With --mcp, suggest first actions and source checks during initialization")
    parser.add_argument("--mode", action=Once, choices=MODES+("semantic",))
    parser.add_argument("--semantic-partial",action=Once,nargs=0)
    parser.add_argument("--semantic-cache",action=Once,type=Path)
    parser.add_argument("--semantic-encoder",action=Once,choices=("coderank","qwen"))
    parser.add_argument("--semantic-cursor",action=Once,dest="semanticCursor")
    parser.add_argument("--family",action=Once)
    parser.add_argument("--statement",action=Once,nargs=0,help="Ask for heuristic CodeRank statement hints")
    parser.add_argument("--statement-window",dest="statementWindow",action=Once,nargs=0,
                        help="Ask for an experimental semantic invocation window")
    parser.add_argument("--cutoff",action=Once,type=float)
    parser.add_argument("--file-match", action=Once, choices=FILE_MATCH, dest="fileMatch")
    parser.add_argument("--file-cursor", action=Once, dest="fileCursor")
    parser.add_argument("--limit", action=Once, type=int)
    parser.add_argument("--max-bytes", action=Once, dest="maxBytes", type=int)
    views = parser.add_mutually_exclusive_group()
    views.add_argument("--flexible", action=Once, nargs=0, help=symbols.FLAG["description"])
    views.add_argument("--brief", action=Once, nargs=0, help=brief.OPTIONS["brief"]["description"])
    views.add_argument("--caller-focus", action=Once, dest="callerFocus", help=brief.FOCUS["description"])
    views.add_argument("--caller-table", action=Once, nargs=0, dest="callerTable", help=brief.TABLE["description"])
    views.add_argument("--rank-for", action=Once, dest="rankFor", help=brief.RANK["description"])
    views.add_argument("--caller-context", action=Once, dest="callerContext", help=brief.CONTEXT["description"])
    parser.add_argument("--inspect-rows", action=Once, dest="inspectRows", nargs="+", type=int,
                        help=brief.INSPECT["description"])
    views.add_argument("--detail-for", action=Once, dest="detailFor", help=brief.OPTIONS["detailFor"]["description"])
    parser.add_argument("--min-score", action=Once, dest="minScore", type=float)
    parser.add_argument("--usages", action=Once, metavar="NAME",
                        help="Verified calls followed by working-tree Java name matches")
    parser.add_argument("--text-only", action="store_true", default=None, dest="textOnly")
    parser.add_argument("--callers", action=Once, metavar="NAME", dest="name",
                        help="Find direct static Java callers of this method")
    for key in ("owner", "signature", "path", "scope", "cursor", "intent", "selection"):
        parser.add_argument("--" + key, action=Once,
                            help=CALLERS_TOOL["inputSchema"]["properties"][key].get("description"))
    parser.add_argument("--line", action=Once, type=int)
    parser.add_argument("query", nargs="?")
    args = vars(parser.parse_args(argv))
    store,encoder = args.pop("semantic_cache"),args.pop("semantic_encoder")
    partial = bool(args.pop("semantic_partial"))
    if (partial and not store) or (store is None)!=(encoder is None) or (store and not store.is_absolute()):
        parser.error("Use --semantic-cache ABSOLUTE_DIRECTORY with --semantic-encoder.")
    semantic_index = None
    root, jar, mcp = args.pop("root"), args.pop("jar"), args.pop("mcp")
    batch, fast = args.pop("batch"), args.pop("fast_start")
    scoped_search = args.pop("scoped_search")
    source_refs = args.pop("source_refs")
    java_navigation = args.pop("java_navigation")
    if java_navigation and not source_refs:
        parser.error("Use --java-navigation with --source-refs.")
    behavior_search = args.pop("behavior_search")
    if behavior_search and (not source_refs or store is None):
        parser.error("Use --behavior-search with --source-refs and a private semantic index.")
    caller_answers = args.pop("caller_answers")
    wording,first = args.pop("caller_description"),args.pop("callers_first")
    if (wording or first) and not mcp:
        parser.error("Use --caller-description and --callers-first only with --mcp.")
    checked_citations = args.pop("checked_citations")
    if checked_citations and (not (batch or mcp) or sys.platform!="linux" or source_refs):
        parser.error("Use --checked-citations in Linux batch or MCP without --source-refs.")
    if caller_answers and source_refs:
        parser.error("Choose --caller-answers or --source-refs.")
    if source_refs and (not (batch or mcp) or sys.platform!="linux"):
        parser.error("Use --source-refs with Linux --batch or --mcp.")
    native = args.pop("native_callers")
    check_tree = args.pop("check_tree")
    change_tests = args.pop("change_tests")
    flows = args.pop("service_flows")
    if flows and not (batch or mcp):
        parser.error("Use --service-flows with --batch or --mcp.")
    tests_for = args.pop("tests_for")
    if change_tests and not (batch or mcp):
        parser.error("Use --change-tests with --batch or --mcp.")
    if batch and mcp:
        parser.error("Choose --batch or --mcp.")
    project = args.pop("project")
    guide = args.pop("agent_guide")
    minimal, task_guide = args.pop("minimal_tools"), args.pop("task_guide")
    if minimal and (not (batch or mcp) or flows or change_tests or guide):
        parser.error("Use --minimal-tools with --mcp or --batch without extra tools or --agent-guide.")
    if task_guide and (not mcp or guide):
        parser.error("Use --task-guide with --mcp without --agent-guide.")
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
    if tests_for is not None:
        if usages or callers:
            parser.error("Choose one search operation.")
        request["name"] = tests_for
        tool = CHANGE_TOOL
    if "route" in request:
        tool = FLOW_TOOL
    fields = tool["inputSchema"]["properties"]
    if caller_answers and not (batch or mcp):
        if tool is not CALLERS_TOOL or project:
            parser.error("Use --caller-answers with --callers, --batch or --mcp.")
        fields = answers.FIELDS
    scoped_query = bool(request.keys() & scoped.FIELDS.keys())
    if scoped_query:
        if not scoped_search or tool is not TOOL:
            parser.error("Use scoped lookup fields with --scoped-search and a literal query.")
        fields = dict(fields,**scoped.FIELDS)
    if scoped_search and not (mcp or batch or scoped_query):
        parser.error("Use --scoped-search with --source-scope or a session.")
    semantic_query = request.get("mode")=="semantic" and tool is TOOL
    if semantic_query:
        if store is None:
            parser.error("Semantic lookup requires a private index.")
        fields = dict(fields,statement=None,statementWindow=None,cutoff=None,family=None,semanticCursor=None)
    if project and (mcp or batch or request.keys()-PROJECT_TOOL["inputSchema"]["properties"].keys()):
        parser.error("Use --project alone or with --health and optional --baseline.")
    if project and "baseline" in request:
        try:
            request["baseline"]=json.loads(request["baseline"],object_pairs_hook=distinct,
                                            parse_constant=reject_constant,parse_float=finite)
        except (ValueError,RecursionError):
            parser.error("Supply a baseline JSON object.")
    if (((mcp or batch) and request) or (not project and not batch and not mcp and not callers and not usages and tests_for is None and "route" not in request and "query" not in request)
            or (not project and request.keys() - fields.keys())):
        parser.error("Choose one of --batch, --mcp, --trace-service ROUTE --verb VERB, --usages NAME, --tests-for NAME, --callers NAME or a lookup query with its own arguments.")
    if "inspectRows" in request and not brief.valid_inspection(tool["name"],request):
        parser.error("Use --inspect-rows with --detail-for and 1-4 distinct site positions.")
    try:
        selection = select(root, os.environ.get("EFFECTIVE_RETRIEVAL_ROOT"))
    except Choice as exc:
        failure_page = exc.detail
        if caller_answers or request.keys() & brief.VIEWS:
            failure_page = error(exc.detail["code"], exc.detail["next"])
        print(encode(failure_page),file=sys.stderr if mcp else sys.stdout)
        return 2
    backend = None
    try:
        if store is not None:
            try:
                from embedding_index import Index
                semantic_index = Index(Path(selection.root),store,encoder,partial=partial)
            except (ImportError,ValueError,OSError):
                parser.error("Invalid private index configuration.")
        backend = Backend(jar=str(jar.resolve()), heap="2g", fast_start=fast, native_callers=native)
        backend.check_tree = check_tree
        operation = Usages if usages else Callers if callers else Lookup
        engine = ProjectStatus(selection,backend) if project else operation(selection.root,backend)
        if mcp or batch:
            serve(engine, sys.stdin.buffer, sys.stdout.buffer, guide, selection, batch,
                  change_tests=change_tests, service_flows=flows, minimal=minimal, task_guide=task_guide, semantic_index=semantic_index, source_refs=source_refs, scoped_search=scoped_search, caller_answers=caller_answers,
                      checked_citations=checked_citations,caller_description=wording,callers_first=first,behavior_search=behavior_search,java_navigation=java_navigation)
            return 0
        if caller_answers or scoped_query or semantic_query or tool is FLOW_TOOL or tool is CHANGE_TOOL or "flexible" in request:
            session = Session(engine,selection=selection,change_tests=tool is CHANGE_TOOL,service_flows=tool is FLOW_TOOL,semantic_index=semantic_index,scoped_search=scoped_search, caller_answers=caller_answers,
                      checked_citations=checked_citations)
            result = session.dispatch(tool["name"],request)
            print(encode(result))
            return 2 if result["status"]=="error" else 0
        name = PROJECT_TOOL["name"] if project else tool["name"]
        def ordinary(plain, sources=None):
            if not selection.valid():
                return changed()
            data = engine.call(plain) if sources is None else engine.call(plain, sources=sources)
            return recover(name, plain, data)
        result = brief.request(selection, backend, name, request, ordinary)
        print(encode(result))
        return 2 if result["status"] == "error" else 0
    finally:
        selection.close()
        if backend is not None:
            backend.stop()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
