"""Redacted Linux stdio check for the local companion. Never launches a user command."""
import argparse
import json
import os
from pathlib import Path
import select
import signal
import subprocess
import sys
import time

import callers
import guidance
import lookup
from compact import require
from lookup_service import MODES, encode, relative

FLAGS = ("minimal-tools","caller-answers","caller-description","callers-first","task-guide")
MAX_LINE = 262144
VERSION = "2024-11-05"


def parse(raw):
    if isinstance(raw,bytes):
        raw = raw.decode()
    data = json.loads(raw,object_pairs_hook=lookup.distinct,parse_constant=lookup.reject_constant,
                      parse_float=lookup.finite)
    require(isinstance(data,dict))
    return data


def rpc_result(data,key):
    require(set(data)=={"jsonrpc","id","result"} and data["jsonrpc"]=="2.0"
            and type(data["id"]) is int and data["id"]==key and isinstance(data["result"],dict))
    return data["result"]


class Child:
    def __init__(self,cmd,end):
        self.cmd = cmd
        self.end = end
        self.frames = 0

    def __enter__(self):
        self.proc = subprocess.Popen(self.cmd,stdin=subprocess.PIPE,stdout=subprocess.PIPE,
                                     stderr=subprocess.DEVNULL,start_new_session=True,bufsize=0)
        return self

    def left(self):
        left = self.end-time.monotonic()
        if left<=0:
            raise TimeoutError
        return left

    def send(self,data):
        wire = encode(data).encode()+b"\n"
        require(len(wire)<=4096)
        if not select.select([],[self.proc.stdin],[],self.left())[1]:
            raise TimeoutError
        # Single writer. A Linux pipe ready for writing accepts a PIPE_BUF-sized frame.
        require(os.write(self.proc.stdin.fileno(),wire)==len(wire))

    def chunk(self):
        if not select.select([self.proc.stdout],[],[],self.left())[0]:
            raise TimeoutError
        return os.read(self.proc.stdout.fileno(),65536)

    def read(self):
        raw = bytearray()
        while not raw.endswith(b"\n"):
            chunk = self.chunk()
            require(chunk and len(raw)+len(chunk)<=MAX_LINE)
            raw.extend(chunk)
        require(raw.count(b"\n")==1)
        self.frames += len(raw)
        return parse(bytes(raw))

    def call(self,key,method,**params):
        self.send(dict(jsonrpc="2.0",id=key,method=method,params=params))
        return rpc_result(self.read(),key)

    def __exit__(self,kind,*unused):
        try:
            self.proc.stdin.close()
            if kind is None:
                require(not self.chunk())
                require(self.proc.wait(timeout=self.left())==0)
        finally:
            try:
                os.killpg(self.proc.pid,signal.SIGKILL)
            except ProcessLookupError:
                pass
            self.proc.stdout.close()
            self.proc.wait(timeout=2)


def catalog(data,out):
    tools = data["tools"]
    require(isinstance(tools,list) and len(tools)<=4 and "nextCursor" not in data)
    seen,modes = [],[]
    wording = False
    for tool in tools:
        require(isinstance(tool,dict) and "name" in tool)
        name = tool["name"]
        require(name in ("er_lookup","find_callers","find_usages","er_project") and name not in seen)
        seen.append(name)
        schema = tool["inputSchema"]
        require(schema["type"]=="object")
        if name=="er_lookup":
            modes = schema["properties"]["mode"]["enum"]
            require(isinstance(modes,list) and len(modes)<=len(MODES) and all(x in MODES for x in modes))
        if name=="find_callers":
            require(schema["required"]==["name"] and schema["properties"]["name"]["type"]=="string")
            wording = tool["description"]==guidance.CALLER_DESCRIPTION
    out.update(tools=seen,modes=modes,callerDescription=wording,catalogBytes=len(encode(data).encode()))


def identity(key):
    tag,sep,body = key.partition(":")
    owner,hashmark,signature = body.partition("#")
    name = signature.partition("(")[0]
    require(tag=="java.method" and sep and hashmark)
    callers.validate(dict(name=name,owner=owner,signature=signature))
    return owner,name


def profile_matches(data,flags,guide):
    expected = [lookup.TOOL,lookup.CALLERS_TOOL,lookup.USAGES_TOOL,lookup.PROJECT_TOOL]
    if "--minimal-tools" in flags:
        expected = guidance.minimal_tools(expected)
    if "--caller-answers" in flags:
        expected[1] = lookup.answers.TOOL
    expected = guidance.present(expected,"--caller-description" in flags,"--callers-first" in flags)
    return data["tools"]==expected and guide==(guidance.TASK_GUIDE if "--task-guide" in flags else None)


