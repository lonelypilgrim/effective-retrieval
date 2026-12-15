"""Opt-in compact view of a local indexed ER search. Uses the existing MCP protocol."""
import argparse
from dataclasses import dataclass
import os
import re
from pathlib import Path
import stat
import sys
import unicodedata

from agent_transport import ERService
from agent_rows import flatten_grouped, has_grouped_rows, merge_flat_row

PAGE_SIZE = 10
MAX_PAGES = 4
MAX_PREVIEW_BYTES = 2 * 1024 * 1024


@dataclass(frozen=True)
class Result:
    text: str
    status: str
    wire_bytes: int


def require(ok):
    if not ok:
        raise ValueError("inconsistent search evidence")


def plain(text, length=None):
    """Do not let control characters in filenames or snippets forge additional output lines."""
    cleaned = "".join(c if unicodedata.category(c)[0] != "C" and c not in "\u2028\u2029"
                      else ascii(c)[1:-1] for c in text)
    if length and len(cleaned) > length:
        return cleaned[:length - 1] + "…"
    return cleaned


def bounded_file(root, path, maximum):
    """Read a bounded prefix. Open each path component without following symbolic links."""
    if not path or any(part in ("", ".", "..") for part in path.split("/")):
        return None
    parts = path.split("/")
    directory = os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW
    try:
        fd = os.open(root, directory)
        try:
            for part in parts[:-1]:
                child = os.open(part, directory, dir_fd=fd)
                os.close(fd)
                fd = child
            before = os.stat(parts[-1], dir_fd=fd, follow_symlinks=False)
            if not stat.S_ISREG(before.st_mode) or before.st_nlink != 1:
                return None
            flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
            leaf = os.open(parts[-1], flags, dir_fd=fd)
            try:
                info = os.fstat(leaf)
                if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not os.path.samestat(before, info):
                    return None
                with os.fdopen(leaf, "rb", closefd=False) as stream:
                    return stream.read(maximum + 1)
            finally:
                os.close(leaf)
        finally:
            os.close(fd)
    except (OSError, ValueError):
        return None


def source_lines(root, path, wanted):
    if not wanted:
        return {}
    data = bounded_file(root, path, MAX_PREVIEW_BYTES)
    if data is None:
        return {}
    if b"\x00" in data:
        return {}
    if len(data) > MAX_PREVIEW_BYTES:
        data = data[:MAX_PREVIEW_BYTES].rpartition(b"\n")[0]
    lines = data.split(b"\n")
    return {n: lines[n-1]
            for n in wanted if n <= len(lines) and (n < len(lines) or lines[-1])}


def previews(root, path, wanted):
    return {n: plain(line[:512].decode("utf-8", errors="replace").strip(), 120)
            for n, line in source_lines(root, path, wanted).items()}


class IndexUnavailable(ValueError):
    pass


def decode(payload, generation):
    require(isinstance(payload, dict) and not payload.get("error"))
    bounded = "truncation" in payload
    meta = payload.get("truncation", {})
    require(isinstance(meta, dict))
    dropped = meta.get("droppedResults", 0)
    require(type(dropped) is int and dropped >= 0)
    if "result" in payload:
        require(bounded and "data" not in payload and not has_grouped_rows(payload))
    page = payload.get("result", payload)
    require(isinstance(page, dict) and page.get("generationId") == generation)
    diagnostics = page.get("diagnostics", [])
    require(isinstance(diagnostics, list) and all(isinstance(d, str) for d in diagnostics))
    require(not {"search.invalid_cursor", "search.stale_cursor",
                 "search.cursor_parameter_mismatch"}.intersection(diagnostics))
    for code in ("retrieval.not_indexed", "retrieval.stale_generation"):
        if code in diagnostics:
            raise IndexUnavailable(code)
    require(type(page.get("truncated", False)) is bool and type(page.get("noExactMatch", False)) is bool)
    withheld = bounded and dropped > 0 and page.get("truncated") is True
    info = page.get("pageInfo")
    require(isinstance(info, dict) or (bounded and "pageInfo" not in page))
    if has_grouped_rows(page):
        rows = [row for row, _, _ in flatten_grouped(page)]
    elif "data" in page:
        defaults = page.get("dataDefaults", {})
        require(isinstance(defaults, dict) and isinstance(page["data"], list))
        require(all(isinstance(row, dict) for row in page["data"]))
        rows = [merge_flat_row(defaults, row) for row in page["data"]]
    else:
        require(withheld or (not bounded and info.get("returned") == 0))
        rows = []
    skipped = (not rows and not bounded and page.get("truncated") is True
               and "RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY" in diagnostics)
    cursor = None
    if info is not None:
        require(type(info.get("returned")) is int and info["returned"] == len(rows))
        require(type(info.get("hasMore")) is bool)
        cursor = info.get("cursor")
        if withheld:
            require(info["hasMore"] and cursor is None)
        elif info["hasMore"] or (skipped and cursor is not None):
            require((rows or skipped) and isinstance(cursor, str) and re.fullmatch(r"[a-zA-Z0-9_-]+", cursor))
            if not info["hasMore"]:
                cursor = None
        else:
            require(cursor is None)
    require("hits" not in page and (not bounded or rows or withheld))
    return rows, diagnostics, cursor, bounded or bool(page.get("truncated")), bool(page.get("noExactMatch")), skipped


