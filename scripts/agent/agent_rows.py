"""Read ER's flat and file-grouped search rows without transport dependencies."""


def merge_flat_row(defaults, row):
    """The flat page's reconstruction, two levels.

    `location.coordinateSource` / `location.rangePrecision` can now be hoisted into
    `dataDefaults.location`, so a one-level `{...defaults, ...row}` would replace the row's
    `location` with its own (precision-less) map and lose them. `path`/lines are never hoisted.
    """
    m = dict(defaults)
    m.update(row)
    d_loc = defaults.get("location")
    if isinstance(d_loc, dict):
        loc = dict(d_loc)
        if isinstance(row.get("location"), dict):
            loc.update(row["location"])
        m["location"] = loc
    return m


#: Canonical key order of a reconstructed row (mirrors the Java
#: `GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER`). Keys not listed keep their served order after these.
CANONICAL_ROW_ORDER = (
    "id", "name", "qualifiedName", "kind", "module", "moduleSource", "location", "confidence",
    "matchPhase", "rank", "score", "evidenceAvailable", "contentMatchRole", "matchedTable",
    "contentSourceStatus", "matchedFields", "explanation", "matchedTokens", "rankExplanation",
    "members", "omittedMemberCount", "memberFollowupHandle", "seedSubjectId")
_LOCATION_ORDER = ("path", "startLine", "endLine", "rangePrecision", "coordinateSource")
_LIFTED = ("module", "moduleSource")


def _canonical(row):
    out = {k: row[k] for k in CANONICAL_ROW_ORDER if k in row}
    out.update({k: v for k, v in row.items() if k not in out})
    return out


def has_grouped_rows(page):
    """Detect the grouped carrier, including a malformed defaults-only result."""
    return any(key in page for key in ("files", "filesDefaults", "artifactDefaults"))


def _defaults(page, key):
    value = page.get(key, {})
    if not isinstance(value, dict):
        raise ValueError(f"grouped search {key} must be an object")
    return value


def flatten_grouped(page):
    """Return (restored row, file index, raw member) in global rank order.

    Retain the original member alongside the reconstructed row.
    """
    files = page.get("files")
    if "data" in page or "hits" in page or not isinstance(files, list):
        raise ValueError("grouped search requires a files array without a competing row array")
    file_defaults = _defaults(page, "filesDefaults")
    artifact_defaults = _defaults(page, "artifactDefaults")
    seen = set()
    rows = []
    for file_index, raw_file in enumerate(files):
        if not isinstance(raw_file, dict):
            raise ValueError("grouped search file must be an object")
        file = {**file_defaults, **raw_file}
        members = file.get("artifacts")
        if not isinstance(members, list) or not members:
            raise ValueError("grouped search file must have a nonempty artifacts array")
        if "path" in file and not isinstance(file["path"], str):
            raise ValueError("grouped search path must be a string when present")
        last_rank = 0
        for member in members:
            if not isinstance(member, dict):
                raise ValueError("grouped search member must be an object")
            row = {**artifact_defaults, **member}
            rank = row.get("rank")
            if type(rank) is not int or rank <= last_rank or rank in seen:
                raise ValueError("grouped search ranks must be positive, ascending within a file, and unique")
            if not isinstance(row.get("id"), str) or not row["id"]:
                raise ValueError("grouped search member must have an id")
            seen.add(rank)
            last_rank = rank
            for key in _LIFTED:
                if key in file:
                    row[key] = file[key]
            if "location" in row:
                raise ValueError("grouped search member has a nested location")
            location = {"path": file["path"]} if "path" in file else {}
            if "lines" in row:
                lines = row.pop("lines")
                if not isinstance(lines, list) or len(lines) != 2 or any(type(n) is not int for n in lines):
                    raise ValueError("grouped search lines must be an integer pair")
                location["startLine"], location["endLine"] = lines
            for key in _LOCATION_ORDER[1:]:
                if key in row:
                    value = row.pop(key)
                    expected_type = int if key in ("startLine", "endLine") else str
                    if type(value) is not expected_type:
                        raise ValueError(f"grouped search {key} must be {expected_type.__name__}")
                    location[key] = value
            if location:
                row["location"] = {key: location[key] for key in _LOCATION_ORDER if key in location}
            rows.append((_canonical(row), file_index, member))
    page_info = page.get("pageInfo", {})
    if not isinstance(page_info, dict):
        raise ValueError("grouped search pageInfo must be an object")
    returned = page_info.get("returned", len(rows))
    if type(returned) is not int or returned != len(rows):
        raise ValueError("grouped search returned count does not match its members")
    rows.sort(key=lambda entry: entry[0]["rank"])
    return rows
