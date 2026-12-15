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

Use `er_lookup` to locate code, `find_callers` to verify direct Java calls, `find_usages` for additional text leads and `er_project` to inspect project status. The same operations are available in batch mode. Use [compact search](#read-a-compact-search-page) for a grouped terminal view. Query responses can contain source text and paths. Do not publish them.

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
- `tree_incomplete` withholds proof and gives limits. Address inaccessible paths, links, unsupported files or size limits. Use `find_usages` for current name matches. Its text groups are unverified leads. A missing or changing publication can also refuse graph access.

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

Read the handler and its invocation first. Each candidate includes the stored override from the implementation back to the interface. A single visible candidate still leaves runtime dispatch unknown. Check active profiles, bean selection and repository configuration separately.

- A `stored_call` identifies a repository method with checked call evidence. The extension field, if present, points from a Spring Data subinterface to the declared receiver type.
- A `source_observation` shows a field and operation spelling at a source line. A heuristic type hint with zero method candidates cannot identify a method declaration. Inspect the dependency in source before relying on overload resolution.
- A mapped table requires a literal table name and separate entity evidence. It does not imply database access or a particular read or write. A candidate without paths means the supported evidence stops before the table.

This operation loads the bounded graph and fact cache in Python even when native callers are enabled. It requires a complete Java inventory and refuses incremental publications. Force a full refresh if needed. Caps include 100,000 artifacts, 300,000 links, 4,096 inspected adjacency entries, eight handler interface targets, 16 candidate records, 16 paths and a 32 KiB reply. Unsupported source shapes, ambiguous calls and cuts can leave evidence incomplete. Inspect `limits` and use `trace_boundary_flow` and source inspection for additional context.

### Choose tests for a Java edit

For a proposed change to a known method, try the experimental `find_change_tests` operation. It combines the selected declaration, callers and JUnit method evidence in one response. It uses the checked Java tree even when other requests omit `--check-tree`. Use a stable, freshly indexed checkout. After editing, refresh the index before retrying.

```sh
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --tests-for save --owner demo.Ledger --signature 'save()'
python3 -B scripts/agent/lookup.py --root "$project" --jar "$ER_JAR" --change-tests --batch <<'REQUESTS'
{"name":"find_change_tests","arguments":{"name":"save","owner":"demo.Ledger","signature":"save()"}}
REQUESTS
```

Add `--change-tests` alongside `--mcp` to enable the same tool in an agent client. Omit it to keep the four default tools. You can add `--native-callers` with a matching JAR. The method name is required. Resolve ambiguity using owner and signature or a declaration path and line. Brief and detail projections are unavailable for this operation.

Read `origin` first. Each entry in `paths` gives the JUnit identity and invocation sites in call order. A direct path goes from the test method to the origin. A via path goes through one production method. Check each file and line. The separate `callers` list also includes direct sites without test identity. Treat `suggestions` as leads. Execution is always unknown. Inspect and run appropriate tests yourself.

Coverage is open. The operation examines a first page of up to ten caller sites per method, prioritizes up to three production intermediates using impact, and attempts up to three test identity checks per callee. It keeps up to 32 suggestions. It uses one page of recommendations per callee and returns up to 32 KiB of JSON. Check `limits` and use `find_callers` for additional sites. A miss can mean an unrecognized test, a longer chain, unsupported dispatch or a cut. Repeated tree scans can make this slower than a single caller query.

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
