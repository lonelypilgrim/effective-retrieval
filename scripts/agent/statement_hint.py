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


IDENT = r"[A-Za-z_$][\w$]*"
CHAIN = rf"{IDENT}(?:\s*\.\s*{IDENT})*"
INVOKE = re.compile(rf"(?:(?P<receiver>{CHAIN})\s*\.\s*)?(?P<op>{IDENT})\s*"
                    rf"\(\s*(?P<args>{IDENT}(?:\s*,\s*{IDENT})*)?\s*\)\s*;")
GUARD = re.compile(r"(?:else\s+)?(?:if|while)\s*\([^(){};]+\)\s*\{|else\s*\{"
                   r"|for\s*\([^(){};:]+:[^(){};:]+\)\s*\{")
CONTROL = re.compile(r"\b(if|while|for|else|switch|try|catch|finally|do|synchronized|case|assert)\b")


def locate_window(name,first,body,question):
    if len(body)>262144 or len(question)>1024 or "\\u" in body or '"""' in body:
        return None
    words = re.findall("[a-z]+",question.lower())
    if words[:3]==["where","do","we"]:
        words = words[3:]
    if len(words)<3 or (BLOCK|{"or","when","while","until","provided"}).intersection(words):
        return None
    verb = stem(words.pop(0))
    if words[0] in ("the","a","an"):
        words.pop(0)
    noun = stem(words.pop(0))
    qualifier = set()
    if noun in ("read","write") and words and stem(words[0])=="lock":
        qualifier = {noun}
        noun = stem(words.pop(0))
    context = {stem(w) for w in words if w not in SKIP}-{noun,verb}
    code = strip_noise(body)
    if ("->" in code or re.search(r"\b(class|interface|record|enum|new)\b",code)
            or not context or not context & tokens(name+" "+code)):
        return None
    actions,objects = expand(verb,ACTION),expand(noun,OBJECT)
    guard = []
    pending = []
    hit = None
    for number,raw in enumerate(code.split("\n"),first):
        line = raw.strip()
        if not line and not pending:
            continue
        if not pending and line and not line.strip("{} "):
            for char in line.replace(" ",""):
                if char=="{":
                    guard.append(False)
                elif guard:
                    guard.pop()
                else:
                    return None
            continue
        if not pending and line.startswith("}"):
            if not guard:
                return None
            guard.pop()
            line = line[1:].strip()
            if not line.startswith("else"):
                return None
        if not pending and GUARD.fullmatch(line):
            guard.append(True)
            continue
        if not line or CONTROL.search(line) or "{" in line or "}" in line:
            return None
        pending.append(raw)
        if len(pending)>4 or sum(map(len,pending))+len(pending)-1>640:
            return None
        if ";" not in line:
            continue
        text = "\n".join(pending)
        start = number-len(pending)+1
        pending.clear()
        if text.count(";")!=1 or not line.endswith(";"):
            return None
        # Any competing action in an unsupported expression makes uniqueness uncertain.
        calls = [c for c in CALL.finditer(text) if tokens(c[1]) & actions]
        if not calls:
            continue
        match = INVOKE.fullmatch(text.strip())
        if len(calls)!=1 or not match:
            return None
        op = match["op"]
        parts = WORDS.findall(op)
        if not parts or stem(parts[0]) not in actions:
            return None
        receiver = tokens((match["receiver"] or "").split(".")[-1])
        arguments = [tokens(arg) for arg in (match["args"] or "").split(",")]
        evidence = [part for part in [receiver,*arguments] if part & objects]
        if not evidence:
            continue
        if len(evidence)!=1:
            return None
        on_receiver = evidence[0] is receiver
        if noun=="lock":
            direction = qualifier | (context & {"read","write"})
            if direction and (len(direction)!=1 or evidence[0]&{"read","write"}!=direction):
                continue
        if hit:
            return None
        op_line = start+text.count("\n",0,calls[0].start())
        hit = dict(line=op_line,operation=op,role="receiver" if on_receiver else "argument",
                   guard=any(guard),confidence="HEURISTIC")
        if start!=number:
            hit["window"] = dict(start=start,end=number)
    return None if guard or pending else hit


def decorate(reply,items,q,limit,*,portable=False):
    locator = locate_window if portable else locate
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
        hint = locator(doc.name,doc.start+header.count("\n"),body,q)
        if hint:
            n = hint["line"]
            require(doc.start<=n<=doc.end)
            lines = source.split("\n")
            window = hint.get("window",{})
            a,b = window.get("start",n),window.get("end",n)
            if (portable and not doc.start+header.count("\n")<a<=n<=b<doc.end) or b-doc.start>=len(lines)-1:
                continue
            shown = lines[a-doc.start:b-doc.start+1]
            if any(plain(line)!=line for line in shown):
                continue
            if window:
                window["lines"] = shown
            row["statement"] = dict(hint,source=lines[n-doc.start])
            if len(encode(reply).encode())>limit:
                del row["statement"]
                row["statementClipped"] = True
                if len(encode(reply).encode())>limit:
                    del row["statementClipped"]
    return reply
