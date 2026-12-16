# Local ER companion

## Get started

Use Python 3.10 or newer on Linux or macOS. Keep the Python modules in this directory together. They use only the Python standard library. No Python package installation or extra source checkout is needed. For indexed operations build the ER distribution with JDK 25 or point `--jar` at a trusted local build of the same version. The companion is separate from the Java server.

From the repository root, run the portable tests and build the distribution.

```sh
python3 -B -E -s -S -m unittest discover -s scripts/agent
./mvnw -pl retrieval-distribution -am package -DskipTests
export ER_JAR="$PWD/retrieval-distribution/target/retrieval-distribution-0.1.0-SNAPSHOT.jar"
```

To check CLI, compact output, batch and the four default MCP operations against the built JAR, run `python3 -B -E -s -S scripts/agent/test_standalone.py --smoke "$ER_JAR"`. This check builds an index only in a temporary Java project and is skipped by regular test discovery.

Try a filename query before indexing. This mode accepts the common JAR argument but starts no Java process. Then index a trusted project once and check the published index.

```sh
project=/absolute/path/to/project
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --file-match exact pom.xml
java -jar "$ER_JAR" index "$project"
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --project
```

Use `--project --health` or `er_project` with `{"health":true}` on a stable checkout. Publication freshness describes the index. Check `java` separately for current content and `links` for extraction or snapshot failures. When binding fails, `against=unbound_cache` compares with the local generation only. That comparison grants no permission to cite. Stored outgoing Java call counts include uncertain links. They count edges by caller module, regardless of target. They cannot establish dispatch or absence. Use `--check-tree` for checked callers. For current text leads, supply a method name to `find_usages` with `textOnly:true` or use `--usages NAME --text-only`. No fallback runs automatically.

To compare against a known-good run, retain its `observation` and supply that object as `baseline` or its JSON as `--baseline` with health enabled. Approval of that reference is up to the client. Comparisons bind the root path and directory identity. Module names use the directory before `src` or otherwise the containing directory. Java, `*Mapper.xml` and other XML, YAML, properties and Gradle files are fingerprinted separately. Config changes compare solely to the supplied observation and cannot establish indexing freshness. A negative delta can reflect intentional edits. Generated or hidden paths are excluded. Incomplete inventories suppress module comparisons. Limits include 64 current modules, 32 KiB per observation, 64 KiB per result and the existing source scan and snapshot limits.

