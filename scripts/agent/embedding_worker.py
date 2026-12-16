"""Private worker entry point, mounted only inside the disposable namespace."""
import http.client
import json
import math
import os
import socket
import subprocess
import sys
import time


def require(ok):
    if not ok:
        raise ValueError("encoder refused")


class InputLimit(ValueError):
    pass


def coderank():
    import torch
    from sentence_transformers import SentenceTransformer
    torch.set_num_threads(2)
    model = SentenceTransformer("/model",device="cpu",trust_remote_code=True,local_files_only=True)
    require(model.default_prompt_name is None and model.get_sentence_embedding_dimension()==768)

    def embed(texts,prefix):
        require(not prefix or prefix==model.prompts["query"])
        tokens = model.tokenizer([prefix+t for t in texts],truncation=False,padding=False).input_ids
        lengths = [len(seq) for seq in tokens]
        if max(lengths)>min(8192,model.max_seq_length):
            raise InputLimit()
        require(min(lengths)>0)
        if max(lengths)*len(texts)>8192:
            return None
        data = model.encode(texts,batch_size=len(texts),normalize_embeddings=True,
                            prompt_name="query" if prefix else None,
                            convert_to_numpy=True,show_progress_bar=False)
        require(data.shape==(len(texts),768))
        return list(zip(data.tolist(),lengths))
    return embed


def call(path, payload=None):
    conn = http.client.HTTPConnection("localhost")
    try:
        conn.sock = socket.socket(socket.AF_UNIX)
        conn.sock.settimeout(120)
        conn.sock.connect("/tmp/embed.sock")
        if payload is None:
            conn.request("GET",path)
            return conn.getresponse().status==200
        conn.request("POST",path,json.dumps(payload),{"Content-Type":"application/json"})
        response = conn.getresponse()
        require(response.status==200)
        raw = response.read(1048577)
        require(len(raw)<=1048576)
        return json.loads(raw)
    finally:
        conn.close()


def qwen():
    args = ["/binmodel/llama-server","-m","/weights.gguf","--offline","--device","none",
            "-ngl","0","-t","8","-tb","8","-np","1","-c","8192","-b","8192","-ub","8192",
            "--embedding","--pooling","last","--no-webui","--host","/tmp/embed.sock","--alias","local"]
    proc = subprocess.Popen(args,stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    start = time.monotonic()
    while not (os.path.exists("/tmp/embed.sock") and call("/health")):
        require(proc.poll() is None and time.monotonic()-start<90)
        time.sleep(.1)

    def embed(texts,prefix):
        prompts = [prefix+t for t in texts]
        lengths = []
        for text in prompts:
            tokens = call("/tokenize",dict(content=text,add_special=True,parse_special=True))["tokens"]
            if len(tokens)>8192:
                raise InputLimit()
            require(tokens and all(type(t) is int for t in tokens))
            lengths.append(len(tokens))
            if sum(lengths)>8192:
                return None
        result = call("/v1/embeddings",dict(model="local",input=prompts))
        require(result["usage"]["prompt_tokens"]==sum(lengths) and len(result["data"])==len(texts))
        rows = []
        for i,row in enumerate(result["data"]):
            require(type(row["index"]) is int and row["index"]==i)
            data = row["embedding"]
            require(len(data)==1024 and all(type(x) in (int,float) and math.isfinite(x) for x in data))
            size = math.sqrt(sum(x*x for x in data))
            require(size>0 and math.isfinite(size))
            rows.append(([x/size for x in data],lengths[i]))
        return rows
    return embed


def main():
    embed = {"qwen":qwen,"coderank":coderank}[sys.argv[1]]()
    for line in sys.stdin.buffer:
        request = json.loads(line)
        if request == {"done":True}:
            print(json.dumps(request),flush=True)
            break
        try:
            batch = "texts" in request
            texts = request["texts"] if batch else [request["text"]]
            require(1<=len(texts)<=16)
            rows = embed(texts,request.get("prefix",""))
        except InputLimit:
            print(json.dumps(dict(error="input_limit",index=request["index"])),flush=True)
            break
        if rows is None:
            result = dict(split=request["index"])
        else:
            result = [dict(index=request["index"]+i,vector=v,tokens=t) for i,(v,t) in enumerate(rows)]
            if not batch:
                result, = result
        print(json.dumps(result,allow_nan=False),flush=True)


if __name__=="__main__":
    main()
