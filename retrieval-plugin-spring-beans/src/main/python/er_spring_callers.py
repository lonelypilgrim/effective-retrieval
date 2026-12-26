"""Spring MVC retrieval hints from a verified Java file prefix, never answer evidence."""
import re
from er_spring_routes import Hint, _CLASS

_TOKEN=re.compile(r'''//[^\n]*|/\*.*?\*/|"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'|["']|/\*|\*/''',re.S)
_MAPPING=re.compile(r'@(Request|Get|Post|Put|Patch|Delete)Mapping(?:\(\s*"(\/[a-zA-Z0-9_./{}-]*|)"\s*\))?')
_HEAD=re.compile(r'public [\w$.,<>?\[\]]+(?: [\w$.,<>?\[\]]+)*? [\w$]+ *\([^;{}]*\)\s*\{',re.ASCII)


def masked(lines):
    text='\n'.join(lines)
    if '"""' in text or '\\u' in text:
        return []
    def blank(m):
        token=m[0]
        if token in ('/*','*/','"',"'"):
            raise ValueError
        return re.sub(r'[^\n]',' ',token)
    try:
        return _TOKEN.sub(blank,text).split('\n')
    except ValueError:
        return []


def annotations(lines,code,start,controller):
    """Consume the entire adjacent annotation block, including blank/comment rows."""
    seen=set()
    mapping=None
    i=start-1
    allowed={'RestController','Controller','Tag','ExposesResourceFor'} if controller else {'Operation','ResponseStatus'}
    while i>=0:
        row=code[i].strip()
        if row and not row.startswith('@'):
            if not row.endswith((';','{','}')):
                return None
            break
        if row:
            match=_MAPPING.fullmatch(lines[i].strip())
            if match:
                if mapping or (match[1]=='Request')!=controller:
                    return None
                mapping=(match[1],match[2] or '',i+1)
            else:
                extra=re.fullmatch(r'@(\w+)(?:\([^@;{}()]*\))?',row)
                if not extra or (extra[1] in ('Controller','RestController') and '(' in row) or extra[1] not in allowed or extra[1] in seen:
                    return None
                seen.add(extra[1])
        i-=1
    if controller:
        if len(seen & {'Controller','RestController'})!=1:
            return None
        return mapping or ('','',None)
    return mapping


_RESERVED=set("""abstract assert boolean break byte case catch char class const continue default
do double else enum extends final finally float for goto if implements import instanceof int
interface long native new package private protected public return short static strictfp
switch synchronized throw throws transient try void volatile while true false null _""".split())
_CONTROL=re.compile(r'(?<![\w$])(?:if|else|while|for|switch|do|try|catch|finally|synchronized)(?![\w$])',re.ASCII)


def receiver(before):
    match=re.search(r'(?<![\w$])([A-Za-z_$][\w$]*)$',before,re.ASCII)
    return match and match[1] not in _RESERVED


def balanced(statement):
    depth=0
    for char in statement:
        depth+=(char=='(')-(char==')')
        if depth<0:
            return False
    return depth==0


def routes(lines,hits,method):
    code=masked(lines)
    prefix=None
    depth=0
    header=[]
    active=None
    found=[]
    pending=[]
    statement=[]
    for i,row in enumerate(code):
        text=row.strip()
        if prefix is None:
            if _CLASS.fullmatch(text):
                prefix=annotations(lines,code,i,True)
                if not prefix:
                    return []
                depth=1
            elif '{' in text or '}' in text:
                return []
            continue
        if depth==0:
            if text:
                return []
            continue
        if depth==1:
            if text.startswith('public '):
                header=[]
            if header or text.startswith('public '):
                header.append(text)
                if '{' in text:
                    first=i-len(header)+1
                    signature=' '.join(' '.join(header).split())
                    if _HEAD.fullmatch(signature) and balanced(signature):
                        mapping=annotations(lines,code,first,False)
                        if mapping:
                            verb,suffix,n=mapping
                            route=prefix[1].rstrip('/')+suffix
                            if route and len(route)<=512 and '..' not in route and '//' not in route:
                                active=(verb.upper(),route,prefix[2],n,first+1)
                    header=[]
                elif ';' in text:
                    header=[]
        elif depth==2 and active:
            if '{' in text or '}' in text:
                statement=[]
            else:
                statement.append((i+1,row))
                if ';' in text:
                    body='\n'.join(line for _,line in statement)
                    if (text.endswith(';') and body.count(';')==1 and balanced(body)
                            and not _CONTROL.search(body) and '->' not in body and '::' not in body):
                        for n,line in statement:
                            if n not in hits or hits[n]!=lines[n-1]:
                                continue
                            marker='.'+method+'('
                            if line.count(marker)==1:
                                before=body.split(marker,1)[0].rstrip()
                                if body.count(marker)==1 and receiver(before):
                                    pending.append(Hint(*active,n))
                    statement=[]
        for c in text:
            depth+=(c=='{')-(c=='}')
            if depth<0:
                return []
            if depth==1 and c=='}':
                if active and text=='}':
                    found.extend(pending)
                active=None
                pending=[]
                statement=[]
    return found