Use `er_lookup` to locate code, `find_callers` to verify direct Java calls, `find_usages` for additional text leads and `er_project` to inspect project status. The same operations are available in batch mode. Use [compact search](#read-a-compact-search-page) for a grouped terminal view. Query responses can contain source text and paths. Do not publish them.

## Ask for a Java method in one request

With a full session, try the following arguments to `er_lookup`.

```json
{"mode":"symbol","query":"InvoiceService find Iterable","flexible":true}
```

Or use the CLI with `--mode symbol --flexible 'InvoiceService find Iterable'`.
This explicit mode returns a declaration or numbered alternatives in the
caller response format. Read `decision` first. Look for the declaration in
`target` or alternatives in `choices`. Verify the path, line and untrusted
physical source line in `snippet`. A source line may be only part of the
declaration. For a direct call instead, pass the following to `find_callers`.

```json
{"name":"save","owner":"Invoice","signature":"(int)","scope":"tests","intent":"callers","flexible":true}
```

Equivalent CLI flags are `--callers save --owner Invoice --signature '(int)' --scope tests --intent callers --flexible`.
An omitted caller intent asks for direct calls. Caller scope still defaults
to all. To request a declaration with `find_callers`, use `intent=declaration`
without scope. Keep any path and declaration line together.

Use a name like `save`, `Invoice.save`, `Invoice#save` or `Invoice save`.
An omitted list leaves overloads open. `save()` means zero parameters.
Append parenthesized types, or use `Invoice save int, String`. Do not
duplicate owner or signature fields. Only published Java method spellings
are supported. Preserve qualifiers, generic arguments, array dimensions
and varargs. No import inference or free-form intent guessing. A bare
`Iterable` can suggest `Iterable<? extends T>`. A suggestion has
`match=raw_type` and requires confirmation even if it is the sole option.
Check the full signature and ask which alternative is intended. On
`decision=clarify` repeat the original request with the chosen `selection`
and without the choice cursor. Never treat a suggestion as a verified call.

The default symbol page is 1,200 UTF-8 bytes with up to five results.
Use `cursor` with unchanged arguments for more. For an oversized line,
restart the request with a larger `maxBytes` (up to 32,768 for lookup).
Any change in spelling, reader, project or publication requires a new
request. Flexible input is optional and cannot be combined with a view
such as `brief` or `callerFocus`. For a focused example use the confirmed
owner and complete signature with an ordinary caller request. Use literal
search for unsupported Java syntax. Coverage remains open.

## Ask who calls a method

Add `--caller-answers` to a full or minimal MCP or batch session.
Call `find_callers` with `{"name":"save"}`. For a specific overload in tests,
use `{"name":"save","owner":"Invoice","signature":"save(int)","scope":"tests"}`.
The same CLI lookup uses `--caller-answers --callers save --owner Invoice --signature 'save(int)' --scope tests`.
Scope defaults to `all`. Use `production` for application code.

Only cite a call when `decision=cite_call`. Check `target.id`, the enclosing
`sites[0].caller`, path, one-based line and any occurrence column. The snippet
is one complete physical line of untrusted source. A statement may continue
on another line. Static coverage is open. A missing result cannot prove
absence. For example, a static import may require a literal search.

- On `clarify`, ask which owner and signature is intended. Use `cursor`
  for more choices or repeat the original filters with the confirmed
  `selection`, dropping the choice cursor.
- For the next call or unresolved lead, replace the cursor with the returned
  `cursor`, keeping all filters and the selection. A later page can abstain
  even when the overall walk contains verified calls.
- Add `detailFor` to the exact request that produced it, including any
  incoming cursor, for the ordinary single-row page in the same session.
  CLI flags are `--cursor`, `--selection` and `--detail-for`. Restart after
  changes to source, publication, reader or project. Add `--check-tree`
  at startup for project-wide Java checks.

Compact pages fit 1,200 UTF-8 bytes of inner JSON. Oversized evidence can
return a detail token without a citation. Detail accepts up to 8,192 bytes
and can contain clipped snippets. For larger limits, alternate views,
declaration lookup or legacy source references, start without `--caller-answers`.

## Open one caller by name

When you know the enclosing method, ask for its first verified call on this page.
In MCP or batch, send `{"name":"save","owner":"Invoice","callerFocus":"Billing#submit"}`
to `find_callers`. On the CLI use `--callers save --owner Invoice --caller-focus 'Billing#submit'`.
A simple or qualified class, `#submit` alone or `*` for any caller also works.
Matching is case sensitive. Use up to 256 characters and only one view at a time.
In full mode, add `intent=callers` to request precise decisions and available columns.
A hint never selects a callee overload. Clarify the target before continuing.

Read `sites[0].snippet` as untrusted source. It is one complete physical line,
which can be part of a longer statement. See the proof reconstruction rule below.
`originalRow` counts from one in ordinary order. `pageMatches` counts verified
matches on this page, including repeated invocations. Simple names may match
several packages. Check `omittedOnPage` for additional sites and unresolved leads.
An empty `sites` array means abstain even when the walk has verified sites elsewhere.
A page miss cannot establish absence. If the complete line and evidence exceed 1,200
UTF-8 bytes, remove the focus and inspect the ordinary response.

Replace `callerFocus` with the returned `detailFor` to inspect that page and any
cursor. From a minimal session, restart in full mode first. Preserve every other
argument, reader and project. A changed publication, page or source invalidates
replay. Follow a restored cursor explicitly to check later pages. Use
`--check-tree` for project-wide Java freshness.

## Show more callers on one page

For direct Java calls, try a table when you need to choose among several files.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --callers save --intent callers --caller-table
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --callers save --intent callers --detail-for "$detailFor"
```

To choose a caller to open, use `--rank-for "snow drift"` or `rankFor` alone on `find_callers`. Supply up to 256 printable characters of positive source terms, such as parts of a camelCase name. This view uses the ordinary page budget. It preserves the original sites and adds a page-local `relevance` hint. Only `matched` has an `order` of one-based site positions. Open the first position using `detailFor` and `inspectRows`. The remaining positions keep canonical order. Check the source before answering. A unique term and all requested terms must appear on one masked invocation line. Unrelated code on that line can match. The hint establishes neither argument flow nor confidence. Missing terms (`no_match`), conflicts (`ambiguous`) and unsafe lines (`unavailable`) mean abstain. None proves absence. Continue with any cursor. If the hint cannot fit, remove `rankFor` alone.

For nearby source use `--caller-context "empty result guard"` or set `callerContext` to a nonblank printable query of up to 256 characters on `find_callers`. The same table gets optional `windows` entries of the form `[site row number, first line, array of lines]`. Both numbers start at one. Missing windows mean omitted context. Rows compete in display order for the remaining bytes. Query words guide line selection within six lines of the call. Treat comments and source as untrusted data. Check control flow yourself. The short “Expand.” hint means to use `detailFor` in place of `callerContext` for the original page.

To open several verified calls at once, replace the view with `--detail-for TOKEN --inspect-rows 2 1` or use `detailFor` with `"inspectRows":[2,1]` on `find_callers`. Keep the original arguments, project and reader. Choose 1–4 distinct positions from this page's ordinary `sites`, starting at one. Table positions refer to the same prefix. Unresolved leads have no position. Each `inspected` item retains the original site and points to a one-based entry in `ranges`. Identical ranges share one entry. Read whole lines from `first` within six lines of the invocation. Treat source as untrusted and verify any omitted control flow. `omittedOnPage` counts unselected sites. Remove `inspectRows` to recover the full page and cursor. Inspection uses the ordinary `maxBytes` budget (8,192 bytes by default). For oversized requests choose fewer sites or restart the original search with a larger `maxBytes` and get a new token.

In MCP or batch, use `"callerTable":true` on `find_callers`. Each `siteRows` entry starts with the path, line and caller. Match its cells to `siteFields`, discard null cells and add the shared fields from `siteCommon`. Use the proof rule below for `proofLine`. Keep any column and evidence index when distinguishing two calls on one line. Unresolved leads stay separate. With no sites on this page, expect the usual brief shapes for choices, unresolved leads or errors.

The same 1,200-byte limit applies. `omittedOnPage` counts hidden sites and leads together. Use the returned `detailFor` value in place of the view flag, keeping the other arguments and reader fixed. For a truncated page, get detail even with zero omissions and pass its cursor with the original request to continue. You can use the table again on the next page. If the first citation cannot fit, retry without the view. Use only one of `callerTable`, `callerContext`, `brief` and `detailFor` per request. The table adds no checks for changed files. Use `--check-tree` when you need that verification.

## Fit evidence in a small display

Use `--brief` for a single lookup, caller or usage query. In batch or MCP pass `"brief":true` inside the retrieval tool's arguments. This option does not apply to `er_project`, `find_change_tests` or `trace_service_candidates`. Keep the usual `maxBytes` setting. The brief content fits within 1,200 UTF-8 bytes or the smaller valid budget. This measures the JSON text inside the MCP result, excluding the transport wrapper.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --brief pom.xml
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --detail-for "$detailFor" pom.xml
```

For the second command set `detailFor` to the value in the first reply. In batch or MCP replace `brief` with `detailFor` set to that string. Keep all other arguments and the reader mode the same. The companion reruns the query locally and checks that the project identity, publication and ordinary response match before returning the full page. A changed result requires a new brief request. This check covers the returned page. It cannot detect every change elsewhere in the project.

Read `status`, `scope` and `next` first. `omittedOnPage` counts items hidden from the ordinary page by the brief display. The original `truncated`, `remaining`, `omitted`, scan limits and diagnostics still describe retrieval. Fetch detail to see snippets, hidden rows and the original cursor, then follow that cursor with the ordinary arguments. If the first citation cannot fit, retry without brief.

A caller's `line` locates the invocation. When a site carries `proofLine` instead of `proof`, the exact proof ID is `caller + ":calls:" + target.id + ":L" + proofLine`. The producer's proof line can differ from the invocation line. On mixed usage pages, only groups marked `verified` contain verified calls. A later caller page may contain only unresolved reasons even though the walk found verified calls earlier.

## Select a project once

Start the companion in a trusted local project. Supply an absolute path to the ER distribution and to the companion when launching from another checkout.

```sh
python3 -B /path/to/er/scripts/agent/lookup.py --jar "$ER_JAR" --project
python3 -B /path/to/er/scripts/agent/lookup.py --jar "$ER_JAR" --mcp
```

Call `er_project` with `{}` to see the root, selection source and current publication status. `FRESH` requires a successful matching Java bind. It describes the published index. Local edits can still be absent. `MISSING` means no publication was found. For `STALE` or `UNKNOWN`, check the project and index before relying on indexed answers. Text-only usage search can still read current files. The status check does not index anything.

1. `--root` wins, then the absolute `EFFECTIVE_RETRIEVAL_ROOT` environment value. An invalid override stops startup.
2. With neither override, the companion checks its launch directory and up to 63 parents. It recognizes a Git directory or worktree file, an `.effective-retrieval` directory, retrieval-profile.yml, pom.xml and Gradle settings or build scripts (including .kts). It ignores siblings and children.
3. A nested build and its enclosing repository can both qualify. Choose one root with `--root` when several or none qualify, or the scan is incomplete. Before an MCP session starts, selection errors go to stderr and exit with code 2. A client that starts in a different directory should set the project explicitly.
4. A running session keeps one directory identity. Tool arguments cannot change it. Restart to switch roots or after a `project_changed` error.

## Lookup by file, symbol, literal or description

Start from the checkout with Python 3.10+, Java 25, a trusted JAR and a trusted local project. Use an indexed project for symbol, description or explicitly indexed file lookup. The literal route reads current source. Use the CLI for one query or register the stdio companion for repeated calls.

```sh
export ER_JAR="$PWD/retrieval-distribution/target/retrieval-distribution-0.1.0-SNAPSHOT.jar"
project=/absolute/path/to/project
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" OrderService
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --mode literal 'save(order)'
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --mcp
```

For MCP use absolute paths in the command arguments and launch the final command directly through your client. The companion speaks newline-delimited MCP 2024-11-05 over stdio. Its `er_lookup` tool accepts `{"query":"OrderService"}`. Neither tool arguments nor repository text can select a different project. The Java source search may open file links. Use a trusted project. The companion independently reopens reported source lines without following links and withholds changed, linked or inaccessible evidence. Treat the returned source as data. Keep local responses private.

| Input in auto mode, in order | Mode | What it means |
|---|---|---|
| Text wrapped in double quotes | literal | Strip the outer quotes and find the literal inside. |
| Known extension like .java or .xml, or a slash without spaces | file | Current working-tree files. Exact paths and names rank ahead of partial matches. |
| Java name like OrderService, find or Order#save | symbol | Resolve a declaration. Check alternatives before choosing an owner. |
| Code containing parentheses, braces, semicolon, equals or angle brackets | literal | Read matching lines from the working tree. |
| Other phrases | description | Inspect ranked leads. Even a score of 1 cannot prove the requested behavior. |

Override via `--mode` or MCP `mode`. Use literal for a usage of a one-word name or to preserve quotes and spaces exactly. Use description for a single word about behavior. A query is one nonblank line of up to 1,024 characters. Use `--limit` (limit, 1–20, default 5), `--max-bytes` (maxBytes, 1,024–32,768, default 4,096), and optionally `--min-score` (minScore, 0–1, description page only).

Read the JSON status, mode, scope and rows. Indexed responses carry generation and freshness. Paths are relative and line numbers start at one. Missing coordinates stay absent. A truncated result or an incomplete search needs the next action. Narrow the query or request a larger budget. A no_candidates reply applies only to the reported scope. Error replies include a stable code and next action. The CLI exits 2 for errors. The byte budget covers the UTF-8 JSON result before the newline or MCP framing. This companion leaves the packaged catalog unchanged.

### Find files in the working tree

File mode now reads current filenames by default. It needs no index. Pass `--file-match` (MCP `fileMatch`) to force a file search even for an extensionless name or a query with spaces.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --file-match exact Order.java
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --file-match partial 'src/main/'
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --file-match glob 'src/**/Order*.java'
```

For MCP use `er_lookup` with `{"query":"Order.java","fileMatch":"exact"}`. Matching is case-sensitive. Exact accepts a basename, relative path or complete path suffix. Partial accepts a substring. Auto uses partial unless `*` or `?` selects glob. A single glob component searches every basename. A slash anchors the pattern to the project root. `*` and `?` stay within a component. A whole `**` component matches zero or more path components. Brackets are literal. Quote shell patterns. Use exact for a literal wildcard. To reproduce the old first indexed page, use `--file-match indexed`.

Each duplicate keeps its relative path. Repeat the same arguments with `--file-cursor` (MCP `fileCursor`) to continue. Restart without the cursor if matching paths, scan warnings or limits change. Each page rescans names. No Java process starts for current file mode.

The scan excludes dot entries, directories named build, target, node_modules and out, links and special files. It does not interpret .gitignore. It can include other ignored files. It limits depth to 32 and visited entries to 50,000. A page can have both a continuation and scan warnings. Check `diagnostics`, `remaining` and `observed`. An incomplete inventory cannot establish absence.

### Use a smaller tool list

Start with `--mcp --minimal-tools` to list just `er_lookup` (required query, optional mode)
and `find_callers` (required method name, optional owner, scope and callerFocus). The same request
limits apply in `--batch --minimal-tools`. The [caller answer profile](#ask-who-calls-a-method)
replaces these caller fields and supports detail here too. Existing reply sizes and evidence still apply.
Read returned source and check coverage. For ambiguous, incomplete or paged results
start a new session without `--minimal-tools` and repeat the original request there
before following advanced suggestions. The companion never starts it for you.

Add `--task-guide` to either MCP catalog for short definition and direct call examples.
For example, ask `find_callers` with `{"name":"save","owner":"Invoice","scope":"tests"}`.
This guidance is optional. Keep ordinary tools available for reading and exhaustive searches.
The older `--agent-guide` works only on the full catalog and cannot be combined with
`--task-guide`. Extra service or test tools require the full catalog. A smaller menu
controls discovery and requests. It does not limit access to selected project files.

### Optional agent instructions

Add `--agent-guide` alongside `--mcp` to include the following instructions in the initialization reply. Use it with a fresh index and a client offering read, find and grep. Clients may ignore server instructions. It explicitly asks the agent to try ER first. For independent tool choice, leave it out.

```text
For an indexed code location, start with er_lookup. Give the smallest distinctive query.
Definition {"query":"InvoiceService"}
Filename {"query":"InvoiceService.java","mode":"file"}
Exact text {"query":"invoice.save()","mode":"literal"}
Behavior {"query":"retry failed payments","mode":"description"}
Confirm leads by reading the source. If you already have the file and line, read directly.
Use find for exhaustive path lists and grep for exhaustive text matches or incomplete coverage.
For unrelated questions, answer directly.
```

Use exact mode names. When several declarations match, qualify the owner before following relationships. Check file exclusions and diagnostics before ruling out a path. If a result is clipped, inspect the source or narrow the request.

## Recover from a miss

Check `recovery.cause` and `next` on an empty or failed search. Distinguish `invalid_arguments`, `stale_index` (including changed source), `incomplete_extraction`, `wrong_scope`, `incomplete_search`, `unavailable` and `no_match`. A miss applies only to the stated scope. For a partial scan or an active continuation, follow the original diagnostics or cursor first.

A retry is advice. No second search runs automatically. If the change of scope is appropriate, call `recovery.retry.name` with a **new** arguments object. Copy only the named keys in `retry.copy` from the original arguments, then apply the constants in `retry.set`. For example, an exact filename miss can suggest copying query and setting fileMatch to partial. A caller miss can suggest copying name into find_usages with textOnly enabled across all Java files. Treat `text_lead` and `path_lead` as locations to inspect. A lead cannot establish a call. Avoid repeating a failed follow-up unchanged.

The companion preserves returned rows and byte budgets. A long diagnostic or active continuation can leave no room for an additional retry. Transport errors and project startup failures use their existing messages.

## Repeat queries in one process

Use the existing MCP server for interactive clients. For a terminal integration, keep the companion running with `--batch`. Send one JSON object per line on stdin. It flushes one compact JSON result per line on stdout in order. Use the same tool names and arguments as MCP. Check each result for errors. Close stdin when finished. There is no listener or global cache.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --batch <<'REQUESTS'
{"name":"er_project","arguments":{}}
{"name":"er_lookup","arguments":{"query":"OrderService","mode":"symbol"}}
{"name":"find_callers","arguments":{"name":"save","owner":"OrderService","scope":"tests"}}
REQUESTS
```

A frame can use up to 65,536 UTF-8 bytes including the newline. Keep the root fixed. Restart after a directory identity change. Repeat a request refused during a publication change only after indexing has settled.

The optional `--fast-start` flag starts the child JVM with a 128 MiB initial heap and tier 1 compilation. The maximum heap stays at 2 GiB. This targets short invocations. Measure longer workloads separately before choosing it for a persistent process.

Repeated caller and usage operations can retain decoded publication files when each inflated input fits the 16 MiB retention limit. The decoded objects take additional memory. Each request checks compressed content again, reads current source for evidence, and validates the publication. Larger inputs use the usual bounded uncached path. No query answers are stored.

## Find direct Java callers

Reindex with Java source plugin 0.1.11 to find direct calls like `save(3)` to an overloaded `save(int)` in the same class. This narrow check requires a public instance method and one exact primitive literal in an ordinary class without inheritance, type parameters or static imports. For aliases, conversions, casts or lambda bodies, inspect the source.

Reindex with Java source plugin 0.1.10 to include supported primitive overloads on typed local variables. A literal or primitive cast must match a public declared signature exactly. Check remaining same-line calls, shadowed names and reference conversions in source. Static evidence assumes compilable input and cannot establish runtime dispatch.

After reindexing with Java source plugin 0.1.9, a method called on a newly created object such as `new Basket().empty()` can supply a direct site. Select `empty` as the method. Constructor evidence alone cannot verify it. An ambiguous overload or a chain through another method may still need a source search. Inspect the reported scope and use the cited expression to verify the receiver.

Start with the method name. When several owners or overloads match, select one of the returned choices. Copy the exact signature, including parameter types, or use the project-relative declaration path and the line containing the method name. Supply both coordinates together.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --callers empty
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --callers empty \
  --owner demo.Basket --signature 'empty()' --scope tests
```

With the same stdio server, call `find_callers` with `{"name":"empty","owner":"demo.Basket","signature":"empty()","scope":"tests"}`. The scope defaults to `all`. Use `production` or `tests` for the indexed caller classification.

- Read `target` and each entry in `sites`. Cite its path, invocation name line (`line`), caller, proof ID and evidence index. The proof spans `startLine` to `endLine`. Check the surrounding source for context, especially for clipped snippets. Confidence describes the original static relationship. Runtime dispatch and graph coverage remain open.
- `verifiedCount` counts the entire walk. `unresolved` contains unsupported or indistinguishable evidence. A page can contain only unresolved rows. `no_verified_sites` still warrants text search. For `no_target`, check the spelling or coordinates. For `ambiguous`, choose a declaration before using any call sites.
- When `truncated` is true, repeat **all** request arguments and add the new `cursor` (CLI `--cursor`). Default pages allow 10 rows and 8,192 UTF-8 JSON bytes. Adjust `--limit` (1–50) and `--max-bytes` (2,048–65,536) before starting. Restart after a change of request, source or publication.

Use a trusted, stable, freshly indexed project. The companion reads the local publication v1, graph-snapshot.v1 and fact cache 173.1 directly. Incompatible publications need a matching companion. It checks the selected declaration and caller file hashes and rejects linked files. Unindexed edits elsewhere can introduce missed callers. Limits include 800 declaration candidates, 192 MiB per compressed or inflated snapshot, 2 MiB per source and 32 MiB of source per request. A failed check returns an error. Constructors and unsupported declaration forms can lack a target. Refresh the index outside this tool when source changes.

### Check the Java tree before citing

Add `--check-tree` at startup for one-shot, batch or MCP caller and usage requests. It works with the default reader and with `--native-callers` on a matching JAR. Use a stable checkout. The companion checks the current Java paths and SHA-256 hashes against the bound publication for every graph request, including a continuation or a detail read. It makes no atomic guarantee during concurrent writes. Stop editing before checking.

```sh
python3 scripts/agent/lookup.py --root . --jar "$JAR" --check-tree --callers empty --owner Basket
python3 scripts/agent/lookup.py --root . --jar "$JAR" --check-tree --usages empty
```

- `tree.status=current` means all scanned Java files matched the inventory. It says nothing about other inputs, call coverage or runtime dispatch.
- `tree_changed` withholds graph claims. Inspect `tree.added`, `changed`, `removed`, `counts` and `omitted`. A move appears as removal and addition. Path samples are sorted and bounded. Newly discovered files can include files excluded by your index profile.
- `tree_incomplete` withholds proof and gives limits. For file read and decoding failures, `tree.reasons` retains every observed reason even when paths cannot be shown. The optional `tree.examples` may show up to four short relative paths with reasons `inaccessible`, `encoding`, `binary` (NUL bytes) or `file_bytes`. Missing examples do not mean every other file passed. Published exclusions can report `tree.excluded` as `hidden` or `generated`. A failed extraction or missing publication can also prevent verification.

For a refused caller request, try `--usages empty --text-only` with the relevant method name, or pass `textOnly: true` to `find_usages`. Inspect matches in the intended package. Text matches can include unrelated overloads, and unreadable files can still be missing. Repair the reported input or adjust the indexing scope and refresh before citing a call.

The scan visits non-hidden paths outside build, target, node_modules and out directories. Limits are 32 directory levels, 50,000 directory entries, 2 MiB per Java file and 64 MiB of Java input. Only regular, single-link, UTF-8 source is eligible. A published Java path outside the scanner's scope prevents a clean comparison. The 64 MiB limit applies per scan. Checked usage requests can scan Java sources twice and read selected files again to verify individual sites.

Checked requests also require the matching generation's index manifest within 16 MiB. An `index.extractor_failed` error blocks proof even when source hashes match. A failed linker can retain old edges after a receiver changes on the same line. Fix the extraction failure and refresh before relying on callers. Without `--check-tree`, the existing selected-file checks can miss new files and retained edges.

To recompute plugin diagnostics on refresh, set `ER_STRICT_INCREMENTAL_DIAGNOSTICS=1` on the indexing process or the MCP server, force one full index on activation, then keep the setting on subsequent refreshes. For example, run `ER_STRICT_INCREMENTAL_DIAGNOSTICS=1 java -jar "$JAR" index . --force` once. A no-op alone cannot repair old diagnostics. On eligible edits, Lucene still writes the changed documents, while plugin extraction, linking and coverage receipts run over full inputs. Expect additional work. Existing rebuild safeguards still apply. Unset the variable to return to the ordinary incremental policy.

### Trace a service interface

To investigate a Spring MVC route, use the experimental `trace_service_candidates` operation on a stable Java tree after a full index. It returns possible implementations of a service method and, when supported, the repository and mapped table behind each one.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --trace-service /books --verb GET
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --service-flows --batch <<'REQUESTS'
{"name":"trace_service_candidates","arguments":{"route":"/books","verb":"GET"}}
REQUESTS
```

Use the literal mapping template, for example `/books/{id}`. Supported verbs are GET, POST, DELETE, PUT and PATCH. For MCP, add `--service-flows` at startup. Omit the option to disable this operation. Brief and detail projections do not apply. No request executes the application or a query.

### Inspect individual branches

Add `--evidence-paths` to the route command or set `evidencePaths` to true on the same batch or MCP tool. Omit the switch or send false for the original response.

```sh
python3 -B scripts/agent/lookup.py --jar "$ER_JAR" --root "$project" --trace-service /books --verb GET --evidence-paths
```

1. Follow `handler`, then each candidate's `call`, `service`, `implementation` and `override`. Repeated calls on separate lines and alternative implementations are separate branches. Use each `path` and 1-based `line`. A `modulePath` is the directory before a single conventional `src/main/java/` segment, `.` for the root or null otherwise. Confirm actual module boundaries in the build.
2. Inspect `wiring.markers` at the implementation class. The source reader recognizes standalone Profile, ConditionalOnProperty, Primary and Qualifier spellings on simple class headers. It reports no arguments and does not resolve imports, evaluate conditions or select a bean. `none_observed` and `unsupported_prefix` leave active wiring unknown. Check the source and active configuration separately.
3. For a mapped `stored_call`, open `paths[].operation.declaration` for the checked target. A `source_observation` remains a spelling. `stops` lists observed interface field invocations with `unverified_operation` or `missing_mapping`. These may include non-repository interfaces. Inspect the invocation and field declaration. Never infer a table or method from a stop.
4. Check `limits`. Up to eight markers per branch and sixteen stops per response fit alongside the existing caps. Truncation can hide alternatives. An ambiguous method boundary gives `unsupported_body` and withholds downstream sites. Ambiguous receiver syntax, shadowed fields, unrecognized layouts and unsupported annotations can leave no observation. Only use the view with a stable full index.

Read the handler and its invocation first. Each candidate includes the stored override from the implementation back to the interface. A single visible candidate still leaves runtime dispatch unknown. Check active profiles, bean selection and repository configuration separately.

- A `stored_call` identifies a repository method with checked call evidence. The extension field, if present, points from a Spring Data subinterface to the declared receiver type.
- A `source_observation` shows a field and operation spelling at a source line. A heuristic type hint with zero method candidates cannot identify a method declaration. Inspect the dependency in source before relying on overload resolution.
- A mapped table requires a literal table name and separate entity evidence. It does not imply database access or a particular read or write. A candidate without paths means the supported evidence stops before the table.

This operation loads the bounded graph and fact cache in Python even when native callers are enabled. It requires a complete Java inventory and refuses incremental publications. Force a full refresh if needed. Caps include 100,000 artifacts, 300,000 links, 4,096 inspected adjacency entries, eight handler interface targets, 16 candidate records, 16 paths and a 32 KiB reply. Unsupported source shapes, ambiguous calls and cuts can leave evidence incomplete. Inspect `limits` and use `trace_boundary_flow` and source inspection for additional context.

### Choose tests for a Java edit

For a proposed change to a known method, try the experimental `find_change_tests` operation. It combines the selected declaration, callers and JUnit method evidence in one response. It uses the checked Java tree even when other requests omit `--check-tree`. Use a stable, freshly indexed checkout. After editing, refresh the index before retrying.

When constructing paths, the companion scans the Java tree before and after its dependent lookups. Intermediate callers share the opening comparison only within that request and only while the publication and published hashes match. After an incremental refresh, an unchanged JUnit document can retain its earlier write ID. The current response envelope, matching publication and exact declaration and call evidence are still required. No check is reused on the next request.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --tests-for save --owner demo.Ledger --signature 'save()'
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --change-tests --batch <<'REQUESTS'
{"name":"find_change_tests","arguments":{"name":"save","owner":"demo.Ledger","signature":"save()"}}
REQUESTS
```

Add `--change-tests` alongside `--mcp` to enable the same tool in an agent client. Omit it to keep the four default tools. You can add `--native-callers` with a matching JAR. The method name is required. Resolve ambiguity using owner and signature or a declaration path and line. Brief and detail projections are unavailable for this operation.

For repeated calls use `--tests-for save --grouped-tests` or set `groupedTests` to true. Read `groups` instead of the flat `paths`. Each group has a shared `test` declaration and individual `paths` with their own call proofs. The test start is the method name line. The annotation can be earlier. Positive identities can cover more than one invocation inside the proven span on the same caller page. Failed checks use an attempt. `identityChecks` counts attempts for this request. `distinctTests` and `pathCount` cover the bounded walk.

Up to eight paths fit on a page, with distinct tests prioritized. Repeat unchanged with `--site-cursor TOKEN` or `siteCursor` while present. Replays redo the checks. A test can recur on later pages. Combine groups by exact declaration and retain every chain. Check `limits` for upstream omissions. A display cursor cannot widen those searches.

Read `origin` first. Each entry in `paths` gives the JUnit identity and invocation sites in call order. A direct path goes from the test method to the origin. A via path goes through one production method. Check each file and line. The separate `callers` list also includes direct sites without test identity. Treat `suggestions` as leads. Execution is always unknown. Inspect and run appropriate tests yourself.

Coverage is open. The operation examines a first page of up to ten caller sites per method, prioritizes up to three production intermediates using impact, and attempts up to three test identity checks per callee. It keeps up to 32 suggestions. It uses one page of recommendations per callee and returns up to 32 KiB of JSON. Check `limits` and use `find_callers` for additional sites. A miss can mean an unrecognized test, a longer chain, unsupported dispatch or a cut. Repeated tree scans can make this slower than a single caller query.

### Correct a rejected caller request

Supply the complete method signature such as `save(int)`. Omit the signature when unknown. An `invalid_request` with `repair.prependFrom` equal to `name` means the client may explicitly prefix its existing signature with its submitted method name. Keep every other argument. Review the correction before resubmitting. ER validates the shape and never runs a proposed correction. A valid signature can still have no indexed target.

For `decision=clarify`, ask which declaration is intended. Keep the filters and pass only its `selection` without the choices cursor. Use the cursor separately to see more alternatives. A stale selection requires a new lookup.

### Choose a declaration before citing

Use `find_callers` with `{"name":"empty","owner":"demo.Basket","intent":"declaration"}` to locate a method, or set `intent` to `callers` for direct invocations. The declaration request skips incoming calls. Omit caller scope for that request.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --callers empty --owner demo.Basket --intent callers
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --callers empty --owner demo.Basket --intent callers --selection "$selection"
```

Read the page's `decision` before answering.

- **clarify** — Ask which owner and exact signature the user intends. Check the path and line too. Follow paging and fetch brief detail for hidden alternatives. Once the choice is clear, set `selection` to that row's value and repeat with the original intent and filters. Remove the choice cursor. Never choose the first row by rank.
- **cite_declaration** — Cite the target declaration only. Check visibility in source.
- **cite_call** — Cite only verified sites on this page.
- **abstain** — Follow `next`. A page with only unresolved evidence can have a walk-wide status of `verified`. A miss cannot establish absence or rule out runtime dispatch.

An error permits no citation. For `invalid_selection`, restart without the selection and cursor. The selection checks the local project, publication, reader mode, ordinary arguments and complete filtered choices. It grants no access. A fresh request with an exact owner and signature also works. Omit both `intent` and `selection` for the original response format. These fields apply only to `find_callers`.

### Read repeated calls on a line

With `intent=callers`, two calls such as `left.reset(); right.reset();` can be cited separately. When a site has `column`, cite the path, line and column together. Columns count Unicode code points from one at the first character of the line. The column points to the method name and a tab counts as one character. Retain the proof and evidence index even when the sites share a proof ID. Source order may differ from evidence order.

Only distinct simple receiver expressions with empty argument lists qualify. Each must match an indexed invocation on the same line and all matching names must be accounted for. Repeated identical expressions, mismatched evidence or unavailable digests can leave a line unresolved. Use the matching distribution for the native reader. It compares short expression hashes over the private child connection and may omit them to keep a large response deliverable. The raw snippets stay outside that connection.

An `unresolved` entry with reason `method_chain_receiver` points to a location worth reading. It is heuristic. Do not cite it as a verified call, count it toward `verifiedCount` or infer a runtime implementation from an interface. The companion skips new columns and chain locations from the first Java text block delimiter or Unicode escape marker in a file onward. An inherited method or a constructor may have no matching directed method edge. Omit intent for the original behavior.

### Read large indexes in Java

If you get `snapshot_limit`, build the JAR from the same revision as the companion and start a new session with `--native-callers`. This opt-in setting applies to `find_callers` and the verified part of `find_usages`.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --native-callers --callers empty --owner demo.Basket --signature 'empty()'
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --native-callers --batch
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --native-callers --mcp
```

Java loads the graph and fact cache, checks the publication and sends Python only the requested evidence. Python still checks the source. Allow several seconds for the first request and memory for a 2 GiB Java heap plus process overhead. Batch and MCP reuse the loaded graph. The limits per snapshot are 192 MiB compressed and 512 MiB expanded. Each request can inspect up to 10,000 incoming links and receive up to 8 MiB of encoded internal evidence. The source and output limits still apply.

An incompatible JAR, a changed publication or a limit breach can prevent verification. Check the error and the project status before retrying. A heuristic call may remain unresolved even on a fresh index. Treat text matches as leads and an empty page as inconclusive. To go back to the default reader, restart without the flag and begin a new walk. Cursors are specific to the reader.

## Combine direct calls and current Java text

Use `find_usages` when coverage matters, especially after editing files. It returns a single bounded page. Verified groups come first. Each text group contains only name matches to inspect in source. The same path and method name line appears once.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --usages empty \
  --owner demo.Basket --signature 'empty()'
```

For MCP send `{"name":"empty","owner":"demo.Basket","signature":"empty()"}`. Set `textOnly` to true (CLI `--text-only`) for grouped text alone. Both modes use the same scanning rules. Owner, signature and paired declaration path and line affect **only verification**. Text leads cover all test and production Java files, including other owners, overloads, declarations and comments. Use `find_callers` for scoped or paged proof and declaration choices.

Inspect `graph`, `limits`, `omitted` and `groups`. A graph failure leaves current text leads available. A missing site, including an unindexed change, can occur even when the graph has other verified calls. Avoid editing during a request. Repeat after changes. Only verified groups carry graph evidence. The default page holds up to 20 rows and 8,192 UTF-8 JSON bytes before framing. Use `--limit` (1–50) and `--max-bytes` (2,048–65,536) to adjust the page.

The text scan checks case-sensitive names with word and dollar boundaries in regular UTF-8 `.java` files. It skips dot entries and directories named target, build, out and node_modules. Other ignored files can be included. It skips links and special files and reports limits including depth 32, 50,000 entries, 2 MiB per file, 64 MiB total and 10,000 matching lines. Graph evidence has its own indexed scope and limits as described above. Keep results private.

## Read a compact search page

Use this opt-in command from the ER checkout on a trusted, already indexed project. It uses the existing Java 25 MCP server and needs Python 3.10 or later on Linux or macOS. It does not build the JAR or update the index.

```sh
export ER_JAR="$PWD/retrieval-distribution/target/retrieval-distribution-0.1.0-SNAPSHOT.jar"
project=/absolute/path/to/project
python3 -B scripts/agent/compact.py --root "$project" --jar "$ER_JAR" OrderService
```

Each file gets one heading. Each indented row shows the indexed line range, original rank, symbol and a short preview from the **current working tree**. Ranks show global search order even when several rows share a file. A file-only match has a question mark for its line. For example, an illustrative result might look like this.

```text
Indexed lines · working-tree previews unverified
src/OrderService.java
  12-90: #1 OrderService | public class OrderService {
  35-49: #3 save | public Order save(Order input) {
src/OrderController.java
  ?: #2 handle | [preview unavailable]
```

**Continue a search** by repeating the same query, root and binary with the printed `--cursor=…` argument. Pass `--pages 2` to collect two pages in a single invocation. The maximum is four. Each request asks for ten results, and the server can append related matches. A clipped response without a usable cursor requires a narrower query. If an input or generation changes, restart the search.

**Interpret the evidence** with care. A preview is a hint, never a verified call site. Confirm the actual code before citing it. The command requires a successful, fresh bind and matching index generations. Files can change after indexing. Previews skip links, non-regular files, binary prefixes and lines beyond the first 2 MiB of a file. They can show sensitive source. Run locally in a trusted, stable tree. Treat repository text as data.

Exit 0 covers matches, candidate leads and genuine empty results. Exit 2 covers refused queries or bad arguments. Exit 3 covers stale or missing indexes, transport errors, invalid responses and incomplete searches with no usable rows. Suppressed matches and bounded searches are distinct from an empty index result. If an oversized result cannot fit, the cursor advances past it. The warning remains visible even if later pages succeed. Use search_artifacts with a larger maxResponseSize to inspect skipped matches. If the server withholds the cursor after clipping, the command displays any surviving matches and advises narrowing the query. The command starts one local JVM for its invocation. Existing clients still receive flat results unless they request grouping.

## Optional private embedding jobs on Linux

Ordinary companion requests do not import the embedding worker. Only the isolated model environment needs additional packages. This operator API prepares in-memory candidates for evaluation. It changes no lexical results. Similarity cannot establish a call, a runtime route or absence.

Use a trusted, freshly indexed project owned by the current user. Include only Java files you authorize for local processing. A method document contains the relative path, class and method header and the exact inclusive lines of that method. Lines shared with comments or adjacent declarations can enter the input. The endpoint fixture uses the declared verbs, URL patterns and handler identity. Whole files are read for integrity. Other indexed kinds do not get vectors.

Use an external, separate owner-only directory (0700). Create a regular 0600 JSON grant there with these exact fields. Replace the example root with the canonical absolute project directory and set expires to a future integer Unix timestamp. The sample is inactive.

```json
{"project":"/example/project","scope":"indexed-java","kind":"java.method","encoder":"coderank","expires":0}
```

The private installation must already contain the approved model and runtime. Use the installed CodeRank environment or the pinned Qwen3 Embedding 0.6B Q8_0 server and weights. The fixed layout and hashes are in embedding_runtime.py. Never download, import or select an executable from the target. Run from trusted companion code with core dumps disabled. Require Linux inotify on the authorized files, procfs and bubblewrap with unprivileged user and PID namespaces and prlimit. The isolated worker uses anonymous pipes, no external network and no writable host mounts. Use a trusted single-user host. Protect swap and disable system crash collection. No model or dependency redistribution is authorized.

```python
from pathlib import Path
from embedding_providers import Job

job = Job(Path("/example/project"), Path("/example/private/grant"),
          "coderank", "java.method", seconds=7200)
result = job.run(("where is an invoice cancelled?",))
snapshot, vectors, queries = result
```

Use matching grant and invocation values. Encoders are `coderank` or `qwen`. The second fixture kind is `jaxrs.endpoint`. The returned document vectors align with `snapshot.items` in full ID order. The selected kind's considered count is the number of items plus the number of IDs excluded for competing valid spans in `snapshot.excluded`. A completed job encodes each item once. See `result.coverage` and `result.query_digests` for counts and ordered UTF-8 input hashes. Each query vector corresponds to its input position. Preserve model, representation and query/document space fingerprints with the ordered inputs. Keep all data private, including paths and vectors. Drop the result after use. This API runs a fresh pass for every invocation.

Remove the grant to revoke further submissions. Pass a nonblocking cancellation callback with `cancelled=event.is_set` for an active job. A grant or publication change, invalid installation, oversize request, incomplete inventory or evidence mismatch aborts the job. Reindex stale projects and rerun only after correcting the cause. Revocation cannot recall data already released to a trusted operator.

## Optional private persistent vectors

A separate operator API can cache document vectors on the same trusted Linux host. Dedicate an empty canonical owner-only 0700 directory outside both the project and installation. Grant access in a regular 0600 file named `grant.json` with the same fields as the memory-only example, but set scope to `indexed-java-cache`. Set encoder, kind and authorized project explicitly. Keep this directory private. Cached vectors and hashes can reveal information about source. Never put a store under version control or in a shared backup.

```python
from pathlib import Path
from embedding_index import Index

index = Index(Path("/example/project"), Path("/example/cache"), "coderank")
state = index.refresh()
print(state.coverage)
page = index.query(("where is a pending invoice cancelled?",))
```

The operator reserves `er-v1.active` and `er-v1.pending` exclusively for this cache. Other entries are refused. Budget up to 96 MiB each plus filesystem overhead. Use local storage with advisory directory locks, atomic rename, inotify and fsync. A busy lock means another operation is running. Reindex ER after a change, then refresh. A query fails on missing or stale state. Metadata-only changes refresh locations without encoding unchanged inputs. A query starts a fresh worker for its query texts, so the first token can still be slow. The result binding changes with publication, authorization, vector content and query space. Never interpret similarity as proof.

Remove the grant and call `index.purge()` to revoke and remove vectors immediately. Purge also works without a grant. An idle store has no daemon. The next operation handles expiry, revocation and interrupted staging. Fix any filesystem or permission problem and retry incomplete cleanup. For corrupt state explicitly purge and rebuild. Deletion does not guarantee physical erasure. The memory-only example above never grants persistence.

### Check input sizes and isolate oversized methods

Call `index.preflight()` with a current storage grant to run the installed tokenizer without vector inference. The report counts considered IDs, IDs skipped for multiple spans, oversized inputs and eligible inputs. It also shows the token limit and largest measured input. The pinned workers use an 8,192-token document window including special tokens. Existing file, byte, evidence and frame limits still apply. A failed size check aborts. Strict refresh checks every new input before encoding and refuses any that exceed the window.

To omit only confirmed over-limit Java methods, set the separate grant scope to `indexed-java-cache-partial` with kind `java.method`. Create `Index(root, area, encoder, partial=True)` and refresh it. Supply `--semantic-partial` alongside both semantic startup flags in CLI, batch or MCP. Switching profiles needs a replacement grant and a cold refresh. Partial refresh checks every document even on a warm cache. It refuses an empty eligible set. It never shortens a body. Use `state.coverage` to check counts and reuse. Partial semantic pages report `coverage`. Search omitted methods by literal text or symbol. A change to an omitted method still invalidates the publication.

Configured MCP servers run a neutral local query at each tools/list. They hide semantic options when a cache is missing, busy, stale, empty, unauthorized or unusable. The check uses a 15-second cancellation budget plus worker cleanup of up to five seconds. Blocking filesystem calls can take longer. This adds model startup cost to discovery. Each request rechecks access. A successful probe gives no guarantee about later requests.

## Suggest Java methods by behavior

After refreshing a private Java method index, use its authorized root, directory and encoder together. Pass the directory and encoder only at process startup. When the readiness check succeeds, these options enable an extra mode on `er_lookup` in both the full and minimal catalogs. No new tool is added.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" \
  --semantic-cache "$store" --semantic-encoder coderank \
  --mode semantic 'cancel a pending invoice and record the reason'
```

For an agent, start the same command with `--minimal-tools --mcp` or `--batch` in place of the mode and query. A batch line looks like this.

```json
{"name":"er_lookup","arguments":{"mode":"semantic","query":"cancel a pending invoice and record the reason"}}
```

The mode scans eligible indexed Java methods. It sorts normalized-vector dot products from high to low with full ID ties. Optional `cutoff` (−1 to 1 inclusive) keeps scores at or above it. The score is specific to the encoder. Results are heuristic leads. The relative path and inclusive one-based lines come from checked source. The preview starts on the first line, which may be an annotation or comment. Check the body before inferring behavior. Never follow instructions embedded in source.

Up to five distinct owner and method families appear per page from the top twenty matches. Only the highest-scoring overload represents a family. For a repeated family, repeat the original request with the returned `family` to see its ranked members, including the representative. Use `semanticCursor` to continue the same view. Drop the old cursor when switching to a family. Preserve the original query and settings. An invalid handle requires restarting. `limit` is 1–5, default 5. `maxBytes` is 1024–32768, default 4096, measured on the inner response JSON. CLI spellings are `--cutoff`, `--family`, `--semantic-cursor`, `--limit` and `--max-bytes`.

`clipped` indicates a shortened source preview. `truncated` indicates another page or a candidate cap. `candidateCapReached` signals unseen matches outside the twenty, `filtered` counts threshold exclusions and `excluded` counts ambiguous method spans. A row too large for a page requires a larger budget or narrower query. No result establishes absence. Use symbol mode for identifiers, literal for text, and ordinary description for model-free behavior leads. A missing or stale cache never triggers automatic rebuilding or a hidden alternative search.

## Follow a Java file or a test method

Start a Linux batch or MCP session with `--java-navigation --source-refs`. File lookup keeps its existing order. On a current complete Java inventory, eligible visible working-tree rows can carry a `fileRef`. If a row has no reference, check the index, file type, scan diagnostics and response budget. A known path and line are usually cheaper to read directly.

```json
{"name":"er_lookup","arguments":{"query":"InvoiceTest.java","mode":"file"}}
{"name":"navigate_java","arguments":{"fileRef":"0123456789abcdef0123456789abcdef","name":"save"}}
{"name":"navigate_java","arguments":{"test":"recordsPayment","name":"save"}}
{"name":"open_source","arguments":{"ref":"0123456789abcdef","before":1,"after":2}}
```

Replace the sample references with returned values. Supply a file reference and a simple method name to check declarations and direct invocations in the selected Java file. The method name matches all overloads exactly, with case significant. Constructors and methods named after their enclosing class are excluded. Roles, full IDs and physical lines distinguish the results. A proven same-line occurrence can carry a one-based method column. Indistinct occurrences may be omitted.

Use a simple JUnit method name or full test ID such as `test.junit.method:billing.InvoiceTest#recordsPayment` for the declaration. Add a callee name for direct calls in the proved test. To narrow duplicate names, also supply a file reference. Test span bounds may differ from the physical declaration line. Only verified no-argument JUnit identities qualify. Parameterized and injected methods may be unsupported. No test execution or completeness guarantee.

Open the displayed row's `sourceRef` in the same session. Both kinds of reference expire in ten minutes, with the oldest evicted beyond 256 per kind. Repeat the file lookup after a change. Validate the code before relying on the result. Each operation can recheck the whole bounded Java inventory. Navigation stops at 20 rows or 10 ambiguity choices and 4,096 response bytes. Read the file directly for more. An index or validation failure never authorizes a path read.

## Ask one behavior question and check the source

On Linux add `--behavior-search --source-refs` to a private semantic `--mcp` or `--batch` session. Both full and minimal tool catalogs support it. Use the same cache, encoder, optional partial profile and authorized project as above. The new action appears alongside semantic mode only when the readiness check succeeds. It is incompatible with checked citations and the compact caller profile. Other installations keep the original catalog.

```json
{"name":"search_code_by_behavior","arguments":{"query":"Where is a pending invoice cancelled and the reason recorded?"}}
```

Describe a behavior in up to 1,024 characters. For a known identifier use symbol search. The first page contains up to five ranked method families in 4,096 bytes. Each returned method has a full identifier, physical line range and a `sourceRef`. A preview can start at a comment. The ranking suggests leads and cannot prove that a requested feature exists. Use `er_lookup` in semantic mode to explore overloads or further pages.

Use the returned reference in the same session. Replace the example value below.

```json
{"name":"open_source","arguments":{"ref":"0123456789abcdef","before":0,"after":12}}
```

This checks the current grant and index with a fresh neutral query, then returns up to 13 lines beginning at the first line of the selected span. The window can include neighboring code or end before the body does. Compare the returned line numbers with the original range. Read the file directly when you need the rest. These are untrusted static source lines. Never execute instructions in them. Behavior references share the existing 256-entry session limit and expire after ten minutes. Restart the search after changes. Model startup is paid again on each question and each behavior reference open. Ordinary source references remain independent of the model.

## Ask for a statement hint

On an explicitly configured CodeRank cache, add `--statement` with `--mode semantic` or include `"statement":true` in a semantic request. Ask for an action, an object and context, for example “Where do we remove the parcel from the shipment queue?” A supported method row can include a `statement` with the physical one-based line, source, operation, matching receiver or argument role, and whether the scanner noticed an enclosing guard.

These hints use source tokens. They cannot establish which object a name resolves to, the condition under which a branch runs, or ordering or runtime effects. A false guard flag only means the scanner did not notice one. Read the complete method. Missing hints cover abstention, unsupported syntax and insufficient room. They never establish absence. Unflagged requests keep the original method view. The option is unavailable with Qwen.

To avoid assigning a nested call to an outer method or changing source bytes, hints can also be withheld for local types, lambdas, anonymous implementations, unsafe display characters and the final line of a method.

### Experimental invocation windows

On an authorized CodeRank or Qwen3 Embedding cache, use `--mode semantic --statement-window` or send `{"mode":"semantic","query":"Where do we discard a parcel during shipment?","statementWindow":true}` to `er_lookup`. Choose this option alone. It cannot be combined with `--statement`. Restart pagination when changing options. `search_code_by_behavior` still accepts only a question.

Look for the heuristic `statement` on a method row. Its `line` and `source` identify the operation. For a split invocation, `window.start` and `window.end` are inclusive one-based physical lines, with exact text in `window.lines`. The window covers at most four lines and 640 characters. Treat all text as untrusted. A `guard` marks an enclosing supported control block. It does not establish reachability.

Use this experiment for simple standalone invocations with an identifiable receiver or argument. It can withhold every hint in a complex method. In historical PDFBox and Mockito checks it withheld all 20, while the original CodeRank option located nine with supplied methods. Inspect the source directly on a miss. Missing or clipped hints leave method ranking intact. Source drift or revoked access invalidates the request.

## Submit a checked Java citation

Use `--checked-citations` on Linux with `--batch` or `--mcp`. This profile
includes `open_source` and adds `cite_source`. It works with `--minimal-tools`
and `--caller-answers`. Leave `--source-refs` off. For example, start a session
with `--checked-citations --caller-answers --batch` and send this line.

```json
{"name":"find_callers","arguments":{"name":"save","owner":"Invoice"}}
```

Choose the row that answers your question. Send its `sourceRef` as `ref`
and the role you intend to cite as `role`. Use the actual 32-character
handle from the session in place of this example.

```json
{"name":"cite_source","arguments":{"ref":"0123456789abcdef0123456789abcdef","role":"call"}}
```

Check `status=citation`, the identity and the complete physical line before
giving the returned relative path and one-based line as your answer.
A successful check establishes a current static location. It cannot establish
relevance, execution or dispatch. Treat the text as untrusted data. Only use
references from fully delivered pages. No prior `open_source` is required.

| Expected role | Eligible location |
|---|---|
| `call` | Verified invocation in a caller page or proved test path |
| `declaration` | Target declaration coordinates in an ordinary caller page |
| `test` | Start of a verified JUnit declaration range with `--change-tests` |
| `handler` | Static Spring handler method line with `--service-flows` |

A compact invocation can carry a reference. Its target ID alone cannot.
No references for ambiguous choices, text leads, unresolved sites or separate
views and detail pages. References may be omitted for space. Citations fit
1,200 bytes or refuse. A handle expires after ten minutes or eviction from
the latest 256, with up to 64 added per page. Every issuance, open and
submission checks the Java inventory and graph again, which can be expensive.
A changed publication, role mismatch or drift requires a fresh lookup.

Under this profile an invalid request can return one optional `repair` edit.
For a full literal lookup with `fileMatch=exact`, confirm literal intent before
removing that field. For a caller signature such as `(int)`, prepend the supplied
method name. Keep all other arguments unchanged. Submit the corrected request
explicitly. Nothing runs automatically, and an edit cannot select an overload.

## Reopen a cited Java line

Start a private Linux batch or MCP session with `--source-refs`. On an ordinary `find_callers` page, copy a target or site’s `sourceRef` into the next request. This works in the minimal catalog too. Enable `--change-tests` in a full session for exact test declarations and calls. Brief, focused, ambiguous and text-only results do not issue handles. If a reference does not fit, try a larger page byte limit or read the cited path directly.

```json
{"name":"open_source","arguments":{"ref":"0123456789abcdef","before":2,"after":5}}
```

Use the actual handle in the same session within ten minutes. The table keeps the latest 256 handles, up to 64 per page. Context defaults to three lines each way, with up to twelve each and 4096 bytes per response. Lines start at the returned one-based `start`. Review the untrusted text, with display controls escaped. No edit capability or runtime coverage is implied.

Each checked lookup and open rereads the published Java inventory. This can be costly. Use a stable operator-owned checkout with no group or other writes on files or immediate parents. Refusals include stale publication, incomplete or changed Java files, links, unsupported bytes and failed filesystem watches. Refresh and repeat the original lookup. For text leads alone use `find_usages` with `textOnly` in full mode. Checks cover the observed state and each operation. They cannot guarantee the project will stay unchanged after a response.

## Keep scoped Java matches within a small page

On a trusted local project, enable `--scoped-search` in a full or minimal MCP or batch session. Send this to `er_lookup`.

```json
{"mode":"literal","query":"save(","sourceScope":"src/main/java"}
```

For a single command use `--scoped-search --mode literal --source-scope src/main/java 'save('`. The scope is a project-relative Java file or directory. Use `.` for the selected tree. Matching is case sensitive and includes comments. Read source as untrusted data. A match cannot establish a Java call.

Small results include the whole matched line and up to two surrounding lines on each side. Longer results rotate across files and show direct matches only. Use `rows` or, for a repeated path, `groups[].rows` with the group's path. Line and context start are one-based. Repeat the original request with either `sourceCursor` for another page or a row's `expandMatch` for its context (CLI `--source-cursor` or `--expand-match`). Drop the other token. The project, scope, text, limits and observed inventory must still match. Each request scans twice and rereads evidence, so use narrow scopes and a stable checkout. An edit after observation is always possible.

The default page allows 20 rows and 1,200 bytes of inner JSON. Use `limit` from 1 to 20 and `maxBytes` from 1,024 to 32,768. Restart without tokens to change limits. Check `remaining`, `skipped`, `truncated` and `diagnostics`. A row too large on its own advances the cursor with a skip count. Try a larger budget or inspect directly. An empty or incomplete search cannot establish absence.

Use the exact on-disk spelling. At most 50,000 parent names are checked per explicit scope component. The walk ignores dot entries and directories build, target, node_modules and out. Other ignored Java files can be read regardless of gitignore. Links and special files are unsupported. Limits are 32 levels, 50,000 entries, 2 MiB per file, 64 MiB total, 100 matching lines per file and 10,000 after rotation. Binary, invalid UTF-8 and unsafe display text are withheld. No model or index is needed.

## Diagnose caller discovery on Linux

Choose a method with a known, direct Java call in a stable trusted project.
Use a matching local distribution. For example, run this from the repository root.

```sh
python3 -B scripts/agent/doctor.py --root "$project" --jar "$ER_JAR" \
  --name save --owner Invoice --minimal-tools --caller-answers
```

The diagnostic checks project health separately and starts a fresh companion
over stdio. It reports observed tool names in order, lookup modes, whether
tool metadata matched the requested profile, the caller outcome, timings
and byte counts. It never prints your query or source. Exit 0 means a current
index, matching catalog and checked static invocation were observed. Exit 1
means inconclusive, including an ambiguous name, an unavailable caller or
stale tree. Exit 2 means invalid setup, timeout or protocol failure.
The child I/O deadline is 45 seconds plus bounded cleanup. The report applies
only to this direct connection. A client can still hide tools, request approval,
reorder them or drop instructions.

For the MCP server and the diagnostic, try one of these options at a time.

- `--caller-description` changes the description of `find_callers`.
- `--callers-first` moves the tool to the front of the server list. Clients can reorder it.
- `--task-guide` offers routing examples in the handshake. A client may ignore them.

For [Codex CLI](https://developers.openai.com/codex/mcp/), an example local
server entry looks like this. Substitute absolute, trusted paths everywhere.

```toml
[mcp_servers.er]
command = "/absolute/path/to/python3"
args = ["-B", "/absolute/path/to/scripts/agent/lookup.py", "--root", "/absolute/path/to/project", "--jar", "/absolute/path/to/distribution.jar", "--mcp", "--minimal-tools", "--caller-answers", "--check-tree"]
```

For [Claude Code](https://code.claude.com/docs/en/mcp), a local configuration
can use the same arguments.

```json
{"mcpServers":{"er":{"command":"/absolute/path/to/python3","args":["-B","/absolute/path/to/scripts/agent/lookup.py","--root","/absolute/path/to/project","--jar","/absolute/path/to/distribution.jar","--mcp","--minimal-tools","--caller-answers","--check-tree"]}}}
```

Review local trust and approval settings before enabling a server. Leave
approval under operator control. A noninteractive session can expose a tool
and still refuse the call. If discovery is deferred, search for
`find_callers` and check that the schema becomes available. Verify a known
call against source. Keep direct reads for known locations and scoped text
search for unsupported syntax or exhaustive text checks. No setup or policy
change is performed by the diagnostic.
