# Effective Retrieval — Architecture

> Detailed architecture reference for the Effective Retrieval platform.
> the plugin system has its own deep-dive in [`PLUGINS.md`](PLUGINS.md); the
> project overview is in [`README.md`](README.md).

---

## AI Quick Card

| Field | Value |
|-------|-------|
| **What it is** | Local-first, plugin-first retrieval graph for large enterprise Java monoliths |
| **Language / build** | Java (compiler release **25**), single **Maven reactor of 42 modules**, `./mvnw clean verify` |
| **Core invariant** | Core modules **never** import plugin modules; all framework knowledge lives in plugins |
| **Data model** | `Artifact` (nodes) + `Link` (typed edges), both evidence-backed and deterministic |
| **Storage** | Lucene `FSDirectory` (artifact index) + immutable versioned graph snapshot (`graph-snapshot.v1`) |
| **Plugin discovery** | `ServiceLoader<RetrievalPlugin>` (JVM SPI) |
| **Surfaces** | MCP server + CLI, sharing **one** service layer (byte-equal JSON payloads) |
| **MCP tools** | Core tier **13** (default) + Advanced tier **17** more = **30** registered; widen with `ER_MCP_TOOL_TIER=advanced` |
| **Per-project config** | `retrieval-profile.yml` (source roots, naming patterns, plugin enable/disable, per-plugin blocks) — see [`PLUGINS.md`](PLUGINS.md) |
| **Determinism rule** | Framework facts always outrank lexical/BM25 hits; incremental and full rebuilds are byte-identical |
| **Confidence ladder** | `EXACT` > `INFERRED` > `HEURISTIC` > `MANUAL` |

**Reading order for an agent:** this file for the module map and pipelines →
for operational contracts (`evidence-rules.md`, `mcp-cli-contract.md`,
`plugin-sdk.md`, `test-quality.md`).

---

## Table of Contents

