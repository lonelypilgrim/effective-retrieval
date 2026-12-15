# Effective Retrieval

Effective Retrieval builds a local, evidence-backed code graph for large enterprise
Java projects. It connects source declarations, framework configuration, entrypoints,
database access and tests so developers and AI agents can find code, follow a flow,
and assess a change with source citations.

## AI Quick Card

| Field | Current implementation |
|---|---|
| Purpose | Structural code retrieval and change analysis for enterprise Java |
| Model | `Artifact` nodes, typed `Link` edges, evidence and explicit confidence |
| Build | JDK **25**, Maven; **42 modules** |
| Storage | Local Lucene index and immutable graph snapshots |
| Extensions | **25 plugins**, discovered with `ServiceLoader<RetrievalPlugin>` |
| Interfaces | CLI and MCP stdio server over shared retrieval services |
| MCP tools | Core tier **13 tools** by default; advanced adds **17** = **30 registered** |
| Configuration | `retrieval-profile.yml` in the project being indexed |

## Table of Contents

- [Goal and Philosophy](#goal-and-philosophy)
- [Build and Verify](#build-and-verify)
- [Running It](#running-it)
- [Agent Surface](#agent-surface)
- [Key Capabilities](#key-capabilities)
- [Per-Project Configuration](#per-project-configuration)
- [Modules](#modules)
- [MCP Call Trace](#mcp-call-trace)
- [Project Governance](#project-governance)
- [Documentation Map](#documentation-map)

## Goal and Philosophy

The goal is to make code navigation and change analysis depend on inspectable
facts, with enough context to decide what to read or verify next.

- **Evidence first.** Artifacts and relationships identify their producer,
  source and extraction reason. Location precision and confidence are explicit.
- **Plugin first.** Plugins own technology knowledge; core owns indexing,
  storage, retrieval and delivery. Plugins compose through public contracts.
- **Deterministic facts.** Parsing, linking and ranking run without an LLM.
  Optional LLM review produces advice outside the fact path.
- **Local operation.** Indexes and snapshots live with the indexed project.
  Ordinary indexing and retrieval require no hosted graph or embedding service.
- **Honest coverage.** Freshness, failed extraction, skipped files, ambiguous
  resolution and unavailable evidence affect how an answer should be used.
- **Bounded answers.** Retrieval returns ranked, limited results and follow-up
  handles so agents can inspect source without loading an entire repository.

Static analysis has limits: reflection, runtime wiring, unresolved dependencies
and unmodeled formats can leave gaps. An empty result alone does not prove that
code or a dependency does not exist. Check index readiness, scope and diagnostics.

## Build and Verify

Prerequisites: **JDK 25** and **Apache Maven on `PATH`**. The current `mvnw` script
is a shim for installed Maven; it does not download Maven.

```bash
./mvnw clean verify
```

This builds the shaded CLI/MCP JAR and runs unit, contract, graph-fixture,
packaged-JAR and coverage checks. The root POM sets compiler release 25.
Maven uses `-T 1C` from `.mvn/maven.config`; JUnit also runs concurrently.
Use `-Der.junit.parallel=false` to disable in-JVM parallelism when debugging.

A target application can be indexed from source. Its compiled classes and
explicit dependency JARs can improve Java resolution; see
[Java parsing configuration](PLUGINS.md#java-parsing-and-search-settings).

## Running It

### CLI

Run the launcher from this checkout, passing the project you want to index:

```bash
./index.sh /absolute/path/to/project index
./index.sh /absolute/path/to/project status --format json
./index.sh /absolute/path/to/project search "OrderService" --format json
./index.sh /absolute/path/to/project plugins config-schema java-source --format json
```

`index.sh` builds the shaded JAR on first use if necessary. It probes the selected
JVM before adding compact-header and string-deduplication flags, respects heap
options in `JAVA_OPTS` and `JAVA_TOOL_OPTIONS`, and reports its choices on stderr.
`ER_JVM_GATE=strict` makes JVM-policy violations fail CLI launches; MCP startup
keeps the policy advisory. See the MCP operator guide
for detailed memory-policy and troubleshooting rules.

### Agent lookup

Use the optional [local CLI and MCP companion](scripts/agent/README.md#lookup-by-file-symbol-literal-or-description) to start with one query. It chooses a search mode and returns bounded source locations. [File mode](scripts/agent/README.md#find-files-in-the-working-tree) finds current paths without indexing. Run [--project](scripts/agent/README.md#select-a-project-once) to check the selected root and index freshness.

For direct Java invocations, use [find_callers](scripts/agent/README.md#find-direct-java-callers) with a method name and optional owner, signature or test scope. Add [--intent declaration or --intent callers](scripts/agent/README.md#choose-a-declaration-before-citing) for explicit overload choices and guidance on what the agent can cite. If the companion reports `snapshot_limit`, try [--native-callers](scripts/agent/README.md#read-large-indexes-in-java) with a matching JAR. Use [find_usages](scripts/agent/README.md#combine-direct-calls-and-current-java-text) to include matching lines from the working tree.

For a Spring MVC route, try [trace_service_candidates](scripts/agent/README.md#trace-a-service-interface) after a full index. It follows static interface overrides and distinguishes repository call evidence from source observations. Use `--trace-service /books --verb GET` or enable `--service-flows` for MCP.

For a proposed Java change, the experimental [find_change_tests](scripts/agent/README.md#choose-tests-for-a-java-edit) operation returns cited JUnit paths to a selected method. It runs no tests. Enable it explicitly with `--change-tests` for MCP or use `--tests-for NAME` on the CLI.

After editing Java, use [--check-tree](scripts/agent/README.md#check-the-java-tree-before-citing) to detect changed, added and removed sources before citing callers. Use `--usages` for current text when proof is stale. For incremental diagnostic parity, the indexer offers `ER_STRICT_INCREMENTAL_DIAGNOSTICS=1` with full plugin processing and incremental Lucene writes on eligible changes.

With `--intent callers`, [repeated calls](scripts/agent/README.md#read-repeated-calls-on-a-line) can include method columns. Heuristic receiver locations remain unverified. For a small display, [--brief](scripts/agent/README.md#fit-evidence-in-a-small-display) returns whole citations within 1,200 bytes or an explicit refusal. Use [--batch](scripts/agent/README.md#repeat-queries-in-one-process) for repeated terminal queries. For an empty search, [check the suggested follow-up](scripts/agent/README.md#recover-from-a-miss). The companion is separate from the packaged tool catalog.

### MCP server

Build first, then configure a stdio MCP client. Replace both absolute paths below.
This example targets JDK 25:

```json
{
  "mcpServers": {
    "effective-retrieval": {
      "command": "java",
      "args": [
        "--add-modules", "jdk.incubator.vector",
        "--enable-native-access=ALL-UNNAMED",
        "-XX:+UseCompactObjectHeaders",
        "-XX:+UseStringDeduplication",
        "-XX:MaxRAMPercentage=50",
        "-jar",
        "/absolute/path/to/effective-retrieval/retrieval-distribution/target/retrieval-distribution-0.1.0-SNAPSHOT.jar",
        "serve"
      ],
      "env": {
        "EFFECTIVE_RETRIEVAL_ROOT": "/absolute/path/to/project"
      }
    }
  }
}
```

Index that project with the CLI before retrieval. The environment variable lets
the server bind its persisted index; read `initialize.instructions` for the
actual readiness and freshness state. To expose advanced tools, also set
`ER_MCP_TOOL_TIER=advanced` in the client environment and restart the server.
Keep stdout reserved for JSON-RPC; diagnostics and JVM advisories use stderr.

For producing commands (`index`, `index reindex`, `snapshot import`), exit **0**
accepts the result, **1** reports failure, **2** a usage error, and **3** a
published degraded generation (`PARTIAL` or `INVALID`). `--degraded-ok` accepts
the degraded result with exit 0; it does not repair the generation.

## Agent Surface

A useful retrieval loop is:

1. Check readiness and the indexed project before trusting results.
2. Find candidates with `resolve_symbol` for a known name or `search_artifacts`.
3. Read actual source with `get_code_fragment`; follow typed relationships or
   request a bounded context packet when the question spans files.
4. Answer with source paths and line ranges. Inspect confidence, missing
   evidence and degraded-state diagnostics before making an absence claim.

For a short terminal view, use the [compact search command](scripts/agent/README.md).
It groups matches by file and shows indexed lines alongside unverified
working-tree previews. Existing API defaults are unchanged.

**Who calls a method?** Supply the method name separately using
`resolve_symbol` with `{"name":"save","callerTargets":true}` or
`resolve --name save --caller-targets --format json`. Only `java.method` is
supported. Choose the intended declaration by its owner, signature and source.
Use `pkg.Store#save(int)` to narrow overloads and `Store#Run` for a capitalized
method. A clipped list may hide the intended owner. Ignore suggestions and
rows marked `callerTargetUnavailable`. If the index is stale or the scan is
incomplete, refresh or narrow the request before continuing.

To enumerate a large set, include `"callerPage":"first"` with `callerTargets`
or use `--caller-targets --caller-page first`. Repeat the same name, kind and
limit (integer 1–50, default 10), replacing `first` with each `nextCallerPage`.
This tool serves pages directly. Stay on one current generation. Ranks are absolute and `omittedCount` counts remaining rows.
The final candidate page has `truncated=false` and no next token, even if
only one row remains. A unique answer or checked absence ends the first request.
Report an interrupted walk as incomplete. On refusal, restart at the first
page and reduce the limit if the response was too large.

1. After explicit selection, pass `callerTarget.traverse` to `traverse`. The CLI
   equivalent is `traverse "$target" --direction reverse --link-types calls --max-depth 1 --max-paths 10 --format json`.
   Use exact artifact IDs as arguments. This step discovers possible callers.
   Its generation label reports freshness only. Empty results cannot prove disuse.
2. Confirm each candidate with advanced `explain_related` using `from` caller,
   `to` target, `direction` forward, `maxDepth` 1, `allowedLinkTypes` ["calls"]
   and `style` proof, or run
   `explain "$caller" "$target" --direction forward --max-depth 1 --link-types calls --style proof --format json`.
   Core-only clients without this check should mark proof unavailable.
3. Check one forward calls hop between those exact IDs, `invocationForm=direct`,
   `targetResolution=must`, EXACT or INFERRED confidence, and the caller's
   invocation site. Re-resolve the full signature. Require the same target ID,
   project and current publication across both resolutions and the proof.
   Discard changed or stale results. Static evidence cannot prove execution.

**Core tier: 13 tools** — `search_artifacts`, `search_source`, `get_code_fragment`,
`resolve_symbol`, `assemble_related_context`, `assemble_fix_context`, `impact`,
`recommend_tests`, `get_architecture`, `traverse`, `check_facts`, `get_tool_docs`,
and `read_cached_result`.

**Advanced tier: 17 additional tools** — `assemble_review_context`,
`describe_artifact_structure`, `detect_smells`, `explain_related`,
`explain_stack_trace`, `find_unreferenced`, `get_artifact`, `get_cluster_info`,
`get_plugin_info`, `get_test_coverage`, `manage_project_index`, `manage_snapshot`,
`quality_report`, `query_graph`, `structural_search`, `trace_boundary_flow`,
and `validate_refactoring`.

Use `get_tool_docs section=workflows` for workflows and
`get_tool_docs section=routing toolName=<tool>` for tool-specific routing.
Oversized responses can be deferred: read the returned `resultHandle` through
`read_cached_result` rather than re-running the original query. The shipped
[operator skill](skills/effective-retrieval/SKILL.md) describes the source-reading loop.

For a complete static coverage walk, call `get_test_coverage` with `artifactId` or
run `test-coverage <artifact-id> --project-root <path> --format json`.
Each page contains at most 100 entries. Merge `entriesDefaults` into each row
with row values taking precedence. Pass `pageInfo.cursor` back as `cursor`
or `--cursor` with the same subject and project until `pageInfo.hasMore` is
false. Keep the summary once. `followupHandle` is a display hint. Discard
the walk and restart after reindexing or switching projects.

Coverage defaults to direct delivery. On the active MCP project, request
`deliveryPolicy=defer` or `auto` to allow a cache receipt. Read that handle
with `delivery=full` and omit `include` and `maxResponseSize` to obtain
the entire page and its cursor. Explicit project roots return directly.
A refusal means the result is unavailable. Follow the diagnostic before
retrying. See the continuation contract.

For the 541 local evaluation,
the JVM option `-Der.testReferences=true` enables optional `testReferences` in JSON
coverage, recommendations and packet-only reviews of explicit production classes.
Each item identifies a test type and a source witness. The owner verifies local
test discovery. A reference proves neither invocation nor execution. Merge
`itemsDefaults` into each item, giving the item precedence. A missing or partial
section is inconclusive, including on old indexes or with extraction disabled.
A tight standard/full cached recommendation read can omit this section to keep
every original row. Read the same handle without the size override to recover
the canonical delivery. Normal operation leaves the evaluation disabled.

## Key Capabilities

| Question | Relevant capabilities |
|---|---|
| Where is a symbol or concept implemented? | Exact/probe/full-text search, symbol resolution, lexical source fallback |
| How does a request reach persistence? | Entrypoint links, bounded traversal, relationship and boundary-flow explanations |
| What might a change affect? | Impact by artifact, multiple origins or Git diff; refactoring validation; risk reasons |
| Which tests relate to this code? | Test-to-code links, recommendations and confidence-labeled coverage |
| What context should an agent read? | Related/fix context packets, source fragments, follow-up handles |
| Can I trust this generation? | Status, diagnostics, quality reports, extraction/skip receipts |

### Inspect skipped files

For a bound project, run `index receipts --path src/main/java/p/A.java` or
use advanced MCP `manage_project_index` with `action=receipts`, `projectRoot`
and `path`. Omit the path to list skips. Keep the same `reason` and `plugin`
filters when passing `nextCursor` as `cursor`. You may change `limit`.
Restart without a cursor after switching projects, generations or filters,
upgrading from older cursors or receiving an `index.receipt_cursor_stale` refusal.

A lookup distinguishes outputs, skips, matched files without output and
uncertain scope. `NOT_IN_SCOPE` means the inventory has no applicable evidence.
`RECEIPTS_UNAVAILABLE` means the listing cannot be verified. If the reason is
`sidecar_write_failed`, indexing succeeded but saving the optional receipts
failed. Check storage and force a full rebuild to restore attribution.
An incremental edit can return `carry_forward_unavailable` until then.
Wait for publication or recovery when the reason is `publication_unavailable`.

## Per-Project Configuration

Place `retrieval-profile.yml` in the **indexed project's root**. Standard layouts
have defaults; configure deviations explicitly. For example:

```yaml
pluginSettings:
  clustering:
    enabled: true
  sql-schema:
    roots: [db]
```

Plugins are discovered from the classpath. There is **no global plugin on/off
key**: some activate from matching files, and configurable fallback plugins
require explicit rules. File selection, roots, per-plugin settings and manual
links are explained in [Per-Project Configuration](PLUGINS.md#9-per-project-configuration).
Re-index after changing indexing settings.

## Modules

The **42-module** reactor contains 25 framework/format plugins, shared API/runtime,
Lucene and graph storage, Java parsing, clustering, CLI/MCP, distribution,
optional advisory review, tests, a sample application and quality gates.
See the [complete module map](ARCHITECTURE.md#3-module-map) and
[plugin catalog](PLUGINS.md#8-plugin-catalog).

## MCP Call Trace

Set `ER_MCP_TRACE_DIR` before starting the server to record local MCP call-shape
and index-census telemetry. CLI calls are not recorded. Records omit argument
values; argument digests support equality and are not anonymization.
Inspect records with `mcp-trace --dir <trace-directory>` through the CLI.
Tracing failures do not fail tool calls. For graph link counts and their consumers,
use the separate `link-census` command.

## Project Governance

Licensed under the **Apache License, Version 2.0**: [LICENSE](LICENSE) and
[NOTICE](NOTICE). The project elects the Apache-2.0 arm of JavaParser's dual
Apache-2.0/LGPL-3.0 licence. See licensing for provenance,
dependency policy and the model-licence ranking rule.


## Documentation Map

See [ARCHITECTURE.md](ARCHITECTURE.md), [PLUGINS.md](PLUGINS.md), [LICENSE](LICENSE) and [NOTICE](NOTICE).
