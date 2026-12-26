"""Conservative Spring MVC *hints* for a local agent, never indexed facts."""
from dataclasses import dataclass
import re

_PATH=r'/[A-Za-z0-9_./{}-]*'
_CLASS=re.compile(r'(?:public\s+)?(?:final\s+)?class\s+[A-Za-z_$][\w$]*\s*\{')
_METHOD=re.compile(r'public\s+[^;{}=]+\([^;{}]*\)\s*\{')
_STRING=re.compile(r'''"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|//.*''')


@dataclass(frozen=True, order=True)
class Hint:
    verb: str
    route: str
    prefix: int | None
    mapping: int
    handler: int
    call: int


def _code(raw):
    if any(x in raw for x in ('/*','*/','"""','\\u')):
        raise ValueError('unsupported lexical context')
    line=_STRING.sub(' ',raw).strip()
    if '"' in line or "'" in line:
        raise ValueError('unterminated literal')
    return line


def invocation(line,method):
    """Require an entire single-line invocation, never a prefix or quoted example."""
    try:
        code=_code(line)
    except ValueError:
        return False
    if not re.search(r'[\w$]+\.'+re.escape(method)+r'\(',code) or not code.endswith(';'):
        return False
    depth=0
    for c in code:
        depth+=(c=='(')-(c==')')
        if depth<0:
            return False
    return depth==0


def _mapping(line):
    return re.fullmatch(r'@(Request|Get|Post|Put|Patch|Delete)Mapping(?:\(\s*"('+_PATH+r')"\s*\))?',line)


def routes(lines,hits):
    """One top-level controller. Only a closed, directly annotated method owns a hit."""
    prefix=None
    base=''
    controller=False
    depth=0
    entered=False
    active=None
    found=[]
    pending=[]
    for i,raw in enumerate(lines,1):
        code=_code(raw)
        line=raw.strip()
        if not entered:
            if code in ('@RestController','@Controller'):
                controller=True
            if 'Mapping' in code and '@' in code:
                match=_mapping(line)
                if not match or match[1]!='Request' or prefix is not None:
                    return []
                prefix,base=i,match[2] or ''
            if '{' in code:
                if not controller or not _CLASS.fullmatch(code):
                    return []
                entered=True
                depth=1
            continue
        if not depth:
            if code:
                return []
            continue
        if depth==1 and _METHOD.fullmatch(code) and i>1:
            mapping=_mapping(lines[i-2].strip())
            if mapping and mapping[1]!='Request':
                before=i-3
                while before>=0 and not _code(lines[before]):
                    before-=1
                if before>=0 and not _code(lines[before]).endswith(('{','}',';')):
                    return []
                route=base.rstrip('/')+(mapping[2] or '')
                if route and len(route)<=512 and '..' not in route and '//' not in route:
                    active=(mapping[1].upper(),route,prefix,i-1,i)
        if depth==2 and active and i in hits and not any(c in code for c in '{}'):
            pending.append(Hint(*active,i))
        for c in code:
            depth+=(c=='{')-(c=='}')
            if depth<0:
                return []
            if depth<2 and active and c=='}':
                found.extend(pending)
                pending=[]
                active=None
    return found
