"""Opt-in decisions for Java declarations and direct invocations."""
import hashlib
import json
import re

from caller_evidence import Unavailable
from compact import require

FIELDS = {
    "intent": dict(type="string", enum=["declaration","callers"],
                   description="Ask for a declaration (omit scope) or direct calls. Clarify ambiguous choices first."),
    "selection": dict(type="string", pattern="^[0-9a-f]{64}$",
                      description="Repeat the original intent and filters with a chosen selection, without the choice cursor."),
}


def validate(args):
    if "intent" in args:
        require(args["intent"] in FIELDS["intent"]["enum"])
        require(args["intent"] != "declaration" or "scope" not in args)
    if "selection" in args:
        require("intent" in args and re.fullmatch("[0-9a-f]{64}",args["selection"]))


def digest(data):
    return hashlib.sha256(json.dumps(data, sort_keys=True, separators=(",",":")).encode()).hexdigest()


def choose(options, args, root, info, native, *, force=False):
    """Bind each choice to the full confirmed inventory before any pagination."""
    requested = args.get("selection")
    if len(options) > 1 or force:
        filters = {k:v for k,v in args.items() if k not in ("selection","cursor")}
        seed = digest(["choice-v1",root,info,native,filters,options])
        choices = []
        for row in options:
            token = digest([seed,row["id"]])
            if token == requested:
                return [row]
            choices.append(dict(row,selection=token))
        if requested is None:
            return choices
    if requested is not None:
        raise Unavailable("invalid_selection")
    return options


def decide(page):
    """Status and counts cover the walk. Citation permission covers this page."""
    if page["status"] == "ambiguous":
        page["decision"] = "clarify"
    elif page["status"] == "declaration":
        page["decision"] = "cite_declaration"
    elif page.get("sites"):
        for row in page["sites"]:
            require(isinstance(row["proof"],str) and row["proof"].strip())
        page["decision"] = "cite_call"
    else:
        page["decision"] = "abstain"
        if page["truncated"]:
            return
        if "extraction.incomplete" in page.get("diagnostics",[]):
            page["next"] = "Check index completeness and refresh before retrying."
        elif page["status"] == "no_target":
            page["next"] = "Check indexed owner, signature and declaration coordinates against source."
        elif "lookup.scope_mismatch" in page.get("diagnostics",[]):
            page["next"] = "Check caller scope before widening the search."
        else:
            page["next"] = "Inspect source for unverified leads. No proven call on this page."
