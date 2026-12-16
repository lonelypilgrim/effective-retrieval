"""Fixed offline encoders. No model framework in the companion process."""
import hashlib
import json
import math
import os
from pathlib import Path
import select
import struct
import subprocess

from caller_evidence import parse
from compact import require

MODEL = "06507c7b42688469c4e7298b0a1e16deff06caf291cf0a5b278c308249c3e439"
SERVER = "6cbb38581332f8563b7301dc9ae21032b9c7f3ad12344e14e254a61539e4d87e"
PINS = "00a7a2780139f1d0088091e80472ef4fe4262bfa96d00737c4f35aea4772443e"
ENCODERS = {
    "coderank": (768,PINS,"Represent this query for searching relevant code: "),
    "qwen": (1024,MODEL+SERVER,"Instruct: Retrieve Java code implementing the requested behavior\nQuery: "),
}
MAX_FRAME = 1024*1024


def space(encoder, role):
    require(role in ("query","document"))
    width, pins, prefix = ENCODERS[encoder]
    config = [encoder,pins,width,"unit-f32-v1",role,prefix if role=="query" else ""]
    return hashlib.sha256(json.dumps(config).encode()).hexdigest()


def verify(path, expected):
    require(not path.is_symlink() and path.is_file())
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda:stream.read(1048576),b""):
            h.update(chunk)
    require(h.hexdigest()==expected)


def sandbox():
    return ["/usr/bin/prlimit","--as=17179869184","--core=0","--","/usr/bin/bwrap",
            "--unshare-all","--die-with-parent","--new-session","--clearenv",
            "--ro-bind","/usr","/usr","--symlink","usr/lib","/lib","--symlink","usr/lib64","/lib64",
            "--proc","/proc","--dev","/dev","--tmpfs","/tmp","--setenv","HOME","/tmp",
            "--setenv","USER","offline","--setenv","OPENBLAS_NUM_THREADS","1"]


def command(encoder):
    home = Path.home()
    args = sandbox()
    if encoder == "coderank":
        weights = home/"models/coderank-3c4b608"
        venv = home/".venvs/er-coderank-3c4b608"
        pins = Path(__file__).with_name("coderank.sha256")
        verify(pins,PINS)
        approved = {name:h for h,name in (line.split() for line in pins.read_text().splitlines())}
        require(weights.is_dir() and not weights.is_symlink())
        for path in weights.rglob("*"):
            name = path.relative_to(weights).as_posix()
            require(not path.is_symlink())
            if path.is_dir():
                require(name=="1_Pooling")
            else:
                require(name in approved)
                verify(path,approved.pop(name))
        require(not approved)
        args += ["--ro-bind",str(venv),"/venv","--ro-bind",str(weights),"/model",
                 "--setenv","HF_HOME","/tmp/hf","--setenv","TRANSFORMERS_OFFLINE","1",
                 "--setenv","HF_HUB_OFFLINE","1","--setenv","TOKENIZERS_PARALLELISM","false",
                 "--setenv","OMP_NUM_THREADS","2"]
        python = "/venv/bin/python"
    else:
        require(encoder=="qwen")
        weights = home/"models/g0-488/Qwen3-Embedding-0.6B-Q8_0.gguf"
        binary = home/"llama.cpp/build/bin"
        verify(weights,MODEL)
        verify(binary/"llama-server",SERVER)
        args += ["--ro-bind",str(weights),"/weights.gguf","--ro-bind",str(binary),"/binmodel",
                 "--setenv","LD_LIBRARY_PATH","/binmodel:/usr/local/cuda-12.8/lib64"]
        python = "/usr/bin/python3"
    return args+["--ro-bind",str(Path(__file__).with_name("embedding_worker.py")),"/worker.py",
                 "--chdir","/tmp","--",python,"-IB","/worker.py",encoder]


class Channel:
    def __init__(self, args, check):
        self.check = check
        self.check()
        self.proc = subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.DEVNULL, bufsize=0)

    def __enter__(self):
        try:
            os.set_blocking(self.proc.stdin.fileno(),False)
            os.set_blocking(self.proc.stdout.fileno(),False)
            return self
        except BaseException:
            self.close()
            raise

    def close(self):
        self.proc.kill()
        self.proc.stdin.close()
        self.proc.stdout.close()
        self.proc.wait(5)

    def __exit__(self,*exc):
        self.close()

    def exchange(self, request):
        incoming, outgoing = self.proc.stdout, self.proc.stdin
        pending = memoryview(request)
        frame = bytearray()
        while True:
            self.check()
            readable, writable, _ = select.select([incoming],[outgoing] if pending else [],[],.25)
            if readable:
                chunk = incoming.read(65536)
                require(not pending and chunk)
                frame.extend(chunk)
                require(len(frame)<=MAX_FRAME)
                if b"\n" in chunk:
                    require(frame.endswith(b"\n") and frame.count(b"\n")==1)
                    try:
                        return parse(frame)
                    except Exception:
                        raise ValueError("bad worker response") from None
            if writable:
                count = outgoing.write(pending)
                require(count)
                pending = pending[count:]


