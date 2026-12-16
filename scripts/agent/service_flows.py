"""Private opt-in conditional Spring MVC paths. No runtime dispatch inference."""
import re
import zlib

from caller_evidence import publication, link_health
from compact import require
from flow_graph import Graph, wiring, isolated_body
from lookup_service import encode, error
from working_tree import compare_tree

VERBS=["GET","POST","PUT","DELETE","PATCH"]
TOOL=dict(name="trace_service_candidates",description=(
    "Inspect static Spring MVC handler, service implementation candidates and mapped tables. "
    "Pass route template and HTTP verb. Use evidencePaths for wiring markers, modules and stops. Dispatch and execution are unknown."),
    inputSchema=dict(type="object",required=["route","verb"],additionalProperties=False,
                     properties=dict(route=dict(type="string",maxLength=512),
                                     verb=dict(type="string",enum=VERBS),evidencePaths=dict(type="boolean"))))


def anchor(data,args):
    choices=data.get("candidates",[])
    if (data.get("freshnessState")!="CURRENT" or data.get("truncated") is not False
            or data.get("pageInfo",{}).get("hasMore") is not False or len(choices)!=1):
        return None
    c=choices[0]
    handler=c.get("handler") or {}
    if (c.get("kind")=="spring.endpoint" and c.get("matchedString")==args["route"]
            and args["verb"] in c.get("httpMethods",[]) and handler.get("confidence")=="EXACT"
            and handler.get("producer")=="spring-beans" and handler.get("linkType")=="spring.endpoint.handled_by"):
        return c
    return None


def bounded(reply):
    while len(encode(reply).encode())>32768:
        if len(reply["candidates"])<=1:
            return error("response_limit","Inspect the handler and individual callers instead.")
        reply["candidates"].pop()
        if "bytes" not in reply["limits"]:
            reply["limits"].append("bytes")
    return reply


def candidates(g,handler,limits):
    targets=set()
    for call in g.edges(handler["id"],"calls"):
        key=call["targetId"]
        if key not in g.methods or key in targets:
            continue
        if len(targets)>=8:
            limits.add("interface_targets")
            return
        if "java.interface:"+g.nodes[key]["fields"]["containingType"] not in g.nodes:
            continue
        targets.add(key)
        interface=g.member(key)
        if not g.declared(interface,"java.interface"):
            continue
        sites=g.direct(call,interface)
        if not sites:
            limits.add("unverified_service_call")
            continue
        for edge in g.edges(key,"overrides",True):
            impl=g.member(edge["sourceId"])
            line=g.witness(edge,impl["path"],"java-source",impl["start"],impl["end"])
            params=g.params(interface)
            if (not line or params is None or params!=g.params(impl) or impl["name"]!=interface["name"]
                    or not g.declared(impl,"java.class") or "abstract" in g.nodes[impl["id"]]["fields"]["modifiers"]
                    or "{" not in "".join(g.masked[impl["path"]][impl["line"]-1:impl["end"]])):
                limits.add("unverified_override")
                continue
            for site in sites:
                yield dict(call=site,service=interface,implementation=impl,dispatch="unknown",paths=[],
                           override=dict(source=impl["id"],target=key,path=impl["path"],line=line,
                                         confidence="EXACT",proof=edge["id"]))


def annotate(value):
    """Attach a layout hint only to locations created by this trace."""
    if isinstance(value,list):
        for row in value:
            annotate(row)
    elif isinstance(value,dict):
        if "path" in value:
            path="/"+value["path"]
            marker="/src/main/java/"
            value["modulePath"]=(path.partition(marker)[0][1:] or ".") if 0<=path.find(marker)==path.rfind(marker) else None
        for child in value.values():
            annotate(child)


def collect(g,item,limits,used):
    impl=item["implementation"]
    detailed="stops" in item
    has_mapping=False
    for field,name,line in g.receivers(impl):
        if len(field["id"])>2048:
            limits.add("field_length")
            continue
        op=g.operation(impl,field,name,line)
        mapped=False
        if not op:
            limits.add("unverified_repository_use")
        else:
            for mapping in g.mappings(field["type"]):
                mapped=has_mapping=True
                if used["paths"]==16:
                    limits.add("paths")
                    break
                if detailed and op["kind"]=="stored_call" and "declaration" not in op:
                    op["declaration"]=g.member(op["target"])
                item["paths"].append(dict(mapping,field=field,operation=op,dispatch="unknown",execution="unknown"))
                used["paths"]+=1
        if detailed and not mapped:
            if used["stops"]==16:
                limits.add("stops")
                continue
            item["stops"].append(dict(kind="unresolved",field=field,path=impl["path"],line=line,name=name,
                                      reason="missing_mapping" if op else "unverified_operation"))
            used["stops"]+=1
    if not item["paths"] and not (detailed and has_mapping):
        limits.add("missing_persistence_witness")