def render(groups, root, status, diagnostics, clipped, cursor, skipped):
    out = []
    if status == "refused":
        out.append("Request refused. Shorten or correct the query.")
    elif status == "incomplete":
        if "retrieval.bm25_suppressed" in diagnostics:
            out.append("Low-confidence candidates withheld. Try a more specific symbol.")
        elif not skipped:
            out.append("Incomplete results. Narrow the query.")
    elif status == "empty":
        out.append("No indexed matches.")
    else:
        if status == "leads":
            out.append("Candidates only, no exact match.")
        out.append("Indexed lines · working-tree previews unverified")
    if skipped:
        out.append(f"Skipped {skipped} oversized match(es). Request a larger maxResponseSize via search_artifacts to inspect.")
    for code in sorted(diagnostics):
        if code.startswith(("search.", "retrieval.", "filter.", "query_bound.")):
            out.append(plain(code))
    for path, rows in groups.items():
        out.append(plain(path) if path else "[path unavailable]")
        current = previews(root, path, {start for start, *_ in rows if start})
        for start, end, rank, name in rows:
            span = str(start or "?")
            if end and end != start:
                span += f"-{end}"
            snippet = current.get(start) or "[preview unavailable]"
            out.append(f"  {span}: #{rank} {plain(name, 90)} | {snippet}")
    if cursor:
        out.append(f"More matches. Repeat with --cursor={cursor}")
    elif clipped and groups:
        out.append("Response clipped without a cursor. Narrow the query.")
    return "\n".join(out) + "\n"


def search(service, root, generation, query, *, pages=1, cursor=None):
    require(generation and 1 <= pages <= MAX_PAGES)
    groups, seen_ids, cursors, diagnostics = {}, set(), set(), set()
    wire_bytes, clipped, leads = 0, False, False
    previous_rank = skipped_count = 0
    require(cursor is None or re.fullmatch(r"[a-zA-Z0-9_-]+", cursor))
    for _ in range(pages):
        cursors.add(cursor)
        payload, _, wire = service.search(query, max_results=PAGE_SIZE, subject_anchor=None,
                                          group_by="file", cursor=cursor)
        wire_bytes += len(wire.encode())
        rows, codes, cursor, bounded, approximate, skipped = decode(payload, generation)
        skipped_count += int(skipped)
        require(cursor is None or cursor not in cursors)
        diagnostics.update(codes)
        leads |= approximate
        clipped = bounded
        for row in rows:
            identity, rank = row.get("id"), row.get("rank")
            require(isinstance(identity, str) and identity and identity not in seen_ids)
            require(type(rank) is int and rank > previous_rank)
            previous_rank = rank
            seen_ids.add(identity)
            loc = row.get("location", {})
            require(isinstance(loc, dict))
            path, start, end = loc.get("path"), loc.get("startLine"), loc.get("endLine")
            require(path is None or isinstance(path, str))
            require(start is None or (type(start) is int and start > 0))
            require(end is None or (type(end) is int and start and end >= start))
            name = row.get("name") or identity
            require(isinstance(name, str))
            groups.setdefault(path, []).append((start, end, rank, name))
        if not cursor:
            break
    if any(code.startswith("search.invalid_") or code in ("search.query_ceiling_exceeded",
            "search.empty_query_no_enumeration") for code in diagnostics):
        require(not groups)
        status = "refused"
    elif not groups:
        limited = clipped or "retrieval.bm25_suppressed" in diagnostics or any(
            code.startswith("query_bound.") for code in diagnostics)
        status = "incomplete" if limited else "empty"
    else:
        status = "leads" if leads else "rows"
    return Result(render(groups, root, status, diagnostics, clipped, cursor, skipped_count), status, wire_bytes)


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("query")
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--pages", type=int, choices=range(1, MAX_PAGES + 1), default=1)
    parser.add_argument("--cursor")
    args = parser.parse_args(argv)
    root = args.root.resolve()
    service = ERService(jar=str(args.jar.resolve()), heap="2g")
    try:
        binding, _ = service.bind(str(root))
        generation = binding.get("artifactGenerationId")
        if (binding.get("state") != "SUCCEEDED" or binding.get("freshness") != "FRESH"
                or binding.get("projectRoot") != str(root)
                or not generation or binding.get("graphGenerationId") != generation):
            print("Index unavailable or stale. Check the root and refresh the index.", file=sys.stderr)
            return 3
        result = search(service, root, generation, args.query, pages=args.pages, cursor=args.cursor)
        output = sys.stderr if result.status == "incomplete" else sys.stdout
        output.write(result.text)
        return {"refused": 2, "incomplete": 3}.get(result.status, 0)
    except IndexUnavailable as exc:
        print(f"Index unavailable ({exc}). Check the root and refresh the index.", file=sys.stderr)
        return 3
    except (OSError, ValueError, TypeError, RuntimeError, TimeoutError, KeyError, AttributeError):
        print("Search incomplete. Check the local JAR, index and cursor.", file=sys.stderr)
        return 3
    finally:
        service.stop()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
