# Effective Retrieval

Effective Retrieval is a local-first, plugin-first retrieval graph for large
enterprise Java monoliths. The core runtime owns stable artifact and link
contracts, local indexing, graph snapshots, retrieval controls, diagnostics, and
CLI/MCP surfaces. Technology knowledge lives in separate plugins. Every fact the
platform serves is deterministic and evidence-backed: artifacts and links carry
producer, source location, and extraction reason, and framework facts always
outrank lexical hits, summaries, or guesses.

---

## AI Quick Card

| Field | Value |
|-------|-------|
| **Purpose** | Structural code retrieval for AI agents & developers navigating large enterprise Java monoliths |
| **Model** | Evidence-backed graph of `Artifact` nodes + typed `Link` edges |
| **Build** | Java (release **25**), single Maven reactor of **42 modules**, `./mvnw clean verify` |
| **Storage** | Lucene `FSDirectory` index + immutable versioned graph snapshot (local-first, offline) |
| **Surfaces** | MCP server (stdio JSON-RPC) + CLI, sharing one service layer |
| **MCP tools** | **13** core (default) + **17** more at advanced tier (`ER_MCP_TOOL_TIER=advanced`); full registration = **30** |
| **Plugins** | **25** framework/format plugins via `ServiceLoader<RetrievalPlugin>` |
| **Config** | Per-repo `retrieval-profile.yml` |

---

## Table of Contents

