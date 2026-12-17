# Effective Retrieval — Architecture

This guide describes the implemented system. Start with [README.md](README.md)
for purpose and startup, or [PLUGINS.md](PLUGINS.md) for extension and configuration.

## AI Quick Card

| Field | Current implementation |
|---|---|
| Build | Java compiler release **25**, Maven reactor of **42 modules** |
| Extensions | **25** `ServiceLoader<RetrievalPlugin>` providers |
| Core boundary | Shared contracts, orchestration, stores and retrieval; plugins own framework semantics |
| Model | Evidence-backed `Artifact` nodes and typed `Link` edges |
| Stores | Lucene `FSDirectory` plus immutable, versioned graph snapshots |
| Delivery | CLI and MCP adapters over shared services |
| MCP tools | Agent launch **up to 9** plus optional behavior search. Legacy serve core tier **13 tools**; advanced adds **17** = **30 registered**. Explicit selection also offers er_project, er_lookup, open_source, cite_source, find_callers, find_usages, navigate_java, find_change_tests, trace_service_candidates and search_code_by_behavior |
| Configuration | Project-root `retrieval-profile.yml`; no global plugin enable/disable key |
| Confidence | `EXACT` and `MANUAL` weight 1.0; `INFERRED` 0.85; `HEURISTIC` 0.55 |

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

## 1. Design Principles

- **Framework semantics belong to plugins.** Core consumes public kinds,
  link types, capabilities and metadata rather than importing framework plugins.
- **Facts retain provenance.** Producer, source, reason, confidence and location
  precision travel with extracted facts. Missing precision stays visible.
- **Retrieval is deterministic.** Fact extraction and graph operations have no
  LLM dependency; optional advisory review is a separate layer.
- **Indexes are local.** The normal path needs source files and local stores,
  with no remote graph database or embedding service.
- **Coverage is explicit.** A generation can be incomplete or invalid. Static
  analysis and bounded graph walks do not prove the absence of behavior.
- **Surfaces share services.** MCP and CLI adapt the same retrieval operations;
  their request syntax, formatting and delivery envelopes remain surface-specific.

The constitution defines the engineering rules.

## 2. Layered Overview

```mermaid
flowchart TB
    Files[Project files and retrieval-profile.yml] --> Plugins[Framework and format plugins]
    Parse[Shared Java parse seam] --> Plugins
    Plugins --> Facts[Artifacts, links, evidence and diagnostics]
    Facts --> Coordinator[Core indexing coordinator]
    Coordinator --> Lucene[Lucene artifact index]
    Coordinator --> Graph[Immutable graph snapshot]
    Coordinator --> State[Generation, coverage and skip metadata]
    Lucene --> Services[Shared retrieval services]
    Graph --> Services
    State --> Services
    Services --> CLI[CLI adapter]
    Services --> MCP[MCP gateway and delivery]
    Services --> Advisory[Optional advisory review]
```

Plugins communicate through public artifact IDs, `ArtifactLookup`, registered
contracts and shared SDK interfaces. Java-aware plugins can use
`retrieval-java-parse`; framework plugins do not import one another's internals.
The distribution packages these components and preserves their ServiceLoader registrations.

## 3. Module Map

