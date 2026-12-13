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

## Key Capabilities

| Question | Relevant capabilities |
|---|---|
| Where is a symbol or concept implemented? | Exact/probe/full-text search, symbol resolution, lexical source fallback |
| How does a request reach persistence? | Entrypoint links, bounded traversal, relationship and boundary-flow explanations |
| What might a change affect? | Impact by artifact, multiple origins or Git diff; refactoring validation; risk reasons |
| Which tests relate to this code? | Test-to-code links, recommendations and confidence-labeled coverage |
| What context should an agent read? | Related/fix context packets, source fragments, follow-up handles |
| Can I trust this generation? | Status, diagnostics, quality reports, extraction/skip receipts |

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
