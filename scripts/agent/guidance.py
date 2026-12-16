"""Optional first-action instructions for the local ER companion."""
DESCRIPTION = ("Find a definition, file, matching line or code by behavior. Pass query. "
               "Returns paths and available lines. Check ambiguous results and description leads in source.")
EXAMPLES = (
    {"query": "InvoiceService"},
    {"query": "InvoiceService.java", "mode": "file"},
    {"query": "invoice.save()", "mode": "literal"},
    {"query": "retry failed payments", "mode": "description"},
)
GUIDE = """For an indexed code location, start with er_lookup. Give the smallest distinctive query.
Definition {"query":"InvoiceService"}
Filename {"query":"InvoiceService.java","mode":"file"}
Exact text {"query":"invoice.save()","mode":"literal"}
Behavior {"query":"retry failed payments","mode":"description"}
Confirm leads by reading the source. If you already have the file and line, read directly.
Use find for exhaustive path lists and grep for exhaustive text matches or incomplete coverage.
For unrelated questions, answer directly."""


TASK_GUIDE = """For a definition use er_lookup {"query":"Invoice"}.
For direct Java calls use find_callers {"name":"save","owner":"Invoice"}. Add scope=tests for tests.
Check the source. Coverage may be incomplete. Use grep for exhaustive text and read known locations."""

_FIELDS = {"er_lookup": ("query", "mode"), "find_callers": ("name", "owner", "scope", "callerFocus")}


def minimal_tools(tools):
    descriptions = {
        "er_lookup": "Locate files, definitions, text or behavior leads. Verify in source.",
        "find_callers": "Find direct Java calls to a method. Static coverage can be incomplete.",
    }
    result = []
    for tool in tools:
        name = tool["name"]
        if name in _FIELDS:
            schema = tool["inputSchema"]
            fields = {k: schema["properties"][k] for k in _FIELDS[name]}
            result.append(dict(name=name, description=descriptions[name],
                               inputSchema=dict(schema, properties=fields)))
    return result


def allowed(name, args):
    from callers import validate
    from lookup_service import request

    if name not in _FIELDS or not isinstance(args, dict) or args.keys() - set(_FIELDS[name]):
        return False
    try:
        if name == "er_lookup":
            request(args)
        else:
            validate({k:v for k,v in args.items() if k != "callerFocus"})
        return True
    except (KeyError, ValueError, TypeError):
        return False


def minimal_page(name, page):
    """Preserve evidence and omissions. A new full session can follow advanced advice."""
    from lookup_service import encode

    if (page["status"] not in ("ambiguous", "incomplete", "error", "no_target", "no_verified_sites",
                               "empty", "no_candidates")
            and not any(page.get(key) for key in ("cursor", "fileCursor", "truncated", "recovery"))):
        return page
    reply = dict(page)
    reply.pop("next", None)
    if "recovery" in reply:
        reply["recovery"] = {"cause": reply["recovery"]["cause"]}
    budget = 4096 if name == "er_lookup" else 8192
    for hint in ("Restart without --minimal-tools for full controls.", "Restart full."):
        candidate = dict(reply, next=hint)
        if len(encode(candidate).encode()) <= budget:
            return candidate
    return reply


CALLER_DESCRIPTION = ("Who calls this Java method? Give its name. Check direct invocations and tests. "
                      "Clarify overloads. Static coverage may be incomplete.")


def present(tools,wording,first):
    if wording:
        tools = [dict(t,description=CALLER_DESCRIPTION) if t["name"]=="find_callers" else t for t in tools]
    if first:
        tools = sorted(tools,key=lambda t:t["name"]!="find_callers")
    return tools