The root [pom.xml](pom.xml) declares **42 modules**: the 17 entries below and
25 `retrieval-plugin-<id>` modules listed in the [plugin catalog](PLUGINS.md#8-plugin-catalog).

### Core & contract

| Module | Responsibility |
|---|---|
| `retrieval-bom` | Dependency version alignment |
| `retrieval-core-api` | Artifact/link/evidence records, plugin SPI, query contracts and shared SDK |
| `retrieval-core-runtime` | Profiles, registries, indexing, generation management, diagnostics and retrieval services |

### Storage & structure

| Module | Responsibility |
|---|---|
| `retrieval-index-lucene` | Artifact indexing, exact/probe/text search and structured filters |
| `retrieval-graph-snapshot` | Persisted graph, adjacency, link merge and bounded graph operations |
| `retrieval-cluster-api` | Clustering contracts |
| `retrieval-cluster-core` | Clustering, projection, lineage and persistence |

### Java parsing

| Module | Responsibility |
|---|---|
| `retrieval-java-parse` | Shared AST/parse abstraction, JavaParser backend, optional ASM and symbol-solver enrichment |

### Surfaces & packaging

| Module | Responsibility |
|---|---|
| `retrieval-cli` | CLI commands and the `q` S-expression-to-command adapter |
| `retrieval-mcp` | Stdio JSON-RPC, tool registration, schemas, rendering and deferred delivery |
| `retrieval-distribution` | Shaded executable CLI/MCP JAR, including plugin providers |
| `retrieval-review-llm` | Optional advisory LLM review, outside the deterministic fact path |

### Testing & samples

| Module | Responsibility |
|---|---|
| `retrieval-tests` | Cross-module graph fixtures, contracts, goldens and integration checks |
| `samples/sample-enterprise-app` | Small enterprise application fixture |
| `retrieval-size-guard` | Test-only source-size/public-method ratchets and source-quality guards; second in the reactor |
| `retrieval-coverage-aggregate` | Source-free aggregate JaCoCo report; an input to coverage gates |
| `retrieval-coverage-guard` | Reactor-wide per-class line/branch coverage checks with explicit exclusions |

### Plugins (25)

Technology modules supply parsing, linking and metadata. Their complete kinds,
relationships and activation controls are documented once in
[PLUGINS.md](PLUGINS.md#8-plugin-catalog).

## 4. Core Data Model & Contracts

### Artifact (graph node)

An [Artifact](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/Artifact.java)
contains a stable `id`, namespaced `kind`, module/name/qualified name, summary,
searchable text, source location, structured `fields`, producer, generation and
a nonempty evidence list. Its ID starts with its kind, for example
`java.class:com.example.OrderService`.

Kinds are extensible strings, not a closed core enum. Framework-specific fields
remain plugin-owned. Shared field vocabularies are explicit API contracts:
`SearchLiteralFields` identifies literal content used by search, and structural
attribute declarations let generic structural search consume plugin metadata.

### Link (typed graph edge)

A [Link](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/Link.java)
contains an ID, source and target IDs, type, confidence, reason, fields, producer,
generation and evidence. Links can cross plugin boundaries without importing the
other producer. Emitted types must be declared by the owning plugin.

Shared `LinkFacetFields` influence generic consumers: `defaultWalk: exclude`
removes a link from default walks; explicit scopes/widening controls can admit it.
A `leaf` relationship can be returned without recursively expanding its dependent
in the consumers that implement leaf semantics. `sites` and declared served fields
carry relationship detail into graph responses. See
[shared vocabulary](PLUGINS.md#shared-vocabulary-cross-plugin-convergence).

### PluginDescriptor (registration contract)

[PluginDescriptor](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/PluginDescriptor.java)
declares identity/version, required and optional dependencies, produced kinds,
link types, diagnostic codes, integration/documentation metadata, configuration
schema and optional edge/structural metadata. Core builds registries from these
declarations; adding a string to a descriptor alone does not add a parser or tool handler.

### Confidence ladder

| Confidence | Meaning | `Confidence.weight()` |
|---|---|---|
| `EXACT` | Directly supported declaration or resolved fact | 1.0 |
| `MANUAL` | Explicit operator assertion, such as a profile manual link | 1.0 |
| `INFERRED` | Analysis-derived relationship | 0.85 |
| `HEURISTIC` | Pattern/name-based inference | 0.55 |

These are weights, not measured probabilities. [Link.merge](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/Link.java)
uses `MANUAL > EXACT > INFERRED > HEURISTIC` when selecting a duplicate link's
representative, while retaining merged evidence. Do not infer a universal ordering
from enum declaration order.

[Evidence](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/Evidence.java)
names producer, source path, reason and confidence. Lines are 1-based and inclusive;
precision can be `EXACT_RANGE`, `EXACT_LINE`, `PARTIAL_LINE` or `FILE_LEVEL`.
An unstated precision is not an exact location. File-level evidence must not
invent a declaration line.

## 5. Indexing Pipeline

```mermaid
flowchart LR
    Profile[Load profile and discover roots] --> Select[Apply file admission and plugin settings]
    Select --> Extract[Extract artifacts]
    Extract --> Resolve[Classify roles, deduplicate and extract links]
    Resolve --> Validate[Validate contracts, coverage and publication guards]
    Validate --> Publish[Publish index, graph and generation metadata]
```

1. Load the project profile and plugin descriptors; resolve effective roots,
   file selectors, capabilities and version/input fingerprints.
2. Discover changed files and select full, incremental or reuse paths.
3. Extract artifacts through `ExtractionContext`; plugins use shared per-run
   parse state and preserve diagnostics/evidence.
4. Build lookups, compose cross-plugin links, assign roles, merge identities and
   assemble declared cross-file contributions. Apply manual links from the profile.
5. Validate generation coherence, shrink/coverage/plausibility conditions and
   persist diagnostics, manifests and attributable skip information.
6. Publish the serving generation through the coordinator's commit protocol.

The main entry point is
[IndexingCoordinator](retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/index/IndexingCoordinator.java).
Extraction and publication are separate concerns: returned lists can be collected
before a later extractor fails. An incomplete first extraction can publish
surviving facts as a degraded generation; failures replacing a prior generation
can instead refuse publication and preserve the previous one. Project-input
failure paths and explicit aborts have stricter refusal rules. Consult health
and diagnostics rather than assuming every indexing attempt publishes all plugins.

Plugins execute as trusted **in-process code**. Class loading and SDK path checks
are not an operating-system sandbox; plugin authors must honor admission,
resource limits and safe parser contracts.

## 6. Incremental Indexing & Snapshots

| Mechanism | Purpose and boundary |
|---|---|
| Per-file fact cache | Reuse unchanged files when the producer's declared capabilities permit it |
| Plugin version/input fingerprint | Invalidate reuse when extraction inputs or implementation versions change |
| `PER_FILE_SAFE` | Opt in only when every extractor honors per-file admission and its facts are file-local |
| Unsafe-producer reuse | Reuse only under its recorded domain/input conditions; otherwise re-extract |
| Bounded re-link | Re-parse an affected resolution-key closure only for explicitly safe extractors with declared owned types |
| `PROJECT_INPUTS` | Recompute cross-file project-input analysis on actual indexing attempts rather than replay stale snapshots |
| Cross-file aggregates | Cache one contribution per identity/file, then deterministically assemble evidence |
| Shrink/publication guards | Refuse unexplained losses and unsafe replacement; `--force` is an explicit operator decision |

Incremental/full fact equivalence is checked with graph fixtures and goldens.
Generation IDs, timestamps and operational metadata are not a promise of
byte-identical whole workspaces. Plugin authors must declare the real dependency
scope; a false file-local claim can make unchanged-file reuse incorrect.

Snapshots bundle persisted index/graph state for local import/export. Manifests,
format checks and input metadata govern compatibility. Optional cluster and skip
receipt state must be attributable to the imported generation; missing or failed
attribution is reported as unavailable, not as an empty successful census.

Skip receipts distinguish produced artifacts, processed files with no artifacts,
recorded skips and unknown/unavailable attribution. They describe the persisted
generation rather than probing the current filesystem. The advanced MCP action
is `manage_project_index action=receipts`; the direct CLI command is
`index receipts` (JSON, with path/reason/plugin filters and cursor paging).
See [skip diagnostics](PLUGINS.md#skip-diagnostics-become-receipts).

## 7. Search Architecture

Artifact search runs through exact, structured probe and BM25F text lanes.
[AgentSearchReadModel](retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/AgentSearchReadModel.java)
composes search with query controls, confidence, role policies and optional graph
expansion. Lexical `search_source` is a separate source-content fallback.

| Area | Behavior |
|---|---|
| Exact/probe | Resolve IDs, names and structured symbol matches before text fallback |
| BM25F | Field-weighted text retrieval; document heading/body/code-reference fields have distinct treatment |
| Identifier analysis | `identifier-aware` is the default; `legacy` remains configurable at index time |
| Suppression | Unsupported lexical matches can be removed or capped to heuristic confidence |
| Structured controls | Kind, producer, path, token, confidence/phase and response-budget controls narrow eligible results |
| Subject anchor | Default-on promotion of rows belonging to named subject types; preserves the leading row |
| Optional post-processing | Documentation sinking and a BM25 tail affect eligible lexical rows when requested |
| Graph appendix | Opt-in neighbors under bounded seeds, quota, placement and registered follow rules |

The tokenization mode is part of persisted index inputs and is checked at open.
Changing it requires re-indexing; a mismatched index is refused. Literal-support
checks read the reserved literal-content fields rather than treating a package
name or structural field as proof that source text contains a query.

Graph expansion is not implied by defining a link type. Core baseline scopes and
plugin semantic declarations determine what each operation follows. Request
controls such as `graphExpand` and `semanticGroupExpand` remain explicit; defaults
and accepted parameters are exposed by `get_tool_docs`.

## 8. Graph Structure & Clustering

Graph snapshots support deterministic adjacency, duplicate-link merging,
bounded traversal, impact and relationship explanation. Depth, link scopes,
confidence, leaf/exclusion facets and budgets limit the explored graph. A result
is an answer under those constraints, not an unrestricted whole-program proof.

`impact` accepts a single artifact, up to 50 origins, or Git-diff-derived seeds.
Multi-origin results identify which origins reached each dependent. Diff seeding
uses bounded read-only Git execution and index/source attribution; stale or
unindexed files remain explicit instead of receiving fabricated seeds.

Clustering is **off by default**, enabled with
`pluginSettings.clustering.enabled: true`. Leiden is the default algorithm, with
weakly-connected components as fallback. Canonical ordering and a policy
fingerprint govern deterministic reuse. Cluster snapshot, lineage and projection
state are committed together, with explicit recovery/unavailable-history states.
Lineage distinguishes new, stable, drift, split and merge relationships.

Negative checks and structural smell/refactoring analysis consume declared graph
coverage and evidence. A missing edge family, unmodeled domain or unresolved
binding must remain distinguishable from a proven negative.

### Private Java encoder

`LocalEmbeddings` admits an explicit operator job through `EncoderGrant`.
An inotify watch and file identities bind the private policy, project and
publication. `ReferenceTree` compares file content with the active cache
and repeats the scan before returning. `EmbeddingDocuments` checks
`IncomingEvidence` claims and obtains projections from registered owners.
Conflicting valid ranges on one artifact are excluded. Duplicate IDs,
missing input or producer mismatches abort the job.

The internal sealed `EmbeddingRuntime` separates grant authorization, worker
creation, typed inference sessions and exclusive storage leases from ranking.
Its only qualified composition is Linux x86-64 with native access. It admits
no project-supplied code, provider name or model location. No other platform
has qualified an equivalent sandbox and storage provider. Discovery reads
no model assets. Store leases reject foreign threads and expire before unlock.
A failed worker handshake closes the worker. Ordinary retrieval is independent
of the worker and cache. Explicit purge checks ownership and lock state even
when a grant has expired or the worker is unavailable.

`QwenWorker` checks the staged bytes of the installed model, launcher and
eight libraries. It launches a CPU process under prlimit and bubblewrap in
private PID and network namespaces with read-only system and runtime mounts.
`QwenSocket` exchanges bounded HTTP over an isolated Unix socket. The
tokenizer preflights every item before embedding. Queries use their own
prefix and fingerprint. Document identity includes owner, kind and revision.
Only the Java caller receives ordered normalized vectors. Handled exits
remove scratch. A machine crash or forced JVM kill may leave private copies
under /tmp/er-qwen-*. Treat these as restricted runtime assets.

### Private behavior index

`BehaviorIndex` uses a separate cache grant and a nonblocking Linux directory
lock for all readers and writers. `BehaviorStore` checks ownership and marker
identity and publishes a bounded binary snapshot by atomic replacement. The
file contains digests, counts, representation flags and normalized vectors.
It stores no question text, query vectors or raw source. This index is separate
from Lucene artifact search. Treat embeddings as private derived data.

`BehaviorRefresh` compares checked plugin inputs and policy before obtaining
a tokenizer. Only changed inputs need measurement. Full input is the default.
A configured threshold selects the compact variant above that many tokens.
The optional watch process coalesces published changes through `BehaviorBatch`.
Reads reject mismatches even while the batch waits. Model initialization and
cache mutation are absent from ordinary indexing and tool discovery.

`BehaviorSearch` orders exhaustive dot products by descending score and full
ID ascending. Apply an inclusive cutoff, group the first twenty by qualified
method name and return up to five groups per page. Session lead handles
recheck the grant, publication, cache and source on open without inference.
The operator controls refresh, retention and purge outside MCP. A selected
model in project health describes configuration only.

### Invocation hints on source opens

`AgentReferences` admits an explicit statementQuery on a live declaration
or behavior reference inside one session. `StatementWindow` selects exactly
one installed owner, validates coordinates and rebuilds display lines from
checked text under the same watch. Final publication, source, expiry and
applicable cache checks still govern delivery. Invalid or unavailable
provider results cannot displace the ordinary window. The reference table
retains neither queries nor syntax trees. There is no statement citation.

## 9. Agent Delivery Layer

AgentServerMain requires a canonical root. The default selection uses AgentCapabilities to check the project root. Ordinary and strict hosts get nine deterministic tools. An unsupported filesystem retains diagnostics only. Operator lists remain exact. A configured
behavior home adds a tenth to the implicit selection. AgentCatalog owns
registration, BehaviorRouter handles semantic dependencies and the gateway
enforces the same selection for discovery and invocation. Startup performs
no inference. Operator indexing and semantic refresh remain separate.

A `PublicationProof` belongs to one synchronous verification pair.
For a strict inventory or single-file declaration, the first pass decodes
facts while hashing the same compressed stream, including its suffix.
It checks that hash against the publication observation and keeps only a
purpose-bound fingerprint of the successful validation. The second pass
reads and hashes the publication and source again. The fingerprint must
match before the answer or any grant can escape. Changes to the receipt,
manifest, graph, facts or source invalidate this pair. Existing root, link,
generation and strict native checks remain active. Each follow-up open
or citation starts a new pair. There is no additional cross-request cache.
Preview reads have no fact dependency. The independent manifest and graph
caches retain their own byte checks.

`InlineEvidence` projects a source window and eligible static citation from
the same immutable observation before the final recheck. An inline selection
requires the corresponding source consumers. Failed validation or overflow
discards both results and commits no new grant. The default inline request
keeps no handle. Explicit handles reuse existing scope and expiration rules.
Each nested result still has its own 4,096-byte ceiling.

`GraphEvidence` binds each explicit graph query to its observation mode
and publication. Indexed caller queries read only stored relationships for
one method ID. In sites mode the same plugins inspect immutable text from
the files they consume. The response waits for source identity, digest and
publication checks to repeat successfully. This bounds source work to 2 MiB
per file and 32 MiB total per observation. It does not validate all resolution
dependencies. A checked site can coexist with new callers or changed bindings.
Strict remains the implicit graph mode. Only strict graph answers can mint
references. Navigation in sites mode accepts a separately checked file preview.

`SourceAccess` separates ordinary local reads from notification and model
storage. It walks directory handles without following links, checks file
and parent identity, bounds input and validates on close. Inventory compares
two samples including identity. Unsupported providers cannot assert current
health. A future provider must qualify links and replacement handling on
its own filesystem before enabling reads.

AgentReferences shares a bounded session registry across proof modes.
Explicit file verification rechecks only the selected source and pins
publication metadata and artifact membership for a declaration.
DeclarationAnchorProvider confirms the identifier on issuance and reuse.
No graph or behavior operation accepts these pins as strict authority.

For legacy serve, the **Core tier has 13 tools** and advanced adds 17 = **30 registered**.
The registered interfaces group around these service responsibilities:

| Responsibility | Tier | MCP tools |
|---|---|---|
| Locate and read | Core | `search_artifacts`, `search_source`, `resolve_symbol`, `get_code_fragment`, `get_architecture`, `traverse` |
| Assemble context | Core | `assemble_related_context`, `assemble_fix_context` |
| Assess change | Core | `impact`, `recommend_tests`, `check_facts` |
| Explain usage/delivery | Core | `get_tool_docs`, `read_cached_result` |
| Inspect facts | Advanced | `get_artifact`, `describe_artifact_structure`, `get_cluster_info`, `get_plugin_info`, `get_test_coverage` |
| Manage/inspect index state | Advanced | `manage_project_index`, `manage_snapshot`, `quality_report` |
| Analyze graph and change | Advanced | `query_graph`, `structural_search`, `trace_boundary_flow`, `explain_related`, `explain_stack_trace`, `detect_smells`, `find_unreferenced`, `validate_refactoring`, `assemble_review_context` |

With an explicit `ER_MCP_TOOLS` selection the production gateway retains
only the named handlers. It can also register `er_project`, `er_lookup`,
`open_source`, `cite_source`, `find_callers`, `find_usages`, `navigate_java`, `find_change_tests`, `trace_service_candidates` and `search_code_by_behavior` from AgentCatalog.

The service candidate tool uses the same traceFromEntrypoint service as
trace_boundary_flow, then a checked typed publication. It follows interface
calls, incoming overrides, explicit field uses, optional direct repository
extensions, outgoing entity bindings and literal table mappings. The
watch and generation checks span the entire operation. The service view
corroborates extractor graph-1 edges from raw per-file links. It refuses
publications with a predecessor. Inspect at most eight interface targets
and deliver up to 16 candidates, 16 mapped paths and 16 detailed stops
overall. Fit 32768 content bytes by removing complete trailing candidates.
No path selects an active implementation.

AgentNavigation scopes typed outgoing links to the preview or the JUnit
sibling. For a changed method it walks incoming sites directly or through
one production method. It checks the first caller against the JUnit
provider. NavigationPage returns distinct tests before additional paths,
uses the session's staged source references and keeps recommendation
tiers separate. Work caps include 128 file methods or test candidates,
32 production intermediates, 512 mediated site combinations and 512
result items. Overflows refuse proof. An empty page leaves coverage open.
Both the MCP and CLI adapters use AgentProject to check a pinned root against
publication state before and after a bind. AgentInventory compares two
bounded working-tree samples with the stored file hashes. These observations
are advisory. A separate agent process is unnecessary for this check.

AgentLookup uses typed resolver and ranked search callbacks from the same
facade as the bind. Indexed answers require a matching publication before and
after the read. SourceContentSearchService scans profile candidates with a
64 MiB input budget and counts all matches while retaining only a bounded
prefix. AgentFiles walks the pinned tree up to 32 levels and 50,000 entries.
It accepts regular single-link inputs. Scoped Java search reads at most 2 MiB
per file and 64 MiB total, rotates across files and keeps at most 100 hits per
file and 10,000 overall. Stateless cursors recheck the request, root, observed
paths, warnings and ordered results. Text cursors additionally bind scanned
bytes. The supported environment is a stable trusted Unix tree. There is no
continuous observation or promise of an atomic working-tree snapshot.
The adapters serialize a canonical JSON tree to preserve repeated row fields.
The optional lookup has no child process, model or automatic indexing.

AgentCallers resolves exact method choices and traverses typed incoming
edges from IncomingEvidence. The Java source plugin confirms the declaration,
directed resolution and invocation coordinates against the checked source.
CallerPage orders distinct coordinates, binds continuations to the filters
and observation, and stages only the grants on the delivered page. The
second watched observation must still agree. Reused incremental links
require raw file evidence. No internal snapshot payload is delivered.
Current text usages use the scoped AgentFiles path independently of the graph.

For caller requests, unsafe Java text unrelated to a proof can be omitted
from the displayable map. The count is reported. Ownership, events, byte
limits and hashes still apply to all files. Both grant consumers repeat
the issuing policy. Omitted bytes can never supply a declaration or site.

AgentReferences serializes grants for one initialized connection. Reinitializing
clears them. The FIFO table stores random 128-bit selectors, observation pins,
coordinates, identity, role and monotonic expiry. It retains no source text.
Previews bind one selected file. Verified reads bind the full scoped Java tree,
fact-cache file hashes, generation, graph, publication and manifest. Both paths
compare two watched samples per operation. Pins include identity, change time and
content digests. The guard uses JDK 25 foreign calls to Linux x86-64 libc for
no-follow descriptor-relative opens and synchronous inotify polling. It reads
pinned descriptors via procfs. No native library is shipped. Unavailable native
access or a failed observation prevents a checked answer.

The root, observed directories, files and publication inputs must be owned by
the effective user without group or other write bits. Use regular single-link
files. Limits include 32 levels, 50,000 entries, 2 MiB per Java input,
64 MiB streamed Java input per pass, 32 MiB of distinct required Java
inputs, 16 KiB publication, 16 MiB manifest and 192 MiB each for
graph and compressed facts. Revalidation costs scale with the observed input.
Strict full inventory verification hashes every Java input and checks
UTF-8 and text safety before and after the operation. SourceHistory retains
at most 4096 relative paths totaling 262144 UTF-16 units per agent project.
It compares new, changed and missing paths against the last successful pair.
The key for text safety and window flags includes the path, full Linux stamp
and freshly computed SHA-256. A same-stamp digest mismatch refuses the
operation and clears history. Each concurrent pair has a private candidate.
Overflow disables reuse for the rest of the pair and publishes an empty
snapshot. Only a successful pair can publish against its original state.
There is no background watcher between requests. Every strict grant depends
on the full tree pin. All selected files and publications are checked anew.
The next strict read coalesces saves without scheduling an index update.
During the callback, SelectedSources reopens required files under the same
guard and checks stamps and raw hashes before returning normalized text.
Repeated access reuses the string on the producer thread only. The loader
expires before the final scan. Failed selections suppress release even if
the producer caught the failure. The two scans and materialization can
read up to 160 MiB of Java inputs per pair. This excludes metadata, plugin
work and JVM object overhead. Only unsafe text excluded by caller checks
contributes to excludedSourceTexts. An unrequested file is still verified.
The guard assumes a trusted stable local filesystem and honest producers.
Missed watches, unsafe selected text and observed drift prevent release. Events are
watched during each operation. Restorations with no observable change between
operations can go undetected. Checked answers use direct delivery.

See the [agent workflow](README.md#agent-surface) for usage.
[McpServerMain](retrieval-mcp/src/main/java/io/effective/retrieval/mcp/McpServerMain.java)
owns registration; `ER_MCP_TOOL_TIER=advanced` widens the MCP surface.

MCP and CLI call the same service layer through their facades. MCP adds JSON-RPC,
input/output schemas, response formatting, bounds and cached-result delivery;
CLI adds command parsing and local process exit codes. Tool names and CLI command
names are not interchangeable.

Context tools combine deterministic retrieval with ranked artifacts, relationship
paths, tests, change-risk reasons and follow-up handles. Eligible oversized
results can be cached with a `resultHandle` and read through `read_cached_result`
instead of re-running the operation. Inspect delivery status and bounds; a
summary or deferred wrapper is not the complete result. Handles are local to the
server's cache and lifetime.

`get_tool_docs` provides expanded tool contracts and workflow/routing sections.
Optional MCP trace records describe call shapes and index census without
recording argument values; tracing is an observe-only local facility.

## 10. Freshness & Generation Coherence

Artifacts, links, manifests, diagnostics and auxiliary state belong to a serving
generation. Index/graph mismatches and incompatible formats must be exposed or
refused rather than mixed into an apparently healthy answer.

Distinguish three questions:

| Question | Evidence to inspect |
|---|---|
| Did this indexing attempt finish? | Job/attempt outcome and diagnostics |
| What generation is serving? | Bound project, generation identity and freshness |
| What did it cover? | Artifact/link counts, extraction coverage, skip receipts and unresolved domains |

An attempt can fail while the prior generation keeps serving. `PARTIAL` and
`INVALID` describe degraded published state; `FRESH` alone is not proof that
reflection or every framework feature was resolved. Degraded artifact and
structural search responses carry freshness and causes. Producing CLI commands
exit 3 for degraded publication unless the operator accepts `--degraded-ok`.

## 11. Extension Seams

| Need | Extension point |
|---|---|
| New framework or format | `RetrievalPlugin`, extractors, descriptor and ServiceLoader provider |
| Java parser/enricher | `retrieval-java-parse` interfaces and shared per-run parse state |
| Cross-plugin relationship | Public IDs, `ArtifactLookup`, declared kinds/types and optional dependencies |
| Default packet/search graph following | `LinkTypeSemanticContribution` declarations and ownership validation |
| Searchable literals or relationship details | Shared `SearchLiteralFields` / `LinkFacetFields` contracts and declared served fields |
| Structural search | Plugin descriptor `structuralAttributes` declarations |
| Index coverage validation | Plugin `structuralPlausibilityRules()` |
| Correct cache invalidation | Plugin version, profile inputs and `indexInputFingerprint(profile)` |
| Derived identity rebinding | `reboundArtifactIds` and `RebindingContext` |
| Project conventions | Root profile, common selectors, plugin settings and manual links |

See [plugin authoring](PLUGINS.md#6-authoring-a-plugin) for wiring and verification.

## 12. Deferred / Out of Scope

Current indexing is static analysis with explicit resolution limits. The platform
does not provide an OS sandbox for untrusted plugins, a distributed multi-user
graph database, complete runtime-behavior verification or LLM-generated facts on
the core retrieval path. Plugin support should be checked in the catalog and
configuration schema rather than assumed from a file extension.

## 13. Glossary

| Term | Meaning |
|---|---|
| Artifact | Identified graph node representing a code, configuration or documentation fact |
| Link | Typed, evidenced relationship between artifact IDs |
| Producer | Stable component/plugin identity responsible for a fact |
| Evidence | Source and reason supporting a fact, with confidence and location precision |
| Profile | Project-root configuration consumed during indexing and selected read operations |
| Generation | Published, attributable index/graph state |
| Fact cache | Persisted extraction inputs and facts used for safe incremental reuse |
| Receipt | Generation-bound attribution of a file's production, skip or known processing outcome |
| MADD | MCP automatic deferred delivery through cached-result handles |

Maintain module/plugin/tool inventories against the root POM, ServiceLoader
providers and gateway registration when changing these contracts.