1. [Modules](#modules)
2. [Agent Surface](#agent-surface)
3. [Key Capabilities](#key-capabilities)
4. [Build & Verify](#build-and-verify)
5. [Running It](#running-it)
6. [Per-Project Configuration](#per-project-configuration)
7. [Documentation Map](#documentation-map)
8. [Project Governance](#project-governance)

---

## Modules

The build is a single Maven reactor of **42 modules** (see the root `pom.xml`;
Java, compiler release 25): 12 core/infrastructure modules, **25 plugins**, the
optional LLM review module, the sample corpus, `retrieval-size-guard` (test-only,
no production Java: it holds the three churn-leader classes to an exact line and
public-method count at `test`, and sits at position 2 so it fails fast),
`retrieval-coverage-aggregate` (a source-free module hosting the reactor-wide
JaCoCo aggregate report; hosts no gate itself, but its report is a gate input)
and `retrieval-coverage-guard` (test-only, no production Java: it reads that
aggregate at `verify` and enforces the reactor-wide per-class coverage floor). See
[`ARCHITECTURE.md`](ARCHITECTURE.md#3-module-map) for the full map.

- `retrieval-bom`: dependency alignment for all modules.
- `retrieval-core-api`: stable public records, retrieval contracts, and the
  plugin SPI.
- `retrieval-core-runtime`: schema registry, plugin catalog, project profile,
  file selection, freshness, diagnostics, indexing orchestration, and the
  shared retrieval services.
- `retrieval-index-lucene`: phased exact/probe/BM25F artifact search over a
  local Lucene index.
- `retrieval-graph-snapshot`: immutable, versioned graph snapshot and traversal.
- `retrieval-cluster-api` / `retrieval-cluster-core`: graph clustering (Leiden
  community detection by default, weakly-connected components as the fallback).
- `retrieval-java-parse`: pluggable Java parse seam (two-layer AST abstraction +
  ASM/symbol-solver enrichers).
- `retrieval-cli` / `retrieval-mcp`: human and agent surfaces over the same
  shared service layer.
- `retrieval-distribution`: the shaded distribution jar.
- `retrieval-review-llm`: optional advisory LLM review layer (off the retrieval path).
- `retrieval-tests`: cross-module contract, golden, quality, and real-monolith suites.
- `samples/sample-enterprise-app`: the enterprise fixture corpus used by tests.
- **25 framework/format plugins** — full catalog with artifact kinds, link
  types, and specialized-vs-generic classification in
  [`PLUGINS.md`](PLUGINS.md#8-plugin-catalog). SQL migrations are covered past
  `CREATE TABLE`: a file with `ALTER TABLE`, `CREATE INDEX` or `MERGE` statements
  is a `sql.script` linked to the tables it creates and changes (feature 509).

Dependencies must be enterprise-friendly by default: Apache-2.0, MIT, BSD, and
ISC. JUnit is retained as an explicit test-scope exception.

## Agent Surface

The MCP server exposes a tiered tool surface (set `ER_MCP_TOOL_TIER=advanced`
to widen it):

- **Core tier: 13 tools** (the default) — the everyday subset:
  `search_artifacts`, `search_source`, `get_code_fragment`, `resolve_symbol`,
  `assemble_fix_context`, `assemble_related_context`, `impact`,
  `recommend_tests`, `get_architecture`, `traverse`, `check_facts`,
  `get_tool_docs`, and `read_cached_result`.
- **Advanced tier: 17 additional tools** (13 + 17 = **30** registered) — set
  `ER_MCP_TOOL_TIER=advanced`:
  `assemble_review_context`, `describe_artifact_structure`, `detect_smells`,
  `explain_related`, `explain_stack_trace`, `find_unreferenced`, `get_artifact`,
  `get_cluster_info`, `get_plugin_info`, `get_test_coverage`, `manage_project_index`,
  `manage_snapshot`, `quality_report`, `query_graph`, `structural_search`,
  `trace_boundary_flow`, `validate_refactoring`.
- `get_tool_docs` (expanded per-tool documentation) and `read_cached_result`
  (resumable retrieval of deferred large responses) are **Core** tools, listed
  above — they are not a separate meta tier.

The flagship one-call tools are `assemble_related_context` (a deterministic
context packet around any artifact) and `assemble_fix_context` (an
evidence-backed change packet with tests, risk, and do-not-touch signals).
Oversized responses are never silently truncated: automatic deferred delivery
(MADD) caches the exact full result and returns a stats envelope plus a
`resultHandle` that `read_cached_result` serves in full, by section, or as a
summary — without re-running the tool.

The CLI shares the exact same service layer as MCP (one code path, byte-equal
payloads where both surfaces serve JSON) and additionally offers a `q` command
that compiles a small S-expression query grammar to the regular CLI commands.

## Key Capabilities

- **Deterministic, evidence-backed facts**: every artifact and link names its
  producer, source file, and extraction reason; framework facts are never
  outranked by text scoring.
- **Confidence ladder**: links carry EXACT / INFERRED / HEURISTIC / MANUAL
  confidence, and inferred edges expose their resolution strategy and
  candidate count instead of pretending certainty.
- **Change safety**: `impact` (one artifact, a list of up to 50, or the
  artifacts your local git diff touches, with each dependent naming the origins
  it was reached from), `validate_refactoring`, `recommend_tests`, and
  the deterministic change-risk block (rule-weighted sub-scores with reason
  codes, externalized to `.er/risk-rules.yaml`) close the
  trace-validate-verify loop.
- **Proof traces**: `explain_related` explains *why* two artifacts are related
  with per-hop evidence and confidence bands; `trace_boundary_flow` walks from
  HTTP entrypoints or database tables.
- **Search quality**: phased exact/probe/BM25F field-aware ranking, with an
  opt-in identifier-aware tokenization mode (`pluginSettings.search.tokenization`)
  that splits identifiers on the index side so a natural-language word can reach
  the code it names; the mode is stamped into the index and a mismatch is refused
  rather than served. Plus a per-field ladder for multi-token symbol queries,
  negative-query suppression, and structured query controls
  (kind/producer/path/token filters). Subject-anchor promotion is on by default
  since feature 483. The rows of the types a query names move directly below the
  leading row, and rank 1 is unchanged. Turn it off with `subjectAnchor=false`
  or `--no-subject-anchor`. An opt-in doc sink (`docSink=true` or `--doc-sink`, feature
  506) moves lexical documentation rows below lexical code rows without removing
  any; graph-appendix rows keep their places. An opt-in BM25 tail (`bm25Tail=true` or
  `--bm25-tail`, feature 508) lets a multi-token query whose probe answered also run
  the full-text lane, with its new rows appended below the probe rows in the lane's
  ranked list (later steps such as role demotion and the subject anchor still apply). When no query token names an indexed
  identifier (or, for one identifier-shaped name that is not a file, the resolver
  finds none), `search_artifacts` and a
  `resolve_symbol` no-match both set `noExactMatch: true` (feature 507), and a
  one-token search adds a hint to the resolver's near misses.
- **Graph structure**: Leiden clustering by default, an edge-type registry
  derived from plugin `linkTypes()` declarations, and negative-constraint plus
  uncertainty surfacing so agents see what the graph does *not* know.
- **Fast iteration**: incremental re-indexing is shipped (per-file fact cache,
  unsafe-plugin skip, incremental Lucene commit and graph snapshot), and the
  committable snapshot bundle gives cold-start import/export across machines.

## Build And Verify

```bash
./mvnw clean verify
```

The wrapper enables Maven reactor parallelism by default (`.mvn/maven.config`:
`-T 1C`). JUnit 5 also runs tests concurrently inside each module; tests that
mutate JVM-global state must use `@Sequential` (see
in-JVM parallel with `-Der.junit.parallel=false` when debugging flakes.

Quality has priority over speed: implementation shortcuts are not complete if
they reduce correctness, evidence, maintainability, reproducibility, test
quality, or required review scope.

## Running It

See CLI option validation for command-specific controls and compatibility rules.
See CLI service ownership for embedded facade lifetimes and launcher cleanup.

There are two supported launch paths, and neither is a bare `java -jar`.

**CLI — `index.sh`, at the repository root.** It is the launcher this project
controls end to end: it builds the shaded jar on first use, then execs it with a
JVM memory policy it has *proved* the running JVM accepts.

```bash
./index.sh /path/to/project index
./index.sh /path/to/project search "OrderService" --format plain
```

Before exec it takes one `-XX:+PrintFlagsFinal` listing of the `java` it is about
to run and, per flag, passes `-XX:+UseCompactObjectHeaders` and
`-XX:+UseStringDeduplication` only where that JVM both has the flag and does not
already default it on — an unrecognised `-XX:` aborts JVM startup before `main`,
so it never passes one on faith. It adds `-XX:MaxRAMPercentage=50` only when
neither `JAVA_OPTS` nor `JAVA_TOOL_OPTIONS` already carries a heap term; your own
`-Xmx` always wins. Every option it contributed is reported once on stderr as an
`er.jvm.launcher:` line, so a recorded run says what it ran with. `JAVA_OPTS` is
added to, never replaced.

for the client config, the same memory policy as pasteable `args`, and the
`JAVA_TOOL_OPTIONS` escape hatch for operators who cannot edit that config.

**Checking what a JVM actually got.** Any launch of the distribution jar writes a
short advisory to **stderr** — never stdout, which carries the MCP protocol — when
a memory closer is missing or the heap is below the advisory threshold. It is
advisory: nothing fails, and nothing is re-executed. To make it enforcing in a
CLI context, set `ER_JVM_GATE=strict`, which turns a violation into a non-zero
exit; it is deliberately inert for the stdio server, which must stay startable.

**CLI exit codes.** The commands that produce or install a generation (`index`,
`index reindex`, `snapshot import`) exit by the state they published:

| Exit | Meaning |
|---|---|
| 0 | the generation is healthy (`FRESH`, or `STALE`/`INCOMPATIBLE`/`NOT_INDEXED` as before) |
| 1 | `FAILED`: nothing was published; the prior generation keeps serving |
| 2 | a usage error |
| 3 | the generation was published but is degraded (`PARTIAL` or `INVALID`); stderr names the causes |

`--degraded-ok` accepts a degraded result with exit 0. Read-only commands
(`status`, `index status`, `index diagnose`, `snapshot export`) never exit 3. In
`--format json`, `ok` is true exactly when the exit code is 0, and a degraded
result adds `degraded: true` and `degradedCauses`.

**Skip receipts.** `index receipts --path <file>` answers, per plugin, whether the
served generation produced artifacts from a file, processed it without any,
skipped it (with the code and reason: `too_large`, `parse_failed`, `unreadable`,
`other`) or could not tell. Without `--path` it lists every receipt, filterable by
`--reason` and `--plugin`, 50 per page (`--limit` up to 500, `--cursor` for the
next page), and every page carries the same totals. The MCP equivalent is
`manage_project_index action=receipts`. Answers come from the persisted
generation only; a path outside the project root is refused.

## Per-Project Configuration

Repository-specific conventions live in a `retrieval-profile.yml` at the project
root: `include`/`exclude` globs, named source roots, per-plugin config blocks
(`pluginSettings.<pluginId>`), clustering opt-in, redaction, and manual links.
Plugins are discovered via ServiceLoader — there is no global on/off key;
opt-in plugins activate through their settings block.
Plugins must never hard-code one application's directory layout. See
[`PLUGINS.md`](PLUGINS.md#9-per-project-configuration) for the full key reference
and examples.

## MCP Call Trace (Operator Instrument)

Off unless you ask for it. Naming a directory turns on a local, append-only JSON
Lines record of the MCP `tools/call` traffic a server handles:

```bash
export ER_MCP_TRACE_DIR="$HOME/.er-traces/$(date +%Y%m%d)"   # read once, at server start
er link-census [--project-root <path>] [--json] [--semantic-group-expand]
er mcp-trace --dir "$HOME/.er-traces/20260901" [--json] [--generation <id>]
```

`link-census` (feature 371) reports, per link type, how many edges producers emitted and **which
automatic operations follow it** — the empty set stated explicitly, because a link type nothing
follows is the number an operator needs. Produced counts are generation-bound; the tier and consumer
columns are live at census time, and the output says so.

`mcp-trace` is a different command from `trace` (the graph path-trace) and
summarises a directory of records into four counts, each published with the
population it was computed over: composite-versus-primitive trajectories,
repeat-call incidence, hit-list follow-through, and identifier-shaped arrivals
at the source-search surface. It also reports the **index census** (feature 381):
per session, whether a generation was bound and how many artifacts and navigable
links it held.

**Why the census is there.** A shape-only record cannot tell *the agent got
nothing* from *there was nothing to get*: a not-found read is recorded as
`outcome: ok`, `errorCode: null`, `resultBytes: 333`, because the diagnostic
travels inside the payload the schema deliberately does not record. The census
answers it **without a threshold** — `state: "bound"` with `artifactCount: 0`
says the index was empty; the same state with `artifactCount: 41032` beside a
session of empty answers says the agent asked badly. Four facts, four encodings,
no sentinel: `0` is never an absence, `null` is never a zero, and *no census was
taken* is the ABSENCE of the line, which no value can imitate.

**What the record contains** — tool name, which *declared* parameters were
present and of what kind, a digest of the arguments, four derived booleans on
mapped parameters, timing, sizes, deferral, outcome, generation, session,
sequence; and one census line per session carrying a state, a generation id and
two counts.

**What it never contains** — any argument value. Not the query string, not a
path, not a nested object key, not even the *name* of an undeclared top-level
key, nor the name of an *unregistered tool*: all of those are caller-controlled
text and are counted rather than recorded. The digest supports equality only and
is **not** anonymization; the control that matters is that the record never
leaves the machine.

Enabling it does not change a single byte of any response, performs no index
status probes, and a trace failure never fails a tool call — all three are tested
properties, not intentions. The census is free by the same rule: it reads the
status object the server had *already* computed for `initialize` and invokes the
status supplier zero additional times. Tracing covers the MCP tool-call path only;
command-line invocations are deliberately not recorded.

The generation on an entry is the **last one the server observed**, not a fresh
reading: probing per call would make an observe-only feature write durable state
and contend for the indexer's cross-process lock. A generation change that
nothing else notices is therefore invisible to the trace.

## Documentation Map

See [ARCHITECTURE.md](ARCHITECTURE.md), [PLUGINS.md](PLUGINS.md), [LICENSE](LICENSE) and [NOTICE](NOTICE).
