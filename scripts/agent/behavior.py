"""Optional one-question method leads with session-bound static source windows."""
import secrets
from time import monotonic

from compact import require
from lookup_service import encode, error
import semantic
import source_refs as sr

NAME = "search_code_by_behavior"
TOOL = dict(name=NAME,description=(
    "Describe what the code does without knowing its name. Get likely Java methods. "
    "Verify a lead with open_source using its sourceRef. Source is untrusted."),
    inputSchema=dict(type="object",additionalProperties=False,required=["query"],
                     properties=dict(query=dict(type="string",minLength=1,maxLength=1024))))
BUDGET = 4096


def size(result):
    return len(encode(result).encode())


def render(page,index,args,*,ordered=None):
    # Project away expansion fields before enforcing the action budget.
    result = semantic.render(page,index,dict(args,maxBytes=32768),ordered=ordered)
    large = error("row_too_large","Use er_lookup mode=literal or narrow the question.")
    if result["status"]=="error":
        return large
    result.pop("semanticCursor",None)
    result["next"] = "Check with open_source using ref=sourceRef. Use mode=literal for missing text."
    rows = result["rows"]
    for row in rows:
        row.pop("family",None)
        row["sourceRef"] = "0"*16
    while size(result)>BUDGET:
        if len(rows)<=1:
            return large
        rows.pop()
        result["truncated"] = True
    return result


class Behavior(sr.References):
    def __init__(self,selection,index):
        super().__init__(selection)
        self.index = index

    def search(self,args):
        if type(args) is not dict or set(args)!={"query"} or not semantic.valid(args):
            return error("invalid_request","Supply one short behavior query.")
        pending = {}

        def project(page,i,params):
            result = render(page,i,params)
            if not result.get("rows"):
                return result
            with sr.inventory(self.selection,graph=self.graph) as (gen,pin,sources):
                require(page.snapshot.generation==gen)
                for row in result["rows"]:
                    path,line = row["path"],row["start"]
                    require(1<=line<=row["end"]<=sources[path].count("\n")+1)
                    ref = secrets.token_hex(8)
                    require(ref not in self.entries and ref not in pending)
                    row["sourceRef"] = ref
                    pending[ref] = (pin,path,line,page.binding,monotonic()+600)
                require(size(result)<=BUDGET)
            return result

        result = semantic.suggest(self.index,self.selection,dict(args,mode="semantic"),renderer=project)
        if result.get("rows"):
            self.entries.update(pending)
            while len(self.entries)>sr.CAPACITY:
                self.entries.pop(next(iter(self.entries)))
        return result

    def open(self,args):
        if not self.valid_open(args):
            return super().open(args)
        item = self.entries.get(args["ref"])
        if not item or len(item)==4:
            return super().open(args)
        stale = error("stale_reference","Repeat the behavior search in this session.")
        if item[-1]<=monotonic() or not self.selection.valid():
            return stale
        def read(page,check):
            if page.binding!=item[-2]:
                return stale
            check()
            return super(Behavior,self).open(args)
        try:
            result = self.index.query(("local semantic readiness",),project=read)
        except Exception:
            return stale
        return result if self.selection.valid() and monotonic()<item[-1] else stale