class InputLimit(ValueError):
    pass


def vector(reply, index, width):
    if reply == dict(error="input_limit",index=index):
        raise InputLimit("encoder token window exceeded. Use mode=literal for text.")
    require(type(reply) is dict and set(reply)=={"index","vector","tokens"})
    require(type(reply["index"]) is int and reply["index"]==index)
    require(type(reply["tokens"]) is int and 0 < reply["tokens"] <= 8192)
    values = reply["vector"]
    require(type(values) is list and len(values)==width)
    require(all(type(x) in (float,int) and math.isfinite(x) for x in values))
    require(abs(sum(x*x for x in values)-1) < .001)
    return struct.pack(f"<{width}f",*values)


def groups(texts):
    group, used = [], 0
    for index in sorted(range(len(texts)),key=lambda i:-len(texts[i].encode())):
        text = texts[index]
        require(0 < len(text.encode()) <= 262144)
        size = len(json.dumps(text,ensure_ascii=False).encode())+1
        require(size <= 524160)
        if len(group)==16 or used+size>524160:
            yield group
            group, used = [], 0
        group.append(index)
        used += size
    if group:
        yield group


def batch_rows(reply,start,count,width):
    if reply==dict(error="input_limit",index=start):
        raise InputLimit("encoder token window exceeded. Use mode=literal for text.")
    require(type(reply) is list and len(reply)==count)
    vectors = [vector(item,start+i,width) for i,item in enumerate(reply)]
    require(sum(item["tokens"] for item in reply)<=8192)
    return vectors


def batch_documents(worker,documents,width):
    rows = [None]*len(documents)

    def submit(indices,start):
        request = dict(index=start,texts=[documents[i] for i in indices])
        raw = json.dumps(request,ensure_ascii=False).encode()+b"\n"
        require(len(raw)<=524288)
        reply = worker.exchange(raw)
        if reply==dict(split=start) and len(indices)>1:
            mid = len(indices)//2
            submit(indices[:mid],start)
            submit(indices[mid:],start+mid)
            return
        for index,value in zip(indices,batch_rows(reply,start,len(indices),width)):
            require(rows[index] is None)
            rows[index] = value
    offset = 0
    for group in groups(documents):
        submit(group,offset)
        offset += len(group)
    require(all(rows))
    return rows


LIMIT = 8192


def counts(worker,documents):
    sizes = []
    for index,text in enumerate(documents):
        require(0<len(text.encode())<=262144)
        raw = json.dumps(dict(index=index,measure=text),ensure_ascii=False).encode()+b"\n"
        require(len(raw)<=MAX_FRAME)
        reply = worker.exchange(raw)
        require(type(reply) is dict and set(reply)=={"index","tokens","limit"})
        require(all(type(x) is int for x in reply.values()))
        require(reply["index"]==index and reply["limit"]==LIMIT and 0<reply["tokens"]<=1048576)
        sizes.append(reply["tokens"])
    return tuple(sizes)


def measure(check,encoder,documents):
    check()
    with Channel(command(encoder),check) as worker:
        sizes = counts(worker,documents)
        require(worker.exchange(b'{"done":true}\n')=={"done":True})
    check()
    return sizes


def encode(check, encoder, documents, queries, *, batch=False):
    width, _, prefix = ENCODERS[encoder]
    rows = []
    check()
    with Channel(command(encoder),check) as worker:
        if documents and max(counts(worker,documents))>LIMIT:
            raise InputLimit("encoder token window exceeded. Use mode=literal for text.")
        if batch and documents:
            rows = batch_documents(worker,documents,width)
            documents = ()
        boundary = len(rows) if batch else len(documents)
        for query, texts in ((False,documents),(True,queries)):
            for text in texts:
                check()
                require(0 < len(text.encode()) <= (4096 if query else 262144))
                request = dict(index=len(rows),text=text,prefix=prefix if query else "")
                raw = json.dumps(request,ensure_ascii=False).encode()+b"\n"
                require(len(raw)<=MAX_FRAME)
                rows.append(vector(worker.exchange(raw),len(rows),width))
        require(worker.exchange(b'{"done":true}\n')=={"done":True})
    check()
    return tuple(rows[:boundary]),tuple(rows[boundary:])
