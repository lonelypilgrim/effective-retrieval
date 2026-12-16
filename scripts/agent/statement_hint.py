"""Bounded source leads only. No project identifiers, labels or model scores."""
import re

from caller_evidence import strip_noise
from compact import plain, require
from lookup_service import encode

WORDS = re.compile(r"[A-Z]+(?=[A-Z][a-z]|[^A-Za-z]|$)|[A-Z]?[a-z]+|[A-Z]+")
ACTION = (
    "clear empty purge", "remove delete discard drop erase", "add insert append",
    "restore reinstate recover", "replace overwrite set", "fetch get retrieve obtain acquire",
    "release free unlock", "close shut", "clone duplicate copy", "notify inform signal fire",
    "check validate verify", "convert transform map", "compare match equal", "cache store save",
    "read load", "write output", "draw paint render", "translate shift move", "reset rewind",
    "collect gather capture", "start begin launch", "stop finish end", "lock obtain acquire",
    "unregister detach remove", "register attach add", "log record mark", "send emit publish")
OBJECT = (
    "item element entry", "argument parameter arg", "array arr", "buffer buf",
    "clock timer stopwatch", "stream input output", "observer listener subscriber",
    "source input", "exception error failure", "offset position index", "collection list set",
    "image bitmap", "cache cached", "state status", "document doc", "message text string",
    "matcher match", "location position", "stack deque")
SKIP = set("the a an for from when while that once by in and to or is its on of at after before "
           "with as our this into during it do we where are part just have has been".split())
BLOCK = set("not never no except unless without if otherwise else only either neither nor".split())
CALL = re.compile(r"(?<![\w$])([\w$]+)\s*\(")
RECEIVER = re.compile(r"([\w$]+(?:\s*\(\s*\))?(?:\s*\.\s*[\w$]+(?:\s*\(\s*\))?)*)\s*\.\s*$")


def stem(word):
    word = word.lower()
    if word in ("writing","written","writes"):
        return "write"
    if len(word)>5 and word.endswith("ing"):
        return word[:-3]
    if len(word)>4 and word.endswith("ies"):
        return word[:-3]+"y"
    if len(word)>3 and word.endswith("s") and not word.endswith("ss"):
        return word[:-1]
    return word


def tokens(text):
    return {stem(w) for w in WORDS.findall(text)}


def expand(word,groups):
    return {word}.union(*(tokens(g) for g in groups if word in tokens(g)))


def role(line,verb,noun,context):
    if (not line.endswith(";") or line.count(";")!=1 or any(c in line for c in "{}?:")
            or re.search(r"\b(if|while|for|switch|case|else|catch|assert)\b|&&|\|\|",line)):
        return None
    pairs, stack = {}, []
    for i,c in enumerate(line):
        if c=="(":
            stack.append(i)
        elif c==")":
            if not stack:
                return None
            pairs[stack.pop()] = i
    if stack:
        return None
    hits = []
    for call in CALL.finditer(line):
        operation = call[1]
        action = WORDS.findall(operation)
        if not action or stem(action[0]) not in expand(verb,ACTION):
            continue
        prefix = line[:call.start()]
        receiver = RECEIVER.search(prefix)
        rec = tokens(receiver[1]) if receiver else set()
        arg = tokens(line[call.end():pairs[call.end()-1]])
        objects = expand(noun,OBJECT)
        position = "receiver" if rec & objects else "argument" if arg & objects else None
        if not position:
            continue
        if noun=="lock":
            direction = context & {"read","write"}
            if direction and (rec|arg)&{"read","write"}!=direction:
                continue
        hits.append((operation,position))
    return hits[0] if len(hits)==1 else None


def locate(name,first,body,question):
    if len(body)>262144 or len(question)>1024 or "\\u" in body or '"""' in body:
        return None
    words = re.findall("[a-z]+",question.lower())
    if words[:3]==["where","do","we"]:
        words = words[3:]
    if len(words)<3 or BLOCK.intersection(words):
        return None
    verb = stem(words.pop(0))
    if words[0] in ("the","a","an"):
        words.pop(0)
    noun = stem(words.pop(0))
    context = {stem(w) for w in words if w not in SKIP}-{noun,verb}
    code = strip_noise(body)
    # Local types, lambdas and anonymous implementations can contain another method.
    if "->" in code or re.search(r"\b(class|interface|record|enum)\s+[\w$]",code):
        return None
    for block in code.split("{")[:-1]:
        if re.search(r"\bnew\b",block.rsplit(";",1)[-1]):
            return None
    if not context or not context & tokens(name+" "+code):
        return None
    guarded = []
    hits = []
    previous = ""
    for i,raw in enumerate(code.split("\n")):
        line = raw.strip()
        if 0<len(line)<=640 and not re.match(r"^(?:if|while|for)\b.*\)$|^else$",previous):
            match = role(line,verb,noun,context)
            if match:
                hits.append(dict(line=first+i,operation=match[0],role=match[1],guard=any(guarded),
                                 confidence="HEURISTIC"))
        guard = bool(re.search(r"\b(if|else|for|while|catch|switch)\b",line))
        for char in line:
            if char=="{":
                guarded.append(guard)
            elif char=="}" and guarded:
                guarded.pop()
        if line:
            previous = line
    return hits[0] if len(hits)==1 else None


def decorate(reply,items,q,limit):
    lookup = {d.id:d for d in items}
    for row in reply["rows"]:
        doc = lookup[row["id"]]
        source = doc.text.split("\n",2)[2]
        clean = strip_noise(source)
        if '"""' in source or "\\u" in source or "{" not in clean:
            continue
        header,_,tail = clean.partition("{")
        body,close,suffix = tail.rpartition("}")
        if not close or suffix.strip() or doc.name+"(" not in "".join(header.split()):
            continue
        depth = 0
        for c in body:
            depth += (c=="{")-(c=="}")
            if depth<0:
                break
        if depth:
            continue
        hint = locate(doc.name,doc.start+header.count("\n"),body,q)
        if hint:
            n = hint["line"]
            require(doc.start<=n<=doc.end)
            lines = source.split("\n")
            physical = lines[n-doc.start]
            # The source projection strips trailing whitespace on its last line.
            if n-doc.start==len(lines)-1 or plain(physical)!=physical:
                continue
            row["statement"] = dict(hint,source=physical)
            if len(encode(reply).encode())>limit:
                del row["statement"]
                row["statementClipped"] = True
                if len(encode(reply).encode())>limit:
                    del row["statementClipped"]
    return reply