def proved(page,args,generation,compact=False):
    try:
        if (not isinstance(generation,str) or not generation or page["status"]!="verified" or page["coverage"]!="open"
                or page["generation"]!=generation or page["tree"]["status"]!="current"
                or page.get("decision","cite_call")!="cite_call"
                or type(page["verifiedCount"]) is not int or page["verifiedCount"]<=0):
            return False
        target = page["target"]["id"]
        owner,name = identity(target)
        site = page["sites"][0]
        line = site["line"]
        proof = site.get("proof")
        short = site.get("proofLine")
        if compact and (page.get("decision")!="cite_call" or page.get("lineOnly") is not True
                        or len(page["sites"])!=1 or site["snippet"].splitlines()!=[site["snippet"]]
                        or len(encode(page).encode())>1200):
            return False
        identity(site["caller"])
        return bool(name==args["name"] and args.get("owner",owner) in (owner,owner.split(".")[-1])
                    and site["path"].isprintable() and ("proof" in site)!=("proofLine" in site)
                    and relative(site["path"]) and site["path"].endswith(".java")
                    and type(line) is int and line>0 and site["snippetClipped"] is False
                    and isinstance(site["snippet"],str) and site["snippet"].strip()
                    and ((isinstance(proof,str) and proof.strip()) or (type(short) is int and short>0)))
    except (ValueError,KeyError,TypeError,IndexError,AttributeError):
        return False


def observe(cmd,flags,query,root,out,end):
    out.update(stage="health")
    with Child(cmd+["--project","--health"],end) as health:
        status = health.read()
    require(status["status"]=="selected" and status["root"]==root)
    fresh = status["freshness"]
    tree = status["java"]["status"]
    require(fresh in ("FRESH","STALE","MISSING","UNKNOWN") and tree in (
        "current","changed","incomplete","unavailable"))
    ok = fresh=="FRESH" and tree=="current" and status["links"]=="stored" and status["limits"]==[]
    out.update(freshness=fresh,java=tree,storedLinks=status["links"]=="stored",stage="initialize")
    with Child(cmd+["--check-tree","--mcp",*flags],end) as child:
        hello = child.call(1,"initialize",protocolVersion=VERSION,capabilities={},
                           clientInfo=dict(name="er-doctor",version="1"))
        require(hello["protocolVersion"]==VERSION and isinstance(hello["capabilities"]["tools"],dict))
        child.send(dict(jsonrpc="2.0",method="notifications/initialized"))
        out.update(taskGuide=hello.get("instructions")==guidance.TASK_GUIDE,stage="catalog")
        menu = child.call(2,"tools/list")
        catalog(menu,out)
        if "find_callers" not in out["tools"]:
            out.update(query="not_visible")
            return False
        out.update(stage="query")
        rpc = child.call(3,"tools/call",name="find_callers",arguments=query)
        item, = rpc["content"]
        require(item["type"]=="text" and isinstance(item["text"],str))
        page = parse(item["text"])
        outcome = page["status"]
        require(outcome in ("verified","error","no_verified_sites","no_target","ambiguous")
                and rpc["isError"] is (outcome=="error"))
        out.update(query=outcome,queryBytes=len(item["text"].encode()),wireBytes=child.frames)
        same = profile_matches(menu,flags,hello.get("instructions"))
        eligible = proved(page,query,status.get("generation"),"--caller-answers" in flags)
        out.update(proof=eligible,profileMatched=same)
        return bool(ok and same and eligible)


class Parser(argparse.ArgumentParser):
    def error(self,message):
        raise ValueError


def main(argv):
    start = time.monotonic()
    out = dict(status="error",stage="input")
    code = 2
    try:
        require(sys.platform=="linux")
        parser = Parser(allow_abbrev=False,add_help=False)
        for key in ("root","jar","name","owner"):
            parser.add_argument("--"+key,action=lookup.Once,required=key!="owner")
        for key in FLAGS:
            parser.add_argument("--"+key,action=lookup.Once,nargs=0)
        data = vars(parser.parse_args(argv))
        require(all(data[k] and data[k].isprintable() and data[k].strip()==data[k] for k in ("root","jar")))
        root,jar = (Path(data[k]).resolve(strict=True) for k in ("root","jar"))
        require(root.is_dir() and root!=root.parent and jar.is_file())
        query = {k:data[k] for k in ("name","owner") if data[k] is not None}
        callers.validate(query)
        flags = ["--"+k for k in FLAGS if data[k.replace("-","_")]]
        out.update(requested=flags)
        cmd = [sys.executable,"-B","-E","-s","-S",str(Path(__file__).resolve().with_name("lookup.py")),
               "--root",str(root),"--jar",str(jar),"--fast-start"]
        ready = observe(cmd,flags,query,str(root),out,start+45)
        code = 0 if ready else 1
        out["status"] = "ready" if ready else "inconclusive"
    except (TimeoutError,subprocess.TimeoutExpired):
        out.update(reason="timeout")
    except (ValueError,KeyError,TypeError,AttributeError,IndexError,RuntimeError,OSError,OverflowError):
        out.update(reason="invalid_input" if out["stage"]=="input" else "invalid_or_unavailable_response")
    out["elapsedMs"] = round((time.monotonic()-start)*1000)
    print(encode(out))
    return code


if __name__=="__main__":
    sys.exit(main(sys.argv[1:]))