1. [Design Principles](#1-design-principles)
2. [Layered Overview](#2-layered-overview)
3. [Module Map](#3-module-map)
4. [Core Data Model & Contracts](#4-core-data-model--contracts)
5. [Indexing Pipeline](#5-indexing-pipeline)
6. [Incremental Indexing & Snapshots](#6-incremental-indexing--snapshots)
7. [Search Architecture](#7-search-architecture)
8. [Graph Structure & Clustering](#8-graph-structure--clustering)
9. [Agent Delivery Layer](#9-agent-delivery-layer)
10. [Freshness & Generation Coherence](#10-freshness--generation-coherence)
11. [Extension Seams](#11-extension-seams)
12. [Deferred / Out of Scope](#12-deferred--out-of-scope)
13. [Glossary](#13-glossary)

---

## 1. Design Principles

The architecture is a direct realization of the six constitutional principles.
Each row is a *load-bearing* constraint — code review rejects violations.

| # | Principle | Architectural consequence |
|---|-----------|---------------------------|
| I | **Plugin-First Modularity** | Core provides storage/index/graph/schema/transport only. `retrieval-core-*` has **zero** compile deps on `retrieval-plugin-*`. |
| II | **Stable Artifact & Link Contracts** | Deterministic string IDs; namespaced kinds/types (`java.class`, `injects`); no closed enums in core APIs. |
| III | **Evidence-Backed Retrieval** | Every artifact/link carries producer, project-root-relative path, source range, and extraction reason; missing evidence is stated, never faked. |
| IV | **Testable Graph Quality** | Fixture-based graph tests; exact assertions; **2:1 test-to-prod LOC budget** enforced per feature. |
| V | **Local-First MCP & CLI** | No network in the retrieval path; MCP JSON-RPC stdio framing; MCP and CLI share one service layer. |
| VI | **AI-Agent-Optimized Navigation** | Bounded, structured, resumable responses with stable IDs, confidence, rank, diagnostics, and follow-up handles. |

---

## 2. Layered Overview

```mermaid
flowchart TD
    subgraph Sources["Project sources (read-only, within configured roots)"]
        SRC["Java, XML, YAML, SQL, templates, JS, properties, .md"]
    end

    subgraph Plugins["Plugin layer — ServiceLoader<RetrievalPlugin> (25 plugins)"]
        AX["ArtifactExtractors"]
        LX["LinkExtractors"]
        RC["RoleClassifiers / summarize() / entrypointKinds()"]
    end

    subgraph Core["Core runtime (no plugin imports)"]
        PROF["Project profile + file selection"]
        COORD["IndexingCoordinator"]
        FC["Per-file fact cache"]
        SCHEMA["Schema + edge-type registry"]
    end

    subgraph Stores["Local stores"]
        LUCENE["Lucene FSDirectory index"]
        SNAP["Graph snapshot (immutable, versioned)"]
        CLUS["Cluster snapshot"]
    end

    subgraph Services["Shared service layer (single code path)"]
        SVC["RetrievalService / read-model packets"]
    end

    subgraph Surfaces["Agent + human surfaces"]
        MCP["MCP server (stdio JSON-RPC)"]
        CLI["CLI (+ q S-expression grammar)"]
    end

    SRC --> Plugins
    Plugins --> COORD
    PROF --> COORD
    COORD --> FC
    COORD --> LUCENE
    COORD --> SNAP
    COORD --> CLUS
    SCHEMA --> COORD
    LUCENE --> SVC
    SNAP --> SVC
    CLUS --> SVC
    SVC --> MCP
    SVC --> CLI
```

**Dependency direction is strictly downward.** Plugins depend on
`retrieval-core-api` only. Core-runtime depends on the API and the storage
modules (`retrieval-index-lucene`, `retrieval-graph-snapshot`,
`retrieval-cluster-*`) but never on a concrete plugin. Surfaces depend on the
shared service layer, not on storage internals.

---

## 3. Module Map

The reactor is **42 modules**: 12 core/infrastructure, 25 plugins, the LLM review module, the
sample corpus, two coverage-instrument modules that are the last two entries in `<modules>`, and
one size-guard module that is deliberately near the front.

**`retrieval-size-guard`** (feature 324) is a test-only module with **no production Java** that
freezes the three most-churned production classes — `RetrievalService`, `JavaRetrievalCli`,
`McpServerMain` — at an **exact** line count and public-method count, held in a committed
wildcard-free inventory. Growth fails the build and so does a measured value *below* the pin, so a
decomposition must lower the pin rather than leave slack. Unlike the two coverage modules its input
is source on disk, so it binds at `test` rather than `verify` and is declared at **`<modules>`
position 2** to fail within seconds; it must never move to the end, where
`CoverageInstrumentGuardTest` pins the aggregator and the coverage guard.

**`retrieval-coverage-aggregate`** (feature 322) is a source-free `pom` module whose only job is to
host JaCoCo's `report-aggregate` over the other 34 reporting modules plus `retrieval-tests`. It
still hosts **no gate of its own** — per-module coverage floors keep binding against each module's
own isolated report — but since feature 323 its report is no longer visibility-only: it is a **gate
input**.

**`retrieval-coverage-guard`** (feature 323) reads that aggregate at `verify` and enforces the
**reactor-wide per-class coverage floor** (LINE ≥ 0.50, BRANCH ≥ 0.50), with a committed, closed
exclusion list keyed by (class, counter, reason). It contains **no production Java** — all of it is
test sources — and it depends on the aggregator, which is what orders the two under the parallel
reactor. Read reactor-wide on purpose: measured per module, 78% of the classes below the floor are
in fact well covered by another module's tests.

### Core & contract

| Module | Role |
|--------|------|
| `retrieval-bom` | Dependency alignment (BOM) for every module. |
| `retrieval-core-api` | **Stable public surface**: `Artifact`, `Link`, `PluginDescriptor`, the `RetrievalPlugin` SPI + extractor interfaces, retrieval controls, and the plugin SDK helpers. This is the contract every plugin compiles against. |
| `retrieval-core-runtime` | Schema registry, plugin catalog, project profile, file selection, freshness, diagnostics, **`IndexingCoordinator`**, and the shared retrieval services. The orchestration brain. |

### Storage & structure

| Module | Role |
|--------|------|
| `retrieval-index-lucene` | Phased exact/probe/BM25F artifact search over a local Lucene `FSDirectory`. |
| `retrieval-graph-snapshot` | Immutable, versioned (`graph-snapshot.v1`) graph snapshot + deterministic traversal and link merging. |
| `retrieval-cluster-api` / `retrieval-cluster-core` | Graph clustering SPI + implementation (Leiden community detection by default; weakly-connected components fallback). |

### Java parsing

| Module | Role |
|--------|------|
| `retrieval-java-parse` | Pluggable Java parse seam — a two-layer abstraction over the Java AST with ASM/symbol-solver enrichers. Consumed by the Java-source plugin; keeps parser choice replaceable. |

### Surfaces & packaging

| Module | Role |
|--------|------|
| `retrieval-cli` | Human/agent CLI over the shared service layer; includes the `q` command that compiles a small S-expression query grammar to CLI commands. |
| `retrieval-mcp` | MCP JSON-RPC stdio server (`McpServerMain`); tiered tool surface; deferred-delivery caching (MADD). |
| `retrieval-distribution` | The shaded distribution jar (all plugins + surfaces). |
| `retrieval-review-llm` | Optional advisory LLM review layer (local-LLM-backed context assembly); **not** on the retrieval path. |

### Testing & samples

| Module | Role |
|--------|------|
| `retrieval-tests` | Cross-module contract, golden, quality, and real-monolith test suites. |
| `samples/sample-enterprise-app` | The enterprise fixture corpus used by graph-fixture tests. |

### Plugins (25)

Enumerated with artifact kinds, link types, and specialized-vs-generic
classification in [`PLUGINS.md`](PLUGINS.md#8-plugin-catalog).

---

## 4. Core Data Model & Contracts

Two record types are the entire public graph vocabulary. Everything an agent
receives is derived from them.

### Artifact (graph node)

A retrievable unit of code/config knowledge. Fields (see
`retrieval-core-api/.../model/Artifact.java`):

- **Deterministic string ID** — stable across rebuilds; agents pass it between calls.
- **Kind** — namespaced string (`java.class`, `spring.bean`, `db.table`, `entrypoint.profile`, …). Registered, never a closed core enum.
- **Module scope**, **summary** (plugin-derived via `summarize()`), and **searchable text**.
- **Producer** — the stable plugin/component id (with version when available).
- **Generation** — the index generation that produced it.
- **Evidence** — project-root-relative source path + 1-based inclusive line range (e.g. `L256-L412`), or an explicit approximate/partial marker.

### Link (typed graph edge)

A directed, evidence-backed relationship. Fields:

- **Source ID**, **target ID**, **type** (namespaced: `injects`, `renders`, `writes`, `invokes_service`, `calls`, …).
- **Confidence** — `EXACT` / `INFERRED` / `HEURISTIC` / `MANUAL`. Inferred edges expose their resolution strategy and candidate count instead of pretending certainty.
- **Evidence** + **producer** + **generation**.
- **Default walk** — two kinds of link stay out of an unscoped walk until the request asks for them. The `lexical.*` links need `includeLexical`. A link whose `fields` carry `defaultWalk: "exclude"` (core-api `LinkFacetFields`, feature 490) needs an explicit link scope naming its type, or the surface's widen control (`impact`'s `includeImportOnly`). Today the second kind is `java-source`'s import-only `references_type` links. `graph-snapshot`'s `DefaultWalkPolicy.counts` is the one predicate. Every unscoped walker calls it (impact, path, `reaches`, traverse, flow, `query_graph`), and so does every liveness count (`find_unreferenced`, the orphan and untested-impact smells). `DefaultWalkPolicyCallSitesTest` pins the callers. A link's `fields.sites` are copied onto `traverse`/`explain_related` rows as `linkSites`. The plugin-declared served keys of a link's `fields` (feature 529, `LinkTypeSemanticContribution.servedLinkFields()`, accepted by `LinkTypeGroupRegistry`) are copied onto `impact` rows, `traverse` paths and path-mode hops, and `explain_related` proof hops as `linkFields` through the one `LinkFieldProjection` the factory hands the service's `GraphTraversalService`. Each `explain_related` proof hop is built from the link the walk actually crossed (feature 530, `TraversePath.crossedLinks`, never served by `traverse`), so a hop crossed against its link's direction serves that link's band, labels, `linkSites`, `linkFields` and evidence, and says `"reversed": true`. A link marked `defaultWalk: "leaf"` (feature 492) counts everywhere, but the unscoped reverse walk shared by `impact`, `assemble_review_context` and the untested-impact smell (`GraphTraversalService.findImpactedScoped`) applies the exact leaf rule to it. Expansion is computed over the other links exactly as before. Each incoming leaf link of an expanded node at distance `d` adds its source as a row at `d + 1`, unless that source is in the origin set, already expanded or queued, already holds a leaf row, or is refused by the node budget. A leaf row is never expanded through the leaf link, adds no cycle edge, and loses a tie to an unmarked row at the same distance. So, unless the node budget is exhausted (a leaf source takes a budget slot), the walk's rows are a superset of the walk without leaf links, each at a distance no greater, and a row at an equal distance keeps its bytes; the `impact` roll-up keeps the same tie rule across its elements. An explicit link scope crosses leaf links like any other; `DefaultWalkPolicy.leaf` has that single reader, pinned by the same test.
- **`references_type`** (feature 490, `java-source`, on by default since feature 492; `pluginSettings.java-source.referencesType: off` turns it off) — one link per (dependent type, in-repo target type). The source is the innermost named, non-local type that declares the site (feature 492; 490's links came from the member). It is name-resolved by the JLS tiers: qualified, enclosing or inherited member type, single-type import, same package, then on-demand import (`INFERRED`). It is never emitted for an ambiguous, fallback-only, `java.lang` or external name, nor for an expression name that a visible variable obscures. A chain in a type-header annotation resolves in the header scope. `fields` = `{sites, count, importOnly, members, defaultWalk}`: `members` lists the source type's members that hold a site (every variable of a multi-variable field; empty for header-, initializer- and import-only links), and `defaultWalk` is `exclude` for an import-only link and `leaf` otherwise. `impact` serves `members` as `linkMembers`. Two read models consume the link (feature 493). They identify it by the core-api facet, a non-empty `sites` list (`DefaultWalkPolicy.hasSites`), never by its type name, and read import-only from `defaultWalk: exclude`, never from `importOnly`. Any plugin's `sites` link opts in, and core names no plugin link type (Constitution I). `validate_refactoring`'s `java.type-reference` domain gives one finding per type that names a renamed, deleted or package-moved Java type (a class, interface, enum, record or annotation type; feature 500). Its inputs are an incoming link that is not import-only, or an `extends`/`implements` clause; EXACT findings are BREAKING and INFERRED ones REVIEW. It adds the advisories `java.type-reference.nested-types` and, when `GraphSnapshot.holdsLinkField(LinkFacetFields.SITES)` is false (no stored link carries the facet), `java.type-reference.not-present-in-index`. A class subject now has nine capped domains, so it can materialize at most 451 findings. `check_facts depends-only-on` adds the subject's own non-import-only link targets, and a member subject also adds the targets its declaring type's links list in `members`. It removes a top-level type's provably unused single-type imports: an import-only link, and no supertype clause in the same file. The dependency-sources evidence line counts both (`+A added, -R unused imports removed`).

- **SQL scripts** (feature 509, `sql-schema`) — a SQL file with an `ALTER TABLE`, `CREATE INDEX` or `MERGE` statement is a `sql.script` artifact whose `tableRefs` field is the whole per-table record. Its `script.creates_table` and `script.references_table` links are built in the link pass from that field alone, and a reference links only to a `db.table` indexed under exactly the same id.

### PluginDescriptor (registration contract)

Each plugin returns one `PluginDescriptor` (a record with back-compat
overloads): `id`, `version`, `required`/`optional` plugin dependencies,
`artifactKinds`, `linkTypes`, `diagnostics`, `integrations`, `tools`,
`documentation`, `surfaces`, `workflows`, `playbooks`, `capabilities`,
`configSchema`, `edgeTypeDeclarations`, and `structuralAttributes`. See
[`PLUGINS.md`](PLUGINS.md#3-the-plugindescriptor) for the field-by-field meaning.

### Confidence ladder

```
EXACT      framework declaration parsed directly (Spring XML bean, @Entity, bytecode-confirmed call)
INFERRED   resolved through analysis (symbol solver, interface→impl) — exposes strategy + candidate count
HEURISTIC  pattern/name-based guess — always distinguishable from EXACT
MANUAL     asserted by a project profile (manual links)
```

MCP tools prefer higher-confidence links by default and provide a way to
inspect lower-confidence links for debugging.

---

## 5. Indexing Pipeline

`IndexingCoordinator.index(projectRoot[, force])` in `retrieval-core-runtime`
orchestrates the full build. Stages:

```mermaid
sequenceDiagram
    participant Prof as Project profile
    participant Sel as File selection
    participant Cat as Plugin catalog
    participant AX as ArtifactExtractors
    participant LX as LinkExtractors
    participant Idx as Lucene index
    participant Snap as Graph snapshot
    participant Clus as Cluster step

    Prof->>Sel: roots, patterns, excludes, redaction
    Sel->>Cat: selected files by type domain
    Cat->>AX: extract(projectRoot, ExtractionContext) per plugin
    AX-->>Cat: List<Artifact> (+ summarize(), roleClassifiers())
    Cat->>LX: extract(LinkContext) per plugin
    LX-->>Cat: List<Link> (cross-plugin via public IDs + ArtifactLookup)
    Cat->>Idx: commit changed documents
    Cat->>Snap: publish immutable versioned snapshot
    Cat->>Clus: project clusters (if clustering enabled)
    Cat-->>Prof: IndexingManifest (generation, freshness, diagnostics)
```

Key properties:

- **Plugin isolation** — a failed plugin cannot publish partial artifacts; diagnostics identify the plugin, lifecycle state, and recovery action.
- **Cross-plugin linking** goes through public artifact IDs, registered schemas, and `ArtifactLookup` — never private plugin types.
- **Schema & edge-type registries** are built from the loaded plugins' declarations; emitted links must stay within each plugin's declared `linkTypes()`, and conflicting metadata fails fast at startup.
- **Evidence and summaries** are produced during extraction (`summarize()` runs before persistence, ≤2 ms/artifact target, must be deterministic and never throw).
- **Output** — a durable `IndexingManifest` plus the Lucene index, graph snapshot, and (optional) cluster snapshot under the local retrieval workspace.
- **Run parse cache** — Java extractors share one parse per file per run through `ParseService`. Its admission cache is budgeted at `parseCacheHeapShare` (default 0.4) of the max heap, divided by the retained bytes per source byte (feature 484). The parse seam (`LexerStateReleaser`) drops lexer tokens before caching. When compaction is on (feature 486), it also points every empty node list (`childNodes`, `orphanComments`, `observers`) at one shared, growth-refusing list. The cache then budgets with `RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED` (18, measured) instead of `_UNCOMPACTED` (24). The run's `ParseContext` holds the compactor, so a run's trees and its budget always agree. The per-run INFO `java.parse.parse-cache` record names the mode as `astCompaction` (`nodes`/`off`). `-Der.parse.astCompaction=off` forces the uncompacted path, and a failed capability check falls back to it with one WARNING. Cached trees are read-only for extractors. `AstTreeMutationGuardTest` pattern-checks every production source that uses JavaParser and fails on these writes: node-list writes, re-parenting, node setters and adders that take a node, AST constructors given an existing node, `replace`/`removeForced`, comment and observer changes, `ModifierVisitor`, lexical-preserving printing, and unlisted clones. A write through a local alias of a node list is left to review.

---

## 6. Incremental Indexing & Snapshots

Incremental re-indexing is shipped and byte-identical to a full rebuild by
construction (oracle-tested):

- **Per-file fact cache** keyed by content hash — unchanged files skip re-extraction.
- **Unsafe-plugin skip** — a plugin that cannot extract per-file safely is skipped entirely when no file in its declared type domain changed.
- **Cross-file aggregate records (feature 499)** — a kind a plugin declares in `crossFileAggregateKinds()`
  (today `external.java.type`) is emitted as one contribution per (id, file) and cached per file. Before the
  ordinary duplicate merge, the coordinator assembles each id's contributions into one record:
  `AggregateEvidence.assemble` of the evidence union (collapse, total order, cap 8). The assembly is silent:
  no merge WARN and no occurrence count. So the raw union of an incremental run holds exactly the
  contributions a full index produces, and the record equals a forced rebuild after any single-file edit.
  Plugin-status counts, the census and `role.unknown` count each aggregate id once. A contribution group whose
  non-evidence content differs falls back to the visible ordinary merge.
- **Skip receipts (feature 533)** — every file a plugin skipped (too large, failed to parse, unreadable, other) is a
  receipt in `<workspace>/coverage-receipts.json.gz`, beside a walked-file inventory (who produced from each
  walked path, whose type domain matched it). The census carries a `receiptSummary` that names the sidecar by
  sha256, plus a `skippedFileCount` per extractor row; a sidecar whose digest differs reads as "unavailable",
  never as "nothing skipped". On an incremental run a per-file-safe plugin's receipts carry forward for unchanged
  files, and a feature-164-reused unsafe plugin's carry for every file not changed or deleted; if the prior set
  cannot be read, the run publishes no set (`unavailableReason: carry_forward_unavailable`, INFO
  `index.receipts_prior_unavailable`) until the next full run. One documented gap: a per-file-safe plugin's
  pathless skip on an unchanged file is not carried (it cannot be tied to a file), so unattributed counts can
  be lower after an incremental run than after a full one.
- **Incremental Lucene commit** — only documents whose content fingerprint changed are rewritten.
- **Snapshot body-skip** — the graph snapshot skips body re-serialization on union-unchanged runs.
- **Bounded re-link** — a source-file-local `LinkExtractor` may opt into `boundedRelinkSafe` to re-parse only the resolution-aware closure of the change set and reload the rest from cache (falls back to re-link-all when a resolution mode the closure can't cover is active).
  For `java-source`, a file joins the closure when a resolution key it recorded changes count: `type:`,
  `simpleName:`, `method:…#arity`, `ctor:`, and (feature 468) `scope:<type>=<digest of its file's package
  and imports>`, `rtype:<type>#<method>#<arity>=<return type>`, `ftype:<type>#<field>=<field type>` and
  `supers:<type>=<digest of its raw supertype names>`, `tvis:<type>=<visibility>` and `tkind:<type>=<kind>`,
  which carry the cross-file dependency on a declared
  type resolved in its declaring file and on an inherited member type. Feature 469 keys the rest of the
  inherited- and accessed-field inputs. `field:<type>#<name>` records a field's presence on each walked
  type, hit or miss. `fvis:<type>#<name>=<declared visibility>` records its visibility. The field walks also
  record `tkind:`, `supers:` and the supertype-name probes. The seed records these when a call looks up a
  name that no own field, parameter or local declares, because an added field's name exists only after
  the edit.
- **Java simple-name resolution (feature 468)** — a simple type name resolves by Java's scope order, first
  non-empty tier wins: member types of the enclosing types (innermost first, then those inherited from
  their project supertypes, nearest first, by JLS §8.5 visibility; two at one level stay ambiguous), a
  single-type import
  (authoritative even when it names a non-project type), the file's package, on-demand imports, and only
  then the project-wide simple-name fallback. A method's return type or a field's type is resolved in the
  scope of the file that declares it. Feature 471 adds Java's implicit `import java.lang.*`: a name in a
  frozen list of public top-level `java.lang` types (`JavaLangNames`, the JDK 8–25 union) that no
  earlier tier names resolves to no project type, never through the fallback. An untyped receiver on
  such a name (`Integer`, `System.out`) is classified external (`java.external_dependency_target`), not
  `java.call_receiver_unresolved`. Feature 476 resolves a partially qualified name (`Outer.Inner`) on the
  calls path by 346's rule: its first segment through these tiers, then the assembled FQN only if it is
  indexed. A call scope such as `Outer.Inner.make()` is read as a type name (JLS §6.5.2) when its leading
  name is no variable in scope, field typing failed, and no type prefix has a visible field named by the
  next segment (a field wins over a member type of the same name). A member type inherited through a subtype
  (`Child.Shared`) stays unresolved.

**Snapshot bundle** — the committable export/import bundle carries the full
index + graph state across machines for cold-start bootstrap
(`manage_snapshot`). A plain-sidecar compatibility fingerprint (engine schema,
Lucene major/minor, producer build) is checked before opening a persisted
index, so incompatible on-disk state surfaces as a structured status + safe
forced rebuild instead of a raw codec error.

Snapshot verification and import require the declared canonical ZIP members and
a common generation stamp across the bundle manifest, index manifest, Lucene
commit, and graph header. The v1 archive limits are 20 GiB raw, 16,384 entries,
8 MiB of central directory, 1 KiB per member name, 4 GiB per expanded member, and
16 GiB aggregate expanded bytes. The bundle and index manifests have separate
4 MiB and 64 MiB limits. Graph validation allows up to 8 GiB of decoded JSON.
These ceilings are inclusive. A `snapshot.bundle_limit_exceeded` diagnostic
identifies the exceeded limit. Export a supported bundle or reindex locally.

A bundle also carries the receipts sidecar as an optional last member (feature 533) when it verifies against the
census, and an import installs it after the serving swap; every failure window reads as "receipts unavailable".
A bundle without it imports exactly as before. The envelope version is unchanged, so a reader older than feature
533 refuses a bundle that carries the member.

---

## 7. Search Architecture

Artifact search (`retrieval-index-lucene`) runs in **ordered phases**, and the
phase order is an invariant — exact/probe matches are **never** outranked by
text scoring:

1. **Exact** — ID / name match.
2. **Probe** — deterministic structured probe.
3. **BM25F** — query-local, field-aware text scoring. Heading, body, and
   code-reference fields carry distinct weights for document-bearing artifacts.
   Multi-token symbol queries rank by a deterministic per-field ladder
   (exact > starts-with > contains on containing-type and member tokens) with a
   stable ID tiebreak.

**Tokenization** — the three weighted BM25F fields (`headingText` / `bodyText` /
`codeRefsText`) are analyzed under a per-project **tokenization mode**, set at
`pluginSettings.search.tokenization` and **stamped into the index**:

- `identifier-aware` (default since commit `7a8fa65c4`) — a word-delimiter
  chain splits identifiers on case changes, digits and separators **on the index
  side**, keeping the undivided original beside its parts, and the query-time
  expander is not used. Feature 351 shipped it opt-in; the default flipped on
  measured evidence (SWE-bench Java, 43 tasks: Recall@5 0.248 → 0.510).
- `legacy` — stock analysis on every field, plus a query-time camelCase
  expansion. Note the expansion cannot match: the index stores
  `containersearchservice` as one term, so the constituents it issues are terms
  the index never wrote. An index built under one mode is refused by the other,
  so changing the mode requires a re-index.

The mode is index shape, not a request flag. Both analyzers derive from one
value; the value is written into the index commit metadata and compared at open,
and a disagreement is refused rather than served. `searchableText` and every
keyword field stay on stock analysis in both modes — that exclusion is what
keeps Exact / Probe / CONTENT and the multi-token probe's predicate pushdown
unmoved, and it is why splitting is safe here.

**Suppression** — negative and wrong-kind queries are pushed below threshold
rather than returning confident false positives. `Bm25SuppressionPolicy` (133/137)
drops a `java.*`/`test.*` BM25 row on a page with no exact or probe anchor, unless
the row has **support**. A row has support in two cases:
- a distinctive query token is a whole token of its name;
- or (472) a **composite** query token occurs **verbatim** in its **literal
  content**. A composite token is code-shaped, such as `c.patient.patientId`,
  `auth/login` or `XMLParser`. Verbatim means word-bounded, case-insensitive, and
  not a piece of a longer joined name, so `org.openmrs` does not count inside
  `org.openmrs.api.X`.

Literal content is the values under core-api's reserved `SearchLiteralFields` keys:
body string literals, distinctive literals, annotation values and initializer text.
It is stored at index time in the stored-only Lucene field `literalText`. It is
never the BM25 flatten, which writes a row's package, kind and types as standalone
words; reading the flatten would let a package next to an unknown name count as
support. Adding the field bumped the Lucene schema to version 8, so an index written before 472
is fully rebuilt on its next run. Until then it is reported `INCOMPATIBLE` (version mismatch)
and is not served.
Texts for the rows the name test would drop are read in one batch by exact id.
The same rule applies at the main search, the graph-seed re-search, the
path-excluded probe and the `assemble_*` seed search. Survivors are capped to
HEURISTIC. Optional levers (default-off unless a profile/control enables them)
include a BM25 recall floor and confidence/phase-aware ranking with
`minConfidence` / `phaseFilter`.

**Controls** — search exposes result count, response-size budget, score
threshold, and kind/producer/path/token filters. Scores are normalized 0.0–1.0
with highest-rank-first sorting.

**Graph appendix** — with `graphExpand` on, proven graph neighbours of the top
lexical rows are appended as `GRAPH` rows (feature 280). Under the default
`reserved-budget` placement (feature 310), a neighbour already served on the
first page as a lexical row is not repeated. A neighbour whose lexical copy
ranks beyond the first `maxResults` rows is served once, as its `GRAPH` row
inside the reserved block, and that deeper lexical copy is removed, provided the
row lands within the reserved budget and both copies survive `phaseFilter` /
`minConfidence`; otherwise the lexical copy stays (feature 473).
`trailing` placement keeps the original whole-list dedup. The walk's reverse
scope is the frozen eight link types (`RankingScopeBaseline.appendixScope`),
unioned with the types the plugins declare through
`LinkTypeSemanticContribution.appendixFollows()` and the registry accepts
(feature 526; today entrypoint-xml's three handler links and, since feature 527,
`jaxrs.endpoint.handled_by`, `web.routes_to` and `scheduling.runs`), plus the tier scope
under `semanticGroupExpand` and the inheritance types under `implExpand`.
`GraphExpansionReranker.effectiveScope(controls, appendixFollows)` is the one
computation; the member-seed ranking and the link census read it too.

**Subject anchor** — `subjectAnchor` (402/481/483) is **on by default** at the served surfaces since feature
483: `search_artifacts` with the argument absent, and `er search` unless `--no-subject-anchor` is given. The
`RetrievalControls` record default stays `false`, a registered divergence. When subject seeding resolved
types that the query names (whole identifier, exact case), their lexical rows move directly below the
lexical block's leading row:
- rank 1 is never moved;
- relative order is kept and scores are untouched;
- the step applies only when the anchored rows span at most 3 files.

Explicit `false` restores the pre-483 response byte for byte. The flip rests on a computed full-corpus

**Doc sink** — `docSink` (506) is **off by default** at every surface (`search_artifacts` argument,
`er search --doc-sink`). It is the last step that orders the list (`DocSinkPartition`, after anchoring, the
appendix, its window and placement, and the `minConfidence`/`phaseFilter` removals). It re-pours the lexical
rows into the slots lexical rows held: code first, then `doc.*` rows, each group in its control-off order.
- `GRAPH` rows keep their ids and positions, and every slot keeps its rank number;
- `javadoc.*` counts as code, and scores, confidence and match phases are untouched;
- exactly one of `doc_sink.applied` / `doc_sink.not_applied` (`no_doc_row`, `no_code_row`, `already_below`)
  is reported when the control is on and the query is not blank;
- the cursor carries `docSink=below-code` only when a row moved.
It removes nothing, so the Java files a caller sees can shift when a `GRAPH` row's file interleaves the

**BM25 tail** — `bm25Tail` (508) is **off by default** at every surface (`search_artifacts` argument,
`er search --bm25-tail`). A query of two or more tokens whose multi-token probe returns a score-eligible row
normally skips the BM25 lane (431's probe precedence). With the control on, the Lucene lane also runs the same
bounded BM25 lane before ranking:
- phase order puts every new row after every EXACT/PROBE/CONTENT row, and dedup keeps the probe route, so no
  probe row moves and no score is blended;
- exactly one of `bm25_tail.applied` (hint `appendedCount`, counted before member collapse) or
  `bm25_tail.not_applied` (`single_token`, `probe_not_eligible`, `no_new_row`) is reported when the control is on
  and the lane is reached;
- the cursor carries `bm25Tail=appended` only when a row was added.
That order holds in the lane's ranked list. Later steps see the longer list and may reorder it: role demotion
still moves message-bundle `config.property` rows to the end (now below the tail rows), the graph appendix may
reseed from tail rows, and the subject anchor may find a row it lacked

**Honest-negative marker** — `noExactMatch: true` (507) is one key with one meaning on two tools: the index at
the served generation holds no artifact the request names exactly. On `search_artifacts` it is set by either of two
arms; absent means not established, never found.
- **369's `queryGrounding`.** Same `if`, the key right after it, so the two cannot disagree.
- **The name arm (Amendment A1).** It covers the case 369's token-level predicate misses on real indexes, where
  methods and fields are named after common words. A single ungrounded name is checked by the resolver that
  `resolve_symbol` serves. The check runs only under four conditions (A1.1):
  - the name is identifier-shaped: no path, id, `::`, `@`, `$` or `Type.m()` spelling;
  - no ranked row, read before the caller's filters, is `EXACT` or `PROBE`;
  - no indexed source file has that name;
  - the resolver answers from the served generation.

  The key stands where `queryGrounding` would, and the arm always emits the pointer.

A whitespace-free query that fits a patch string also gets a `search.no_exact_match` refinement hint
`{tool: resolve_symbol, name}`, appended after every other hint. On `resolve_symbol` it leads a NONE reply only
for a checked absence (`resolve.no_match`), and it is now what the NONE schema branch keys on (the serializer
strips the empty `none`); an `index_unavailable` reply carries no marker and validates through its own branch.
Rows, ranks and scores are untouched: the near miss still leads, now labelled.

---

## 8. Graph Structure & Clustering

- **Traversal** uses versioned `graph-snapshot.v1` snapshots with deterministic
  link merging, max-hop / max-depth limits, and catalog-backed diagnostics.
- **Edge-type vocabulary** is owned by an edge-type registry derived from each
  plugin's `linkTypes()` / `edgeTypeDeclarations()`. The core hardcodes no
  framework edge metadata; conflicting declarations fail fast at startup.
- **Clustering** uses CWTS **Leiden** community detection by default (fixed
  seed, sorted-ID determinism anchor); weakly-connected components is the
  fallback. Clustering is opt-in per repo (`clustering.enabled: true` in the
  profile). The cluster snapshot feeds `get_cluster_info`, `get_architecture`,
  and related orientation tools.
- **Cluster weights and identities** apply the strongest endpoint hub penalty
  once per undirected edge, with the existing 0.05 floor and subsequent pruning.
  WCC labels use the smallest owned member; shared post-processing orders
  components, split seeds, orphan decisions and final members canonically before
  deriving public IDs and names. Secondary cluster IDs are sorted. The existing
  lowest-target orphan policy, size cap and lineage event rules remain in force.
  Reuse requires `cluster-policy.v2:sha256:<64 lowercase hex>` evidence in both
  the cache and committed cluster state. Older tokens remain readable but cannot
  authorize either whole-index NOOP or projection reuse: unchanged enabled
  indexes perform one full rebuild to adopt this policy, then resume healthy
  NOOP behavior. Corrected IDs may change once; prior history remains available
  until replacement commits. See the determinism contract.
- **Cluster lineage** events follow the prior↔current overlap graph:
  - a prior with two or more successors is `SPLIT`;
  - a current with two or more predecessors is one `MERGE` per predecessor;
  - a one-to-one match is `STABLE` at Jaccard ≥ 0.65 and `DRIFT` below that;
  - an unmatched current is `NEW`.

  The rules, the ordering and the compatibility note live on `ClusterLineageEntry`. Generations written
  before feature 444 may carry inverted SPLIT/MERGE labels.
- **Cluster persistence** commits snapshot, lineage and projection signature
  together through atomic `cluster-state/control.json` replacement. Three fixed
  slots retain the current and immediately prior committed versions. Cooperating
  readers distinguish absence, verified recovery and unavailable history; the
  named snapshot/lineage files remain compatibility views. Disable uses durable
  retirement intent, and snapshot import owns the whole cluster-state directory.
  An enabled reset keeps that intent until the replacement ACTIVE commit.
  Typed optional storage failures preserve core indexing with explicit warnings;
  failed retirement intent remains fatal. See
  the persistence contract.
- **Impact origin modes** (feature 531) — `impact` takes exactly one of
  `artifactId` (today's single walk, byte-identical), `artifactIds` (at most 50)
  or `seedsFromDiff`. The multi-origin path (`MultiOriginImpact`, core-runtime
  `service`) runs each origin's full single-origin walk through the extracted
  `ImpactReadModel.contribution`, then `OriginMerge` keeps each dependent once, at
  its minimum distance, with `reachedFrom` (the origins at that distance) and the
  first origin's row content. An origin that another origin reaches is not a row;
  it is reported as that origin's `reachedBy`. Diagnostics are aggregated per code.
  Paging runs once over the merged list, and the cursor carries a fingerprint of the
  resolved origin set. The diff mode (`impact/diff`) runs `git` read-only through
  the single `ProcessLauncher` seam, with a scrubbed environment, validated refs and
  paths, and bounded time and output. `UnifiedDiffParser` reads the `--unified=0`
  headers. The fact cache's `contentHash` decides which side the index holds
  (`HEAD`, `BASE`, else `STALE_FILE`/`NOT_INDEXED`). `HunkSeedMapper` seeds the
  innermost artifact spans (`SourceLocationDeriver.served`) that contain each
  changed line. A deletion or insertion point seeds the artifact around both
  neighbours, unless that artifact declares members (`POINT_IN_TYPE_BODY`). The
  response estimator charges `reachedFrom` and the `originCap`/`origins`/`diff`
  block through the same `ImpactOriginsProjection` that the MCP payload writes.
- **Negative constraints & uncertainty** are surfaced so agents can see what the
  graph does *not* know (`find_unreferenced` negative search;
  `detect_smells` structural-smell scan).

---

## 9. Agent Delivery Layer

MCP tool discovery is **tiered by count**:

- **Core tier (default, 13 tools)** — `search_artifacts`, `search_source`,
  `get_code_fragment`, `resolve_symbol`, `assemble_fix_context`,
  `assemble_related_context`, `impact`, `recommend_tests`, `get_architecture`,
  `traverse`, `check_facts`, `get_tool_docs`, `read_cached_result`.
- **Advanced tier (17 additional tools, 13 + 17 = 30 registered)** — set
  `ER_MCP_TOOL_TIER=advanced`:
  `assemble_review_context`, `describe_artifact_structure`, `detect_smells`,
  `explain_related`, `explain_stack_trace`, `find_unreferenced`, `get_artifact`,
  `get_cluster_info`, `get_plugin_info`, `get_test_coverage`, `manage_project_index`,
  `manage_snapshot`, `quality_report`, `query_graph`, `structural_search`,
  `trace_boundary_flow`, `validate_refactoring`.
- `get_tool_docs` and `read_cached_result` are **Core** tools (listed above), not a
  separate meta tier.

**Flagship one-call packets** compose underlying facts over the same shared
service path the individual tools and CLI use:

- `assemble_related_context` — deterministic context packet around any seed artifact.
- `assemble_fix_context` — evidence-backed change packet (flow, linked tests, deterministic risk block, do-not-touch signals, uncertainty). Risk sub-scores are rule-weighted with reason codes, externalized to `.er/risk-rules.yaml`.

**MADD (automatic deferred delivery)** — responses that would exceed a tool's
size budget are never silently truncated. MADD caches the exact canonical bytes
and returns a deterministic stats envelope + `resultHandle`;
`read_cached_result` serves it in full, by section, or as a summary without
re-running the tool. Handles invalidate when the index generation or graph
snapshot changes.

**CLI parity** — the CLI shares the exact same service layer as MCP (one code
path, byte-equal JSON where both serve JSON).

---

## 10. Freshness & Generation Coherence

- Generation manifests, artifact index data, graph snapshots, and diagnostics
  persist under the local retrieval workspace.
- A published answer identifies whether the artifact index and graph snapshot
  come from the **same generation**. Mixed/incompatible generations are rejected
  through stable diagnostics rather than silently returning stale answers.
- If the graph is rebuilding or stale relative to the artifact index, MCP and
  CLI responses expose that freshness state.
- A published but degraded generation (`PARTIAL` or `INVALID`) is never served silently (feature 533):
  `search_artifacts` and `structural_search` add `freshness` and a never-empty `degradedCauses` right after
  `generationId`, and the producing CLI commands exit 3 unless `--degraded-ok` is given. A clean generation's
  payload bytes are unchanged.

---

## 11. Extension Seams

Where new behavior attaches without touching core boundaries:

| Seam | Mechanism | Doc |
|------|-----------|-----|
| **New technology / framework** | Author a `RetrievalPlugin` (extractors, linkers, descriptor) | [`PLUGINS.md`](PLUGINS.md#6-authoring-a-plugin) |
| **New Java parse backend** | `retrieval-java-parse` two-layer seam + enrichers | `retrieval-java-parse` |
| **New clustering algorithm** | `retrieval-cluster-api` SPI | `retrieval-cluster-core` |
| **Link-type semantics** | `LinkTypeSemanticContribution` SPI — declare which core-owned `LinkTypeTier` each of your link types belongs to, so generic consumers can follow it without core naming it (feature 371); `packetExpansions()` opts a link type into `assemble_related_context` packets per intent and direction, followed at hop 1 under the leaf rule (feature 501); `appendixFollows()` adds an owned link type to the search graph appendix's reverse walk (feature 526); `servedLinkFields()` names the `Link.fields` keys of an owned link type that `impact`, `traverse` and `explain_related` serve as `linkFields` (feature 529) | [`PLUGINS.md`](PLUGINS.md#linktypesemanticcontribution-feature-371--what-your-link-types-mean) |
| **Link facets** | Reserved `Link.fields` keys in `LinkFacetFields` (`defaultWalk`, `sites`) that core reads without naming a plugin link type (feature 490) | [`PLUGINS.md`](PLUGINS.md#shared-vocabulary-cross-plugin-convergence) |
| **Built-in default as index input** | `RetrievalPlugin.indexInputFingerprint(profile)` — an opaque string naming an effective input the plugin takes from a built-in default; it joins `ProfileInputHash`, so flipping the default forces a full rebuild (feature 490) | `retrieval-core-api` |
| **Per-project conventions** | `retrieval-profile.yml` (`include`/`exclude`, named roots, `pluginSettings.<id>` blocks, manual links) | [`PLUGINS.md`](PLUGINS.md#9-per-project-configuration) |
| **Risk weighting** | Externalized `.er/risk-rules.yaml` | `assemble_fix_context` |

---

## 12. Deferred / Out of Scope


- External plugin **process isolation** (plugins run in-process today).
- Large **out-of-process graph backends** (embedded immutable snapshot is the default).
- The sub-5-second interactive latency goal (incremental indexing shipped; remaining latency work is roadmapped).

---

## 13. Glossary

| Term | Meaning |
|------|---------|
| **Artifact** | Evidence-backed graph node (code/config unit) with a deterministic ID and namespaced kind. |
| **Link** | Typed, directed, evidence-backed edge between two artifact IDs. |
| **Producer** | Stable plugin/component id that emitted an artifact or link. |
| **Generation** | Monotonic index build identity; used to reject stale/mixed answers. |
| **MADD** | Automatic deferred delivery — caches oversized responses instead of truncating. |
| **Snapshot** | Immutable, versioned graph state (`graph-snapshot.v1`) published by the coordinator. |
| **Profile** | `retrieval-profile.yml` — per-repository conventions and plugin configuration. |
| **Type domain** | The set of file types a plugin declares it handles (drives incremental skip). |
| **Bounded re-link** | Incremental optimization that re-parses only the resolution closure of a change set. |

---

*Maintenance note: module/plugin/tool counts and contract fields in this file
are verified against `pom.xml`, `retrieval-core-api`, and `McpServerMain` as of
the last edit. When adding a module or plugin, update the [AI Quick Card](#ai-quick-card)
counts and the [Module Map](#3-module-map).*