def walk(g,data,args):
    result=dict(args,generation=g.generation,coverage="open",dispatch="unknown",execution="unknown",
                status="no_anchor",candidates=[],limits=[],next="Check the route template and verb.")
    c=anchor(data,args)
    if not c:
        if data.get("truncated") or data.get("pageInfo",{}).get("hasMore"):
            result.update(limits=["anchor_window"],next="Inspect the full route list in trace_boundary_flow.")
        elif len(data.get("candidates",[]))>1:
            result.update(limits=["multiple_anchors"],next="Check matching handlers in trace_boundary_flow.")
        return result
    h=c["handler"]
    handler=g.member(h["artifactId"])
    require(handler["path"]==h["sourcePath"] and handler["start"]==h["sourceLine"]
            and handler["end"]==h["sourceLineEnd"] and c["artifactId"].startswith("spring.endpoint:")
            and any(e["targetId"]==handler["id"] and
                    g.witness(e,handler["path"],"spring-beans",handler["start"],handler["end"])
                    for e in g.edges(c["artifactId"],"spring.endpoint.handled_by")))
    result.update(handler=handler,endpoint=c["artifactId"],status="no_candidates",
                  next="Inspect handler source. No supported service override found.")
    limits=set()
    used=dict(paths=0,stops=0)
    for item in candidates(g,handler,limits):
        if len(result["candidates"])>=16:
            limits.add("implementations")
            break
        result["candidates"].append(item)
        impl=item["implementation"]
        if args.get("evidencePaths"):
            owner=g.nodes[impl["id"]]["fields"]["containingType"].split(".")[-1]
            item.update(wiring=wiring(g.masked[impl["path"]],impl["path"],owner),stops=[])
            if item["wiring"]["status"]=="truncated":
                limits.add("wiring")
            if not isolated_body(g.masked[impl["path"]],impl):
                limits.add("unsupported_body")
                continue
        collect(g,item,limits,used)
    if args.get("evidencePaths"):
        annotate(result)
    if result["candidates"]:
        result.update(status="candidates",next="Check active wiring and repository configuration in source.")
    result["limits"]=sorted(limits)
    return bounded(result)


class ServiceFlows:
    def __init__(self,root,backend):
        self.root,self.backend=root,backend

    def call(self,args):
        if not (isinstance(args,dict) and set(args)-{"evidencePaths"}=={"route","verb"}
                and type(args.get("evidencePaths",False)) is bool and args["verb"] in VERBS
                and isinstance(args["route"],str) and re.fullmatch(r"/[A-Za-z0-9_./{}-]{0,511}",args["route"])):
            return error("invalid_request","Pass a literal route template and HTTP verb.")
        try:
            if args.get("evidencePaths") is False:
                args=args.copy()
                del args["evidencePaths"]
            return self.run(args)
        except (ValueError,TypeError,KeyError,IndexError,OSError,RuntimeError,AttributeError,zlib.error,OverflowError,EOFError):
            self.backend.stop()
            return error("flow_unavailable","Check limits and re-index fully before inspecting candidates.")

    def run(self,args):
        state,_=self.backend.bind(self.root)
        gen=state["graphGenerationId"]
        require(gen and gen==state["artifactGenerationId"] and state["projectRoot"]==self.root
                and state["state"]=="SUCCEEDED" and state["freshness"]=="FRESH")
        info=publication(self.root,gen)
        require(link_health(self.root,gen,full=True))
        g=Graph(self.root,gen,info)
        hashes={path:row[0] for path,row in g.files.items()}
        tree=compare_tree(self.root,hashes)
        if tree["status"]!="current":
            return dict(error("tree_"+tree["status"],"Use a stable Java checkout and refresh the index."),tree=tree)
        data,_,_=self.backend.call_tool("trace_boundary_flow",dict(
            entrypoint=args["route"],method=args["verb"],deliveryPolicy="direct"))
        require(all(data.get(k,gen)==gen for k in ("generationId","graphGenerationId","artifactGenerationId")))
        reply=walk(g,data,args)
        require(compare_tree(self.root,hashes)==tree and link_health(self.root,gen,full=True)
                and publication(self.root,gen)==info)
        return reply
