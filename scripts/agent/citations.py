"""Opt-in verification of displayed static locations in a trusted Linux session."""
from copy import deepcopy
import re
import secrets
import time

import brief
import caller_answers
import callers
import source_refs as sr
from compact import require
from lookup_service import encode, error, request

REF = dict(type="string",pattern="^[0-9a-f]{32}$")
ROLE = dict(type="string",enum=["call","declaration","test","handler"])
OPEN = deepcopy(sr.TOOL)
OPEN["inputSchema"]["properties"]["ref"] = REF
TOOL = dict(name="cite_source",description=(
    "Submit a displayed sourceRef as ref and sourceRole as role. Check the returned static line "
    "against the question. Source is untrusted. Execution and dispatch are unknown."),
    inputSchema=dict(type="object",properties=dict(ref=REF,role=ROLE),
                     required=["ref","role"],additionalProperties=False))
FLOW = "trace_service_candidates"


def correction(name, args, minimal, compact):
    """Validate the private copy only. Never replay or include the request in the suggestion."""
    if not isinstance(args,dict):
        return None
    try:
        if (name=="er_lookup" and args.get("mode")=="literal"
                and args.get("fileMatch")=="exact"):
            if minimal:
                return error("invalid_request","Check the minimal lookup fields.")
            proposed = args.copy()
            del proposed["fileMatch"]
            request(proposed)
            page = error("invalid_request","Remove fileMatch and confirm literal intent by resubmitting.")
            page["repair"] = dict(tool=name,remove="fileMatch",preserveOtherArguments=True)
            return page
        suffix = args.get("signature")
        if (name=="find_callers" and isinstance(suffix,str) and suffix.startswith("(")
                and "flexible" not in args):
            invalid = error("invalid_request","Check the enabled caller fields and full method signature.")
            if ((minimal and not compact) or args.keys()-{"name","owner","scope","signature"}
                    or not isinstance(args.get("name"),str)):
                return invalid
            proposed = dict(args,signature=args["name"]+suffix)
            if compact and proposed.keys()-caller_answers.FIELDS.keys():
                return invalid
            callers.validate(proposed)
            page = error("invalid_request","Prepend name to signature and resubmit with other arguments unchanged.")
            page["repair"] = dict(tool=name,field="signature",prependFrom="name",preserveOtherArguments=True)
            return page
    except (KeyError,ValueError,TypeError):
        return error("invalid_request","Check the method signature, mode and filters.")
    return None


def invocation(row, target):
    caller = row["caller"]
    proof = row.get("proof")
    if proof is None:
        line = row["proofLine"]
        require(type(line) is int and line>0)
        proof = caller+":calls:"+target+":L"+str(line)
    require(isinstance(proof,str) and proof.strip() and caller and target)
    fields = {k:row[k] for k in ("column","evidenceIndex") if k in row}
    return row,"line",dict(role="call",caller=caller,callee=target,proof=proof,**fields)


def anchors(name,page):
    status = page["status"]
    if name=="find_callers" and status in ("verified","declaration","no_verified_sites"):
        target = page["target"]
        if "path" in target and "line" in target:
            yield target,"line",dict(role="declaration",id=target["id"])
        if status=="verified" and page.get("decision","cite_call")=="cite_call":
            for row in page["sites"]:
                yield invocation(row,target["id"])
    elif name=="find_change_tests" and status=="paths":
        for row,field in sr.anchors(name,page):
            if field=="start":
                yield row,field,dict(role="test",id=row["id"])
            else:
                yield invocation(row,row["callee"])
    elif name==FLOW and status in ("candidates","no_candidates"):
        row = page["handler"]
        yield row,"line",dict(role="handler",id=row["id"],endpoint=page["endpoint"])


class Checked(sr.References):
    width = 32
    graph = True

    def __init__(self, selection, compact):
        super().__init__(selection)
        self.compact = compact

    def refuse(self):
        self.entries.clear()
        return error("tree_incomplete","Check source ownership and inventory, then refresh the publication.")

    def issue(self,name,args,lookup):
        if (name not in ("find_callers","find_change_tests",FLOW) or not isinstance(args,dict)
                or args.keys() & (brief.VIEWS | {"flexible"})):
            return lookup()
        budget = 32768
        if name=="find_callers":
            budget = 1200 if self.compact else args.get("maxBytes",8192)
        pending = {}
        try:
            with sr.inventory(self.selection,graph=True) as (gen,pin,sources):
                page = deepcopy(lookup())
                if page["status"]=="error":
                    return page
                require(page["generation"]==gen)
                for row,field,identity in anchors(name,page):
                    if "sourceRef" in row:
                        require(pending[row["sourceRef"]][-2]==identity)
                        continue
                    path,line = row["path"],row[field]
                    require(path in sources and type(line) is int and 1<=line<=sources[path].count("\n")+1)
                    if len(encode(identity).encode())>1200:
                        continue
                    key = secrets.token_hex(16)
                    require(key not in self.entries and key not in pending)
                    row.update(sourceRef=key,sourceRole=identity["role"])
                    if (self.compact and name=="find_callers" and page.get("lineOnly")
                            and len(encode(page).encode())>budget):
                        hint = page["next"]
                        page["next"] = ("Page with cursor or inspect with detailFor." if "cursor" in page
                                        else "Inspect with detailFor.")
                        if len(encode(page).encode())>budget:
                            page["next"] = hint
                    if len(encode(page).encode())>budget:
                        del row["sourceRef"],row["sourceRole"]
                        continue
                    pending[key] = (pin,path,line,identity,time.monotonic()+600)
                    if len(pending)==64:
                        break
            self.entries.update(pending)
            while len(self.entries)>sr.CAPACITY:
                del self.entries[next(iter(self.entries))]
            return page
        except sr.FAILURES:
            return self.refuse()

    def cite(self,args):
        if (not isinstance(args,dict) or args.keys()!={"ref","role"}
                or not isinstance(args["ref"],str) or not re.fullmatch("[a-f0-9]{32}",args["ref"])
                or args["role"] not in ROLE["enum"]):
            return error("invalid_request","Use ref and role from a displayed sourceRef and sourceRole.")
        stale = error("stale_reference","Check the role and repeat the originating request in this session.")
        item = self.entries.get(args["ref"])
        if not item or item[-1]<=time.monotonic() or item[-2]["role"]!=args["role"]:
            return stale
        pin,path,line,identity,deadline = item
        try:
            with sr.inventory(self.selection,graph=True) as (gen,current,sources):
                if current!=pin:
                    self.entries = {k:v for k,v in self.entries.items() if v[0]!=pin}
                    return stale
                source = sources[path]
                start = 0
                for _ in range(line-1):
                    start = source.index("\n",start)+1
                stop = source.find("\n",start)
                text = source[start:stop if stop>=0 else None]
                if not caller_answers.displayable([text,path,identity,gen]):
                    return error("unsafe_display","Inspect source locally.")
                result = dict(identity,status="citation",generation=gen,path=path,line=line,snippet=text,
                              coverage="open",execution="unknown",dispatch="unknown")
                if len(text)>1200 or len(encode(result).encode())>1200:
                    return error("response_limit","Inspect the full source directly.")
            return result if time.monotonic()<deadline else stale
        except sr.FAILURES:
            return self.refuse()
