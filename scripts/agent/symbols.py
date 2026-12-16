"""Opt-in lexical constraints on published Java method identities."""
import re

from compact import require
from lookup_service import encode
from caller_evidence import Unavailable

IDENT = r"[A-Za-z_$][\w$]*"
OWNER = rf"{IDENT}(?:\.{IDENT})*"
TOKEN = re.compile(rf"{IDENT}|\.\.\.|[.,<>\[\]?]| +")
RESERVED = set(("abstract assert break case catch class const continue default do else enum extends final "
                "finally for goto if implements import instanceof interface native new package private protected "
                "public return static strictfp super switch synchronized this throw throws transient try void "
                "volatile while true false null _").split())
PRIMITIVE = set("boolean byte char double float int long short".split())
FLAG = dict(type="boolean", enum=[True], description=(
    "Java methods only. Try Owner method Type or Owner.method(types). Confirm numbered choices. "
    "Use alone with mode=symbol for a declaration or on find_callers."))


def identifier(value):
    return re.fullmatch(IDENT,value) and value not in RESERVED


def types(text):
    """Split at outer commas only. Keep normalized tokens and the outer generic-free shape."""
    if not text.strip(" "):
        return []
    tokens = TOKEN.findall(text)
    require("".join(tokens)==text)
    tokens = [t for t in tokens if t.strip()]
    pos = 0

    def take(token):
        nonlocal pos
        if pos < len(tokens) and tokens[pos] == token:
            pos += 1
            return True
        return False

    def parse(depth):
        nonlocal pos
        require(depth <= 16 and pos < len(tokens) and identifier(tokens[pos]))
        start = pos
        primitive = tokens[pos] in PRIMITIVE
        pos += 1
        while take("."):
            require(not primitive and pos < len(tokens) and identifier(tokens[pos]) and tokens[pos] not in PRIMITIVE)
            pos += 1
        outer = tokens[start:pos]
        if take("<"):
            require(not primitive)
            while True:
                if not take("?") or take("extends") or take("super"):
                    parse(depth+1)
                if not take(","):
                    break
            require(take(">"))
        end = pos
        while take("["):
            require(take("]"))
        require(not depth or not primitive or end<pos)
        if not depth and take("..."):
            require(pos==len(tokens))
        return tokens[start:pos], outer+tokens[end:pos]

    result = [parse(0)]
    while take(","):
        result.append(parse(0))
    require(pos==len(tokens))
    return result


def parse(raw, operation, validate):
    require(raw.get("flexible") is True)
    args = dict(raw)
    del args["flexible"]
    lookup = operation=="er_lookup"
    if lookup:
        require(args.keys() <= {"query","mode","limit","maxBytes","selection","cursor"})
        require(args.pop("mode")=="symbol")
        limit,budget = args.pop("limit",5),args.pop("maxBytes",1200)
        require(type(limit) is int and 1<=limit<=20 and type(budget) is int and 1024<=budget<=32768)
        args.update(name=args.pop("query"),intent="declaration")
    else:
        require(operation=="find_callers")
        args.setdefault("intent","callers")
    text = args["name"]
    require(isinstance(text,str) and 0<len(text)<=(1024 if lookup else 2048)
            and text.isprintable() and text==text.strip())
    prefix,paren,suffix = text.partition("(")
    if paren:
        require(suffix.endswith(")") and "signature" not in args)
    parts = prefix.rstrip().split(" ",2)
    if len(parts)>1:
        owner,name = parts[:2]
    else:
        owner,_,name = prefix.rstrip().rpartition("#" if "#" in prefix else ".")
        require(owner or name==prefix.rstrip())
    if owner:
        require("owner" not in args and re.fullmatch(OWNER,owner))
        args["owner"]=owner
    if "owner" in args:
        require(isinstance(args["owner"],str) and all(identifier(s) and s not in PRIMITIVE
                                                       for s in args["owner"].split(".")))
    require(identifier(name) and name not in PRIMITIVE)
    args["name"] = name
    hint = None
    if len(parts)==3:
        require(not paren and "signature" not in args and parts[2].strip())
        hint = types(parts[2])
    elif paren:
        hint = types(suffix[:-1])
    elif "signature" in args:
        signature = args.pop("signature")
        require(isinstance(signature,str) and len(signature)<=2048 and signature.isprintable())
        head,sep,tail = signature.partition("(")
        require(head in ("",name) and sep and tail.endswith(")"))
        hint = types(tail[:-1])
    validate(args)
    if lookup:
        args.update(limit=limit,maxBytes=budget)
    return args,hint


def match(row, hint):
    if hint is None:
        return "exact"
    try:
        actual = types(row["signature"].split("(",1)[1][:-1])
    except ValueError:
        raise Unavailable("unsupported_signature") from None
    if len(actual)!=len(hint):
        return None
    strength = "exact"
    for (wanted,_),(full,outer) in zip(hint,actual):
        if wanted==full:
            continue
        if wanted!=outer:
            return None
        strength = "raw_type"
    return strength


def display(option, evidence, budget):
    line = evidence.sources[option["path"]][option["line"]-1]
    if len(line)>budget:
        raise Unavailable("increase_max_bytes")
    return dict(option,snippet=line,snippetClipped=False)


def choice_window(rows,evidence,offset,limit,budget):
    """Only materialize whole lines within the current window and byte budget."""
    result = list(rows)
    remaining = budget
    stop = offset
    for row in rows[offset:offset+limit]:
        line = evidence.sources[row["path"]][row["line"]-1]
        if len(line)>remaining:
            break
        choice = dict(row,snippet=line,snippetClipped=False)
        remaining -= len(encode(choice).encode())
        if remaining<0:
            break
        result[stop] = choice
        stop += 1
    return result,stop-offset
