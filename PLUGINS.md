# Effective Retrieval — Plugin System

> How the plugin layer works, how to author and integrate a plugin, the current
> plugin catalog, and how to configure plugins per project.
> Architecture context: [`ARCHITECTURE.md`](ARCHITECTURE.md).

---

## AI Quick Card

| Field | Value |
|-------|-------|
| **What a plugin is** | A self-contained module that owns knowledge of one technology/format and emits `Artifact`s + `Link`s from it |
| **Discovery** | JVM `ServiceLoader<RetrievalPlugin>` — a `META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin` file names the impl class |
| **Contract module** | Plugins compile against `retrieval-core-api` **only** — never against core-runtime, Lucene, or another plugin's internals |
| **Entry interface** | `io.effective.retrieval.core.api.plugin.RetrievalPlugin` |
| **Registration record** | `PluginDescriptor` (id, version, deps, artifactKinds, linkTypes, diagnostics, configSchema, …) |
| **Extraction** | `ArtifactExtractor.extract(projectRoot, ctx)` → nodes; `LinkExtractor.extract(ctx)` → edges |
| **Cross-plugin rule** | Interact only through **public artifact IDs**, registered kinds/types, and `ArtifactLookup` — no private casts |
| **Specialized vs generic** | *Specialized* = deep framework semantics (Spring, MyBatis, JPA). *Generic* = format/heuristic (properties, markdown, xml-fallback, lexical-join) |
| **Per-project config** | `retrieval-profile.yml` → `pluginSettings.<namespace>` block per plugin |
| **Failure model** | A failed plugin publishes **no** partial artifacts; it emits a diagnostic naming the plugin, state, and recovery |

---

## Table of Contents

1. [Design & Boundaries](#1-design--boundaries)
2. [The `RetrievalPlugin` SPI](#2-the-retrievalplugin-spi)
3. [The `PluginDescriptor`](#3-the-plugindescriptor)
4. [Extraction Contracts](#4-extraction-contracts)
5. [Plugin Lifecycle](#5-plugin-lifecycle)
6. [Authoring a Plugin](#6-authoring-a-plugin)
7. [Integrating with Other Plugins](#7-integrating-with-other-plugins)
8. [Plugin Catalog](#8-plugin-catalog)
9. [Per-Project Configuration](#9-per-project-configuration)
10. [Rules Checklist](#10-rules-checklist)

---

## 1. Design & Boundaries

The platform is **plugin-first** (Constitution Principle I): all Java-stack
technology knowledge lives in plugins; the core provides only shared runtime —
artifact/graph storage, schema registration, plugin loading, indexing
orchestration, and MCP/CLI transport.

**Hard boundaries (enforced in code review):**

- Core modules (`retrieval-core-*`, `retrieval-index-lucene`,
  `retrieval-graph-snapshot`) **do not import** any `retrieval-plugin-*` package.
- A plugin depends on `retrieval-core-api` and may declare *optional*
  integration with other plugins, but **must still produce useful artifacts when
  optional plugins are absent**.
- Cross-plugin behavior flows through registered artifact kinds, link types,
  schemas, and graph queries — never private type casts or package coupling.
- Each plugin is independently buildable, testable, and documentable.
- Plugins run **local code under least privilege**: no reading outside configured
  roots, no intentional secret indexing, no network egress of project content
  unless the profile explicitly enables it. XML parsers must disable external
  entity/DTD resolution.

Namespaced strings are the vocabulary: artifact kinds (`java.class`,
`spring.bean`, `db.table`), link types (`injects`, `renders`, `writes`), and
confidence values (`EXACT`, `INFERRED`, `HEURISTIC`, `MANUAL`). Closed enums for
plugin-defined kinds/types are **forbidden** in core APIs.

---

## 2. The `RetrievalPlugin` SPI

`io.effective.retrieval.core.api.plugin.RetrievalPlugin` — one method is
required, the rest are opt-in defaults:

```java
public interface RetrievalPlugin {
    PluginDescriptor descriptor();                              // REQUIRED

    default List<ArtifactExtractor> artifactExtractors();       // nodes
    default List<LinkExtractor> linkExtractors();               // edges
    default List<RoleClassifier> roleClassifiers();             // sub-typing / role provenance
    default String summarize(Artifact artifact);                // deterministic, ≤2ms, never throws
    default List<EntrypointKindDeclaration> entrypointKinds();  // which kinds are trace entrypoints
    default Optional<VersionConflictPlan> versionConflictPlan();      // same-id dedup conflict data
    default Optional<ResolutionKeyDeriver> resolutionKeyDeriver();    // bounded incremental re-link
    default Set<String> crossFileAggregateKinds();              // kinds assembled from per-file contributions
}
```

| Extension point | Purpose |
|-----------------|---------|
| `descriptor()` | Identity + declared contracts (see §3). The only required method. |
| `artifactExtractors()` | Produce graph **nodes** from project files. |
| `linkExtractors()` | Produce typed graph **edges** (may cross plugins via public IDs). |
| `roleClassifiers()` | Attach role/sub-type provenance to artifacts (e.g. config `role`). |
| `summarize(artifact)` | Build a deterministic one-paragraph summary from structured fields (no LLM, no I/O). Runs before persistence. |
| `entrypointKinds()` | Declare which artifact kinds are entrypoints and the link-type chain that resolves their handler — consumed by `trace_boundary_flow`. |
| `versionConflictPlan()` | Optional data for the core same-id dedup conflict hook (core never names framework types). |
| `resolutionKeyDeriver()` | Optional deriver enabling bounded incremental re-link (re-parse only the change-set closure). |
| `crossFileAggregateKinds()` | Kinds whose one record is assembled from **per-file contributions** (feature 499; see §4). Empty by default. |

### `LinkTypeSemanticContribution` (feature 371) — what your link types *mean*

A **separate** `ServiceLoader` SPI, registered under
`META-INF/services/io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution`, not a method
on `RetrievalPlugin`:

```java
public interface LinkTypeSemanticContribution {
    String pluginId();
    Map<String, LinkTypeTier> linkTypeTiers();   // your link types -> a core-owned semantic tier
    Set<String> ownedArtifactKinds();            // the kinds clustering treats as nodes
    default List<PacketExpansionDeclaration> packetExpansions() { return List.of(); }  // feature 501
    default Set<String> appendixFollows() { return Set.of(); }                          // feature 526
    default Map<String, List<String>> servedLinkFields() { return Map.of(); }           // feature 529
}
```

`LinkTypeTier` is core-owned and framework-agnostic — `STRUCTURAL_STRONG, CROSS_STACK, DATA_ACCESS,
STRUCTURAL_MEDIUM, TEST, CONFIG, WEAK`. **Core owns the vocabulary; your plugin owns the membership.**
That split is what lets a generic core consumer follow your edges without core naming them, which
Principle II forbids.

**Rules.** You may only declare link types your own `descriptor().linkTypes()` lists — a declaration
for a type you do not own is ignored with a `linktype.group.unowned` diagnostic. Two plugins declaring
the same type at the *same* tier is agreement, not a conflict (`has_risk` has four owners); at
*different* tiers the lexicographically smaller `pluginId` wins and a `linktype.group.conflict`
diagnostic is emitted.

**Why an SPI rather than a field on `EdgeTypeDeclaration`.** That record already carries two additive
opt-ins — `reportWhenDropped` (268) and `negativeClaimPosture` (321) — and **zero plugins populate
either**. An optional record component defaults quietly to nothing; an SPI method is a positive act.
Feature 371 is graded on population for that reason.

**What declaring gets you today.** The graph appendix follows tier-declared types when
`semanticGroupExpand` is on (default off). Tiers do not drive packet expansion. That is a separate,
explicit opt-in, described next. Run `er link-census` to see, per link type, what was produced and which
operations follow it.

**Packet expansion (feature 501).** `packetExpansions()` lets your plugin ask `assemble_related_context`
to follow one of your link types. Each `PacketExpansionDeclaration(linkType, intent, direction, weightBp)`
names a `MODIFY` or `UNDERSTAND` intent, an `INCOMING` or `OUTGOING` direction, and a weight from 1 to
10000. A declaration takes effect for every project, on the default path. It is plugin data, not a profile
setting or a request control (`assemble_related_context` still accepts no retrieval controls, ROADMAP
`#119`). java-source declares `references_type` (7000), `extends` (8000) and `implements` (8000), all
`MODIFY`/`INCOMING`, so a `modify` packet for a type shows its dependents.

How a declared link is walked:
- It is followed from the seeds only (hop 1), never from a candidate the walk discovered.
- Import-only links (`defaultWalk: exclude`) and links inside one source file (the type's own tree) are
  never walked.
- A candidate that only declared links reached is served but not expanded further: the **leaf rule**. If a
  baseline link also reaches it at the same hop, it is expanded as before.
- A declared link to a seed is eligible as a relationship path, carrying its evidence.

Declarations are checked once, at runtime construction. Each refusal is ignored and reported with a code:

| Code | When |
|---|---|
| `linktype.packet.unowned` | the link type is not in your `descriptor().linkTypes()` |
| `linktype.packet.conflict` | two owners declare the same (type, intent, direction) with different weights; the smaller `pluginId` wins |
| `linktype.packet.baseline_collision` | the frozen ranking baseline already follows the type |
| `linktype.packet.unsupported` | the declaration is `UNDERSTAND`/`INCOMING`, which the understand walk never reads |

Every accepted declaration appears in `er link-census` as `packet-<intent>:<direction>:<pluginId>`. A
packet that no declared link reaches is byte-identical to one built with no declarations.

**Appendix follows (feature 526).** `appendixFollows()` names link types the search graph appendix should
walk in reverse, from a seed to the artifacts that link to it. Use it when a search that finds the target of
your link should also show its source: entrypoint-xml declares its three handler links, so a search that
finds a handler method or bean also serves the XML entries it handles as `GRAPH` rows. Feature 527 added one
handler link each from jaxrs (`jaxrs.endpoint.handled_by`: a resource method serves its endpoint), web-xml
(`web.routes_to`: a servlet or filter serves its URL mappings) and scheduling (`scheduling.runs`: a scheduled
method, or its class when the method is unresolved, serves the schedule that runs it). The handler links of the
annotation-entrypoint, spring-beans (`spring.endpoint.handled_by`), web-xml (`web.handled_by`) and struts-xml
(`bean.backs_action`) plugins are already in the frozen eight, so they are not declared. A declared type is
followed whenever `graphExpand` is on (the served default), independent of `semanticGroupExpand`. Only the
scope widens: the seeds, the per-seed quota and its fill, the global cap of 25 and the placement are the
walk's own, and the row's rationale is the usual `graph-expanded from <seed> via <linkType> (<CONFIDENCE>)`.
An `INFERRED` link scores 0.85 of its seed, so `EXACT` neighbours win the cap first.

Declarations are resolved in the same scan as packet expansion. Two owners of one type is agreement: the
smaller `pluginId` is recorded, with no diagnostic. Each refusal is ignored and reported:

| Code | When |
|---|---|
| `linktype.appendix.unowned` | the link type is not in your `descriptor().linkTypes()` |
| `linktype.appendix.baseline_collision` | the frozen appendix scope already follows the type |

An accepted type appears in `er link-census` as `graph-appendix` followed by `graph-appendix:<pluginId>`.

**Served link fields (feature 529).** `servedLinkFields()` maps each of your link types to the ordered
`Link.fields` keys that graph responses may serve. Where an `impact` row, a `traverse` path edge or path-mode hop,
or an `explain_related` proof hop crosses such a link, the response carries `linkFields`: an object of the declared
keys present on that link, in declared order (a null or blank value is absent; a list is served as a list). On
`traverse` path rows it is a list parallel to `linkTypes`, with `{}` for an edge without fields, and the key is
present only when at least one edge has fields; markdown and plain `impact` print a `- fields: k=v; k=v` line (a
list joined by `, `). Nothing else changes: no walk, row, order or score, and a row that crosses no declared link
is byte-identical. Undeclared keys, such as the pipeline-stamped `architecturalRole`, are never served. Core names
no key: the output schemas describe the envelope only, and the keys are documented here, with their plugin.

spring-beans declares `verb`, `clientPath`, `matchedPattern` for `feign.http.invokes` (the request line's verb,
its path as written, and the endpoint pattern it matched) and `clientPath`, `matchedPattern` for
`spring.http.invokes` (the path recovered from the `RestTemplate`/`WebClient` call and the pattern it matched).

Declarations are resolved in the same scan; the first owner in `pluginId` order is recorded. A key is trimmed and a
duplicate collapses to its first occurrence. Each refusal is ignored and reported, and none fails startup:

| Code | When |
|---|---|
| `linktype.fields.unowned` | the link type is not in your `descriptor().linkTypes()` (one line per declared key) |
| `linktype.fields.reserved_key` | the key is one core reads itself: `sites`, `members`, `defaultWalk` (`LinkFacetFields`) |
| `linktype.fields.blank_key` | the key is blank |

All non-`descriptor()` methods default to empty/no-op, so a minimal plugin
overrides only what it needs.

---

## 3. The `PluginDescriptor`

`descriptor()` returns one `PluginDescriptor` record. Core builds its schema
registry, edge-type registry, entrypoint registry, and config validation from
these declarations. Fields:

| Field | Meaning |
|-------|---------|
| `id` | Namespaced plugin id, e.g. `spring.beans`, `java.source`. Stable — used as the artifact/link **producer**. |
| `version` | Plugin version. Bump it when extraction changes so the next CLI or MCP refresh rebuilds the old facts. |
| `required` | `PluginDependency` list — startup **fails fast** if a required plugin is missing or the core API version is incompatible. |
| `optional` | Optional plugin integrations — used when present, gracefully absent otherwise. |
| `artifactKinds` | Namespaced kinds this plugin may emit. |
| `linkTypes` | Namespaced link types this plugin may emit. **Emitted links must stay within this set.** |
| `diagnostics` | Stable diagnostic codes this plugin can raise. |
| `integrations` | `PluginIntegrationRule`s describing cross-plugin behavior. |
| `tools` | `PluginToolDescriptor`s — MCP tools the plugin contributes. |
| `documentation` | `PluginDocumentation` entries surfaced via `get_plugin_info` / `get_tool_docs`. |
| `surfaces` / `workflows` / `playbooks` / `capabilities` | Agent-facing surface capability + recommended-workflow metadata. |
| `configSchema` | `PluginConfigKey` list — self-describing config keys (validated by `PluginConfigValidator`). |
| `edgeTypeDeclarations` | Optional per-edge metadata; when empty, core derives bare-name declarations from `linkTypes()`. |
| `structuralAttributes` | `StructuralAttribute` declarations that make the plugin's attributes structurally searchable (`structural_search`). |

The record ships back-compat constructor overloads (10/14/15/16-arg), so adding
a new descriptor capability never breaks existing plugins.

**Fail-fast startup:** missing required plugin, incompatible core API version, or
conflicting schema/edge-type registrations abort startup with a diagnostic
rather than producing an inconsistent graph.

---

## 4. Extraction Contracts

### ArtifactExtractor (nodes)

```java
public interface ArtifactExtractor {
    List<Artifact> extract(Path projectRoot, ExtractionContext context);
}
```

Reads selected files (within configured roots) and returns evidence-backed
`Artifact`s. Every artifact must carry a deterministic ID, a declared kind, the
producer, and source evidence (project-root-relative path + 1-based inclusive
line range, or an explicit approximate/partial marker per
`evidence-rules.md`).

### Cross-file aggregate records (feature 499)

Some records are facts about the whole project rather than about one file: `external.java.type` names a type
declared outside the repository, and its evidence lists every in-tree site that referenced it. A per-file-safe
plugin that minted such a record once per run would give the fact cache a record under one "owning" file only, so
an incremental run could narrow its evidence, duplicate a site, keep a stale one, or lose the record and its edges.

Declare the kind in `crossFileAggregateKinds()` and emit one **contribution** per (id, file) instead:

- every contribution of an id carries **identical** non-evidence content (`kind`, `module`, `name`,
  `qualifiedName`, `summary`, `searchableText`, `sourceLocation`, `fields`, `producer`); only `evidence` (that
  file's sites) and `generationId` may differ;
- each contribution's evidence should be `AggregateEvidence.assemble(...)` of its sites (collapsed, totally
  ordered, capped at `AggregateEvidence.CAP`), the same rule the platform applies to the union, so capping per
  file loses nothing.

Before its ordinary duplicate merge, the platform replaces each conforming id group with **one** record:
- the shared identity;
- the assembled evidence union;
- the generation id of the contribution that holds the union's first entry.

This is **silent**: no `index.duplicate_artifact_merged` WARN and no `duplicateOccurrenceCount`. Plugin-status
artifact counts, the coverage census and `role.unknown` count each id once. A group that breaks the contract
(any non-evidence difference) falls back to the ordinary, visible merge. Because the fact cache keeps each file's
own contribution, every single-file incremental edit gives the record a forced rebuild gives. Declaring a kind
changes the cached shape, so bump the plugin version in the same change.

Two limits:
- **Declare only kinds your plugin produces.** A declared kind is matched on `kind` whichever plugin emitted the
  artifact.
- **Some role diagnostics count per contribution.** `role.invalid`, `role.ambiguous` and `role.failed` are still
  raised once per contribution, so a role classifier for an aggregate kind would report once per file. Only
  `role.unknown` is de-duplicated.

### LinkExtractor (edges)

```java
public interface LinkExtractor {
    List<Link> extract(LinkContext context);
    default boolean boundedRelinkSafe(LinkContext context) { return false; }
}
```

Emits typed `Link`s between artifact IDs. `LinkContext` provides `ArtifactLookup`
so a plugin can resolve targets produced by *other* plugins through public IDs.
Every link carries a type (within the descriptor's `linkTypes`), a confidence
value, and evidence; inferred edges expose their resolution strategy and
candidate count.

`boundedRelinkSafe` defaults to `false` (safe re-link-all). A source-file-local,
re-parsing extractor may opt in (recording its consulted resolution keys via
`LinkContext.recordResolutionKeys`) so the incremental path re-parses only the
change-set closure — but it **must** return `false` when a resolution mode the
closure cannot cover (e.g. a type-hierarchy symbol solver) is active.

### Skip diagnostics become receipts (feature 533)

When an extractor gives up on a file, the diagnostic it emits is recorded as a **skip receipt**: one row per
(plugin, path, code), queryable by path or as a listing (`manage_project_index action=receipts`,
`index receipts`). Receipts are taken before any `budgetDiagnostics` sampling, so a budget that keeps one sample
still leaves a receipt for every file. They never change a generation's state. Core recognises a skip by rule,
never by plugin id:

| Signal | Category |
|---|---|
| `details.skipReason` = `too_large` | `too_large` |
| `details.skipReason` = `parse_failure` or `parse_failed` | `parse_failed` |
| `details.skipReason` = `unreadable` | `unreadable` |
| any other string `details.skipReason` | `other` |
| otherwise, the code's local name (after the first `.`, with `-` and `.` read as `_`) ends in `file_too_large` | `too_large` |
| … ends in `parse_failure`, `parse_failed` or `parse_error` | `parse_failed` |
| … ends in `read_failure` or `read_failed` | `unreadable` |

Anything else is not a skip. The path is a string `details.path` if present, else `sourceLocation`; either may be
absolute under the project root or project-relative. A skip with no path under the root is counted per plugin and
category as *unattributed*, never given an invented path. A plugin that wants its skips recorded therefore names
the code by the suffix rule, or sets `details.skipReason`, and carries the file's path.

---

## 5. Plugin Lifecycle

```mermaid
flowchart LR
    A["JVM ServiceLoader<br/>discovers plugins"] --> B["descriptor() collected"]
    B --> C["Validate deps + API version<br/>+ schema/edge-type registries<br/>(fail fast on conflict)"]
    C --> D["File selection<br/>(profile roots/patterns)"]
    D --> E["artifactExtractors()<br/>→ nodes + summarize() + roles"]
    E --> F["linkExtractors()<br/>→ edges (cross-plugin via IDs)"]
    F --> G["Persist: Lucene index<br/>+ graph snapshot (+ clusters)"]
    G --> H["Served via MCP / CLI<br/>with evidence + confidence"]
```

Isolation: a plugin that throws during extraction publishes **no** partial
artifacts for that run; the coordinator records a diagnostic identifying the
plugin, its lifecycle state, and the recovery action. Incremental runs skip a
plugin entirely when no file in its declared **type domain** changed.

---

## 6. Authoring a Plugin

Minimal steps to add a new technology/format plugin:

1. **Create a Maven module** `retrieval-plugin-<name>`, depending on
   `retrieval-core-api` (and the `retrieval-java-parse` seam only if you need
   Java ASTs). Do **not** depend on core-runtime, Lucene, graph-snapshot, or
   another plugin's implementation.
2. **Implement `RetrievalPlugin`.** Return a `PluginDescriptor` with a
   namespaced `id`, your `artifactKinds`, `linkTypes`, `diagnostics`, and
   (optionally) `configSchema`.
3. **Implement `ArtifactExtractor`(s)** — parse your files, emit
   evidence-backed artifacts with deterministic IDs and namespaced kinds.
4. **Implement `LinkExtractor`(s)** — emit typed links; resolve cross-plugin
   targets through `ArtifactLookup` and public IDs.
5. **Override `summarize()`** to produce a deterministic, search-friendly
   summary from your structured fields (optional but recommended).
6. **Register via ServiceLoader:** add
   `src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin`
   containing the fully-qualified impl class name.
7. **Add the module to the root `pom.xml`** reactor and to
   `retrieval-distribution` so it ships in the shaded jar.
8. **Write tests** — artifact-extraction + link-extraction unit tests, and a
   graph-fixture integration test over `samples/`. Meet the **2:1 test-to-prod
   LOC** budget (Constitution Principle IV) or record why not in the plan.

Golden/fixture tests are required whenever you add or change artifact IDs,
schema fields, link types, or confidence rules.

### XML producers: cite the start tag's opening line (feature 504)

After a StAX `START_ELEMENT`, `reader.getLocation()` is just past the start tag's
`>`, so a start tag split over several lines would be cited from its **last** line.
Do not use that number as an element's start line. Use the SDK instead:

- **`XmlStaxStackParser`**: `XmlStaxVisitor.onElementStart` already receives the
  opening `<` line. A visitor that also needs the start tag's last line (for
  example an id discriminator) reads `reader.getLocation().getLineNumber()`
  during the callback. `onElementEnd` is the closing-tag line, as before.
  Before 504 `lineNumber` was the tag's last line: an out-of-tree visitor that
  derived ids from it should read the tag-end line as above and bump its
  version.
- **Your own StAX loop**: open the reader with
  `XmlStartTagLines.open(factory, bytes)` (or `open(factory, text)` when you
  already hold the decoded text) and use it for every call. At a
  `START_ELEMENT`, use `startLine().orElse(tagEndLine)`. The walk back from
  `>` to `<` is exact, because a well-formed start tag contains no raw `<`.
- **`startLine()` is empty** when the charset is unknown, for a start tag
  beyond the first byte the parser's strict reader rejects (tags before that
  byte are still located; the parse then fails as it always did), or when DTD
  support and entity replacement are both on and the DTD declares an entity
  containing markup. Fall back to the tag-end
  line, which is what was recorded before. A text that disagrees with the
  parser throws `XMLStreamException`; report it as your parse failure.
- **Evidence shape**: an element's own range is `[<, closing line]`. A record
  for the start tag alone is `[<, tag end]`: build `EXACT_RANGE` when the two
  differ and keep `EXACT_LINE` when they are equal, as two literal
  `Evidence` constructions (the precision roster counts them).
- **Ids do not move**: a line embedded in an id stays the tag-end line it has
  always been. When your output changes, bump the plugin version so an
  upgraded install re-extracts.

---

## 7. Integrating with Other Plugins

Cross-plugin composition is how end-to-end traces (URL → controller → service →
table) are built without any plugin importing another:

- **Declare** the relationship in the descriptor: `optional` dependency +
  `integrations` (`PluginIntegrationRule`).
- **Link across** by targeting the *public artifact ID* another plugin produces
  (looked up via `ArtifactLookup`), using a link type in **your** `linkTypes`.
- **Degrade gracefully:** if the optional plugin is absent, your plugin still
  emits its own artifacts and any links whose targets it can resolve alone.
- **Entrypoint chains:** contribute `entrypointKinds()` so `trace_boundary_flow`
  can walk from your entrypoint kind through a declared link-type chain into
  handlers produced by other plugins (e.g. XML entrypoint → service-def →
  `db.table` terminal).

Example integration surfaces already in the tree: annotation/XML entrypoints →
Spring beans → JPA/MyBatis → SQL/Liquibase `db.table`, and the default-excluded
`lexical.*` cross-tier join that links config keys to classes.

---

## 8. Plugin Catalog

<!-- CATALOG:BEGIN -->
**25 plugins.** All ship in the shaded `retrieval-distribution` jar and load via
ServiceLoader; a plugin is *active* when matching files exist (discovery-gated)
unless marked opt-in below. Artifact-kind and link-type strings are verbatim.

### Specialized plugins (deep framework/format semantics) — 19

| Plugin id | Purpose | Artifact kinds | Link types | Notes |
|-----------|---------|----------------|------------|-------|
| `java-source` | Java source → class/member nodes + call/inheritance edges (JavaParser + optional ASM) | `java.class` `java.interface` `java.enum` `java.record` `java.annotation` `java.method` `java.constructor` `java.field` `java.enum_constant` `java.record_component` `java.annotation_member` `migration.risk` | `calls` `declares` `extends` `implements` `overrides` `has_risk` `references_type` | Foundational substrate most plugins build on; `*.java` locked; member and type artifacts carry search-only `bodyStringLiterals` (470); `references_type` (490; type-level sources, `members`, leaf walk since 492) is a name-resolved in-repo type reference, on by default since 492 (`pluginSettings.java-source.referencesType: off` turns it off) |
| `spring-beans` | Spring beans (annotations + XML) & MVC endpoints; HTTP client → endpoint links | `spring.bean` `spring.endpoint` | `configured_as` `injects` `spring.endpoint.handled_by` `spring.http.invokes` `feign.http.invokes` | **requires** `java-source`; entrypoint kind `spring.endpoint` |
| `jaxrs` | JAX-RS (`@Path`/`@GET`) resource classes and interfaces → HTTP routes | `jaxrs.endpoint` `jaxrs.application` | `jaxrs.endpoint.handled_by` `jaxrs.endpoint.mounted_under` | entrypoint kind `jaxrs.endpoint`; appendix follow `jaxrs.endpoint.handled_by` (527); **does NOT require `java-source`** (FR-024 — without it, endpoints still mint and only `handled_by` is absent); `PER_FILE_SAFE` |
| `spring-data-jpa` | Spring Data repositories ↔ entities | `springdata.repository` | `repository_for_entity` `queries_entity` | |
| `spring-security` | Spring Security `<intercept-url>` access rules + risk | `security.rule` `migration.risk` | `security.protects` `has_risk` | default files `applicationContext-security*.xml` |
| `jpa-hibernate` | JPA `@Entity` + Hibernate HBM → entities & tables | `jpa.entity` `db.table` | `maps_to` `references_entity` | requires `java-source`; optional cap `sql.schema-model`; supplies `versionConflictPlan()` |
| `mybatis` | XML and Java annotation mapper statements ↔ tables | `mybatis.statement` `mybatis.mapper` `db.table` | `reads` `writes` `class.implements_statement` | optional `spring-beans` |
| `sql-schema` | SQL DDL (`CREATE TABLE`) → tables; `ALTER TABLE` / `CREATE INDEX` / `MERGE` → scripts | `db.table` `sql.script` | `table.read_by` `table.written_by` `script.creates_table` `script.references_table` | declares capability `sql.schema-model` |
| `liquibase` | Liquibase XML changelogs → tables + changesets | `db.table` `liquibase.changeset` | `changeset.creates_table` | optional `sql-schema`, `jpa-hibernate` |
| `tests-junit` | JUnit test methods → production code | `test.junit.method` | `tests` `same_method_as` | requires `java-source` |
| `freemarker` | `.ftl` templates + inbound render / JS-load edges | `ftl.template` | `template.referenced_by` `template.loads_js` | name-walk: every `*.ftl` (or the active selector) outside resolved roots; pruned, non-test; suppressed only by `pluginSettings.freemarker.roots` (466) |
| `struts-xml` | Struts action mappings → beans/templates + risk | `struts.action` `migration.risk` | `bean.backs_action` `renders_template` `has_risk` | |
| `web-xml` | `web.xml` servlets/filters/listeners + routing | `web.servlet` `web.filter` `web.listener` `web.mapping` | `web.routes_to` `web.handled_by` | entrypoint kind `web.mapping` (2-hop); appendix follow `web.routes_to` (527); name-walk: every `web.xml` outside resolved roots; pruned, non-test; suppressed only by `pluginSettings.web-xml.roots` (477) |
| `javascript` | JS/TS files, AJAX endpoint calls, ES imports | `js.file` | `js.calls_endpoint` `js.imports` | default `*.js,*.ts,*.jsx,*.tsx,…`; name-walk: JS family under a `webapp`/`static` dir below the project root, outside resolved roots; suppressed only by `pluginSettings.javascript.roots` (466) |
| `maven` | Maven reactor module dependency graph | `build.maven.module` | `declares_dependency` `parent_of` `aggregates` | |
| `scheduling` | Spring `@Scheduled` methods + Quartz jobs | `scheduling.scheduled_method` `scheduling.quartz_job` | `scheduling.runs` | entrypoint kinds (both); appendix follow `scheduling.runs` (527) |
| `javadoc` | Generated Javadoc HTML → doc artifacts bridged to `java.*` | `javadoc.class` `javadoc.method` | `documents` `javadoc.references` | Jsoup; roots `target/site/apidocs`, … |
| `ofbiz-entity` | Apache OFBiz `entitymodel*.xml` + delegator calls → tables | `db.table` | `reads` `writes` | discovery-gated on entitymodel XML |
| `ofbiz-testdef` | OFBiz `testdef/*.xml` suites → test→prod links | `test.suite.junit` `test.junit.method` | `tests` | co-owns `test.junit.method` / `tests` |

**Native Feign request lines (`feign.http.invokes`, feature 522).** An interface method carrying
`@RequestLine("VERB /path …")` (OpenFeign's native contract) links from its own `java.method` to every route
endpoint that serves it (in practice a `jaxrs.endpoint` or `spring.endpoint`). Like 344's join, it selects by the
`urlPatterns` field, never by kind. The rule:

- **Paths.** Both sides are normalised the same way: the query is cut, a leading `/` is added, repeated and
  trailing slashes go, and every `{…}` variable (including a JAX-RS regex variable) becomes `{}`. So
  `/v1/runreports/{reportName}` meets `/v1/runreports/{name}`, but a literal segment never meets a template
  segment.
- **Verbs.** An endpoint accepts its `httpMethods` and `derivedHttpMethods` (JAX-RS publishes HEAD for a GET
  there), or every verb when `httpMethods` is empty (a Spring mapping that names no method). The JAX-RS plugin
  never mints an endpoint without verbs, because a sub-resource locator is not an endpoint.
- **Links and diagnostics.**
  - Confidence is `INFERRED`, with the annotation's line as evidence.
  - Several matched endpoints all get a link, plus one `feign.http.invokes_ambiguous` WARN.
  - A non-literal value gets no link and one `feign.request_line_not_literal` INFO.

**Limits.**

- The link asserts the route only: no base URL, host, port or authentication.
- There is no constant folding.
- A literal client path never meets a template server segment.
- spring-beans must be active on the project.

`spring.http.invokes` (344) is a separate contract: RestTemplate, WebClient and `@FeignClient`, matched
character for character with no verb check.

**Census.** On the Fineract sample, 56 of 77 request lines link (60 links, 41 endpoints; 4 lines match two
resources each and carry the WARN). Of the other 21, 19 call actuator, Swagger, OAuth2, TestRail and mock-server
paths that no resource serves, and two are templated client paths (`/v1/{entityPath}/downloadtemplate`) whose server
routes all spell that segment literally, so no route matches (a variable never equals a literal segment).

### Generic & framework-agnostic plugins (format/heuristic/config-driven) — 6

| Plugin id | Purpose | Artifact kinds | Link types | Activation |
|-----------|---------|----------------|------------|------------|
| `properties` | `.properties` config entries, their targets, and SQL-shaped values | `config.property` `migration.risk` `db.table` | `configures` `has_risk` `reads` `writes` | ON; `*.properties` locked; `redactKeyPatterns` default set |
| `markdown` | Markdown docs → file/section artifacts + cross-doc links + doc-trust model | `doc.file` `doc.section` | `doc.contains` `doc.references` `doc.supersedes` `doc.superseded_by` | ON (CommonMark) |
| `annotation-entrypoint` | Framework-agnostic: mints entrypoints from **config-declared** trigger annotations | `entrypoint.annotated` | `entrypoint.annotated.handled_by` | **Opt-in** — inert unless `pluginSettings.annotation-entrypoint.annotations` is set |
| `entrypoint-xml` | Framework-agnostic XML-DSL entrypoint fallback driven by profile `rules` | `entrypoint.profile` `entrypoint.profile.service` `entrypoint.profile.service_route` | `entrypoint.profile.handled_by` `entrypoint.profile.handler_bean` `entrypoint.profile.service.handled_by` `entrypoint.profile.service_route.invokes_service` `writes` | **Opt-in** — requires `java-source`; inert unless `rules` set. A handler value that names no indexed class resolves by `spring.bean` name or alias (`handler_bean`); `methodAttribute` is optional. Declares its three handler links as appendix follows (526), so a search that finds a handler serves its entries |
| `xml-fallback` | Generic catch-all indexer for unmodeled XML | `xml.element` | *(none)* | **Opt-in** — mints nothing unless `pluginSettings.xml-fallback.files` globs are set |
| `lexical-join` | Cross-tier lexical (name-match) **inference links only**, no artifacts | *(none)* | `lexical.resolves_config_key` `lexical.binds_class` | **Default-excluded** — links minted but `lexical.*` edges are hidden from traversal/impact until query-time `includeLexical` opt-in |

### Shared vocabulary (cross-plugin convergence)

Some kinds/types are intentionally co-produced so independent plugins converge on
the same graph node via exact-ID dedup:

- **`db.table`** has **five** producers — `sql-schema`, `jpa-hibernate`,
  `mybatis`, `ofbiz-entity`, `properties` — converging by exact ID.
- **`reads` / `writes`** are MyBatis-owned, co-produced by `ofbiz-entity`,
  `properties`, `entrypoint-xml`.
- **`tests` / `test.junit.method`** are co-owned by `tests-junit` and `ofbiz-testdef`.
- **`migration.risk` / `has_risk`** are shared by `java-source`,
  `spring-security`, `struts-xml`, `properties` (via `MigrationRiskFields`).
- **Literal content (472)** uses the reserved field keys in core-api's
  `SearchLiteralFields`: `bodyStringLiterals`, `distinctiveStringLiterals`,
  `annotationValues` and `value`. A plugin that writes source literals under one of
  these keys gets the BM25 suppression policy's verbatim-token support. A composite
  query token found verbatim there keeps a `java.*`/`test.*` row that the name test
  would drop. The values are stored at index time, apart from the BM25 flatten, and
  never hold the artifact's own identity or structure fields. They are code the
  developer wrote, so they may still name types: an annotation's `Foo.class`, or an
  initializer's `new Bar()`. A map item contributes only its `value` entry.
  `java-source` binds its `JavaArtifactFields` constants to these keys. `value` is a
  generic name, and a `java.*`/`test.*` producer that writes a top-level `value` opts
  its text in.
- **Link facets (490)** use the reserved `Link.fields` keys in core-api's
  `LinkFacetFields`. `defaultWalk: "exclude"` keeps a link out of every unscoped
  walk and every liveness count (`impact`, `traverse`, `query_graph`,
  `trace_path`, `reaches`, flow explanation, `find_unreferenced`, the orphan and
  untested-impact smells). A request that names the link's type in an explicit
  link scope admits it, and so does the surface's widen control (`impact`'s
  `includeImportOnly`). `sites` is a sorted list of site-kind strings. `traverse`
  and `explain_related` copy it onto the row that crossed the link as `linkSites`.
  Core reads only these keys and names no plugin link type. `graph-snapshot`'s
  `DefaultWalkPolicy` is the one predicate, and `DefaultWalkPolicyCallSitesTest`
  pins its callers. `defaultWalk: "leaf"` (492) keeps a link in every walk and
  count, but the unscoped reverse walk (`impact`, `assemble_review_context`,
  the untested-impact smell) reports the link's source as a row without
  expanding through it (the exact leaf rule, ARCHITECTURE.md). `members` (492) is
  a sorted list of the source's member ids that hold the link's sites; `impact`
  copies it onto the row as `linkMembers`. `java-source` sets all four keys on
  `references_type`: one link per (dependent type, target type), `defaultWalk`
  `exclude` for an import-only link (`importOnly: true`) and `leaf` otherwise.
  Two read models consume it (493). `validate_refactoring`'s
  `java.type-reference` domain reads incoming non-import-only links plus
  `extends`/`implements`. `check_facts depends-only-on` adds non-import-only
  targets and removes provably unused imports. Neither names the link type
  or reads `importOnly`. Both read the core-api `LinkFacetFields` keys
  only, so any plugin's link carrying a non-empty `sites` list opts in as a
  type reference. `defaultWalk: "exclude"` marks such a link import-only
  (`LinkFacetFields` Javadoc, the consumer contract).

MyBatis analyzes bounded SQL shapes from mapper XML and supported Java annotations. It uses JSqlParser for physical table roles and guarded regex recovery when the parser cannot analyze a safe source span. Selected XML `<selectKey>` and Java `@SelectKey` SQL contribute table reads and writes to the owning insert or update. Statement structure reports coverage, conditional dependencies and source evidence, including the key’s BEFORE or AFTER order. For a source-bound provider annotation, ER analyzes a uniquely named public static zero-argument method with a single source-proved String return. The evidence includes the provider and relevant binding files. Unsupported providers and drivers retain incomplete coverage. Analysis never executes application code.

Use `pluginSettings.mybatis.filePatterns` to select XML filenames. Java declarations use the project’s eligible Java roots. Optional `databaseId` selects a database variant, and `identifierValues` lists finite nonsecret identifiers for specific substitutions. An unknown identifier leaves that part unresolved while independent table references remain available.

SQL scripts (509): sql-schema reads `ALTER TABLE`, `CREATE INDEX` and `MERGE` statements as well as `CREATE TABLE`. A SQL file with at least one of them becomes a `sql.script` artifact. Its `tableRefs` field records each table it touches, with the verbs, statement ranges (at most eight) and statement count. `script.creates_table` points at each table the script creates. `script.references_table` points at each table it changes, but only when a `db.table` with exactly that id is indexed; a miss yields no link and no diagnostic. A file with only `CREATE TABLE` statements gets no script, so its output is unchanged. A script never mints a `db.table` for a table it only references. `CREATE TABLE IF NOT EXISTS x` names `x` (before 509 it named a table `IF`; the upgrade withdraws that id).

### Dependency edges between plugins

- **Hard `required`** (startup fails if absent): `spring-beans`, `jpa-hibernate`,
  `tests-junit`, `entrypoint-xml` → `java-source`.
- **`optional`** (used when present, graceful otherwise): `mybatis`→`spring-beans`;
  `liquibase`→`sql-schema`,`jpa-hibernate`; `jpa-hibernate`→cap `sql.schema-model`.
<!-- CATALOG:END -->

---

## 9. Per-Project Configuration

Repository-specific conventions live in a **`retrieval-profile.yml`** at the
project root (`<projectRoot>/retrieval-profile.yml`), loaded once per indexing
session by `ProjectProfileLoader` (changes require a re-index or MCP restart). An
absent file is fine — plugins auto-discover from standard layout. Malformed YAML
is non-fatal: it raises a `profile.settings_malformed` warning and the indexer
proceeds with defaults. **Top-level keys the loader actually reads:**

| Key | Type | Meaning |
|-----|------|---------|
| `include` | glob list | Project-root-relative include globs (e.g. `src/main/java/**/*.java`). |
| `exclude` | glob list | Project-root-relative exclude globs (e.g. `target/**`). Secret-shaped paths (`*.key`, `*.pem`, `.env*`, and non-code files *named* `*secret*`; see [Secret-skip](#secret-skip)) are excluded regardless. Hidden dirs are excluded only while no `include`/`exclude` is configured (the default excludes). |
| `sourceRoots` | map<kind, path list> | Named roots by **canonical kind** (see below); plugins consult these instead of hard-coding one layout. |
| `pluginSettings` | map<namespace, object> | **Per-plugin config, namespaced by plugin id**, plus pseudo-blocks `clustering`, `search`, `java-parse` (see below). |
| `manualLinks` | list | Operator-declared links `{from, to, type, rationale}` (`MANUAL` confidence) for facts no extractor can infer. |

> Note: the in-memory `ProjectProfile` record also carries `id` and a derived
> `profileHash` (a mismatch raises `snapshot.profile_changed` on the next index).
> Some checked-in fixtures show a fuller `id/projectRoot/includePatterns/…`
> shape — treat those as illustrative; the loader contract is the keys above.
> All profile validation is **non-fatal** (WARN + drop): non-relative paths,
> `..` traversal, and leading-`/` globs are diagnosed via `ProfileDiagnosticCodes`.

**`sourceRoots` canonical kinds:** `java.source`, `java.test`, `resource.main`,
`resource.test`, `web.resource`, `sql.source`, `jsp.source`, `ftl.source`,
`generated.source`. Legacy aliases are accepted (`java`→`java.source`,
`tests`→`java.test`, `resources`→`resource.main`, `testResources`→`resource.test`).

### Secret-skip

Before any `include`/`exclude` glob, every file is tested by one always-on rule,
`ProjectProfileLoader.shouldExclude` (feature 098; narrowed by feature 467). It feeds indexing (every
plugin's `accepts`), incremental change detection, the cached-artifact filters, and `search_source`,
which reports a skipped file under narrowing as `source.excluded_by_rule` with `ruleKind=secret_skip`.
The path is first lowercased, `\` becomes `/`, and trailing `/` are stripped. A file is then skipped
when any of these holds:

1. its **file name** (the last path segment) contains `secret` and its extension is **not** a code
   extension (below). The extension is the text after the name's last `.`, unless that `.` is the
   first character; a name with no extension (`secrets`, `deploy/secret_key`) is not code, so it is
   skipped;
2. the path ends with `.key`;
3. the path ends with `.pem`;
4. some segment starts with `.env`, **including at the project root** (`.env`, `.env.local`).

The code extensions are a closed list, not configurable:

| Family | Extensions |
|---|---|
| JVM source | `java`, `kt`, `kts`, `groovy`, `scala` |
| JS/TS | `js`, `mjs`, `cjs`, `jsx`, `ts`, `tsx` |
| Templates | `ftl`, `ftlh`, `ftlx`, `jsp`, `jspx`, `jspf`, `tag`, `tagx`, `vm` |

So `SharedConsumerSecret.java` and `secret/SecretManagerServices.java` are indexed and searchable,
while `application-secret.properties`, `secrets.yml`, `client_secret.json` and
`entitymodel-secret.xml` stay skipped.

- **Directory names no longer count.** Before feature 467 any path *containing* `secret` was
  skipped, which hid whole source packages. Now `secret/config.properties` is indexed. If a
  directory holds real secrets under neutral file names, exclude it in the profile
  (`exclude: ["deploy/secret/**"]`).
- **Code files named `*secret*` are indexed and searchable.** That includes files that
  conventionally hold credentials, such as `config/secrets.js` or `secrets.groovy`; `search_source`
  returns their raw lines. Exclude such a file in the profile if it holds credentials.
- **A project-root `.env` is now skipped.** Before feature 467 only a `.env` in a subdirectory was.
- **It cannot be overridden.** It runs first, so a profile `include` cannot re-admit a skipped file.
- **Upgrade.** No plugin version changes. Newly admitted files are absent from an older index, so the
  next run sees them as added files and fully re-extracts (`index.incremental_fallback`); it is never
  a NOOP that leaves them out.

### Root resolution and the name-walk

A file-walking plugin resolves its roots in this order: `pluginSettings.<id>.roots` (when present
and valid), else the matching `sourceRoots` kinds, else the plugin's default roots. When
`sourceRoots` supplies roots, the plugin's defaults are displaced and `<id>.defaults_displaced` is
reported.

Three plugins **union a name-walk** with those roots through the shared `PluginNameWalk` SDK helper:
`freemarker` and `javascript` (feature 466) and `web-xml` (feature 150, moved onto the helper by 477).
Two others walk with their own code and stay that way, because neither fits the helper: `markdown` has
no project-root walk at all (it walks its configured `docsRoots`), and `javadoc` walks the project tree
for *directories* named like its roots and descends into `target/` on purpose, where generated Javadoc
lives. **The rest of this section describes the three helper walks.** Their walk covers the whole project tree. It never descends into a
pruned directory (`PrunedDirectoryNames`: hidden directories, `target/`, `build/`, `node_modules/`,
…) or into a resolved root, whose files the rooted walk already extracts. A file is a candidate only
if all of these hold:

1. its name matches the plugin's file family: `*.ftl` or the active `filePatterns` / `extensions`
   selector for FreeMarker, the JS family under a `webapp` or `static` ancestor directory for
   JavaScript, and the `filePatterns` selector (default `web.xml`) for `web-xml`, with no ancestor rule;
2. it is not test-scoped (`TestScopePredicate`);
3. its real path stays inside the project root (symlinks cannot escape).

The profile selector (`include` / `exclude`, the extraction context's `accepts`) then runs exactly
once per candidate, in sorted path order. Walked artifacts are appended after the rooted ones, except
in `web-xml`, which sorts the rooted and walked files as one list by relative path and de-duplicates a
file that overlapping default roots both contain.

- **One suppression rule.** For all three, the walk is skipped only when the plugin's scope comes
  entirely from a valid `pluginSettings.<id>.roots` (even when every configured root is missing, which
  reports `<id>.no_roots_match`). That setting is their exact-scope control. A malformed value falls back
  to the defaults, and the walk runs.
- **Profile `sourceRoots` do not bound the helper walks.** A `sourceRoots` entry adds roots, but files
  outside them are still walked. To fix a plugin's scope exactly, set `pluginSettings.<id>.roots`.
- **Upgrading `web-xml` to 0.2.0 (477).** The version change forces one full re-extraction. A test-scoped
  `web.xml` outside the resolved roots (for example `src/test/resources/web.xml`), or anything outside a
  configured `pluginSettings.web-xml.roots`, loses its artifacts. Before 477 the walk read these files.
  The plugin declares exactly those artifacts withdrawn (`reboundArtifactIds`), so the shrink guard
  publishes the upgrade without `--force` and still refuses any other loss. This needs the fact cache:
  a workspace whose fact cache is missing has no prior facts to prove the loss, so the shrink guard
  refuses the upgrade until it is re-run with `--force`.
- **`<id>.defaults_displaced` does not mean those files are skipped** for the three helper walks. The
  walk still admits files under the displaced defaults: FreeMarker and `web-xml` anywhere, JavaScript
  under a `webapp`/`static` ancestor.
- **`profile.files_excluded`.** Walked candidates that `include`/`exclude` rejects count toward it.
  On the incremental lane, unchanged walked files that the changed-file selector rejects count too,
  exactly as unchanged rooted files already do. Projects with an `include` allow-list can therefore
  see the count grow. For `web-xml` (477) the count can fall instead: the walk no longer re-offers files
  inside the resolved roots, and it never offers a test-scoped file.
- **Upgrade.** FreeMarker and JavaScript moved to `0.2.0` (466) and `web-xml` moved to `0.2.0` (477). The first run against an older index fully
  re-extracts (`index.incremental_fallback` with `reason=plugin_version_changed`); later runs are
  incremental or NOOP as before.

### How plugins are enabled, disabled, and tuned

There is **no global plugin on/off key**. Enablement = presence on the classpath
(ServiceLoader); the shipped distribution loads all 25. Activation is then:

- **Discovery-gated** — most plugins activate automatically when matching files
  exist and silently produce zero artifacts otherwise.
- **Opt-in via inertness** — `xml-fallback` (`files`), `entrypoint-xml` (`rules`),
  and `annotation-entrypoint` (`annotations`) mint nothing until their
  `pluginSettings.<id>` block is configured.
- **Default-excluded via query gating** — `lexical-join` always mints its
  `lexical.*` links, but they're hidden from traversal/impact until the
  query-time `includeLexical` opt-in.
- **On by default, off by setting** — `java-source`'s `references_type` links
  (490; default on since 492's registered gate) are minted unless
  `pluginSettings.java-source.referencesType` is `off`/`false`, which restores
  the pre-490 index exactly; `on`/`true` or an absent key mint them, and any
  other value reports `java-source.malformed_settings` and is treated as off
  (the conservative, pre-490 index). A malformed `pluginSettings.java-source`
  block as a whole (not a map) reports the same diagnostic and falls back to
  every key's default, so `referencesType` is then on. A plugin whose
  effective index input comes from a built-in default (not a profile key)
  reports it through `RetrievalPlugin.indexInputFingerprint(profile)`, so a
  changed default moves `ProfileInputHash` and forces a full rebuild.

Tune a plugin through the keys it declares in its `configSchema`, namespaced as
`pluginSettings.<pluginId>.<key>`. `PluginConfigValidator` runs on the indexing
path and reports any unknown key as `<id>.unknown_setting` (plugins with no
schema are skipped, so there are no false positives). The framework whitelist
`roots, include, exclude, filePatterns` is always accepted.

**Pseudo-plugin blocks** (not real plugins, but configured the same way):

- `pluginSettings.clustering.enabled` — index-time clustering (boolean).
- `pluginSettings.search.testDerankingFactor` — Lucene tier knob, `[0.0, 1.0]`, default `0.7`.
- `pluginSettings.search.affixPrefixes` / `pluginSettings.search.affixSuffixes` — the generic Java
  OO/layering/role affixes stripped to compute a query's **domain core**, so a search for `Order`
  still reaches `AbstractOrderServiceImpl`. Lists of lowercase strings; defaults are
  `[abstract, base, default, generic, simple]` and
  `[impl, dao, repository, service, controller, manager, provider, factory, bean, entity, dto, vo]`.
  Framework PRODUCT names (Spring/JPA/MyBatis…) are deliberately excluded so the defaults are not
  corpus-tuned. These drive **matching**, not deranking: a shared `service` does not by itself push a
  row down. Measured on the 43 Java tasks of SWE-bench Multilingual, **0 of 121** top-5 results
  matched their query through an affix constituent alone, so affix-based deranking had nothing to
  correct there; a corpus with heavier `*Service`/`*Manager` naming may differ, which is what these
  keys are for.
- `pluginSettings.search.tokenization` — how the three weighted BM25F fields are analyzed. A
  **string**, one of `legacy` or `identifier-aware` (**default**); `true` is a malformed value, not a
  synonym. Under `identifier-aware` a word-delimiter chain splits identifiers on case changes,
  digits and separators **on the index side**, keeping the undivided original beside its parts, and
  the query-time camelCase expander is not used — running both would double-expand.
  **Changing this requires a re-index, and it happens by itself:** the resolved mode is part of the
  persisted indexing-input fingerprint, so the next `index` run takes the full-rebuild branch with
  reason `profile_input_changed`. The mode is also stamped into the index commit metadata and
  compared at open; an index built under the other mode is **refused**, never served. `searchableText`
  and every keyword field stay on stock analysis under both modes, which is what leaves Exact / Probe
  / CONTENT and every structured filter unmoved.
- `pluginSettings.java-parse` — Java parse backend: `bytecodeRoots`,
  `dependencyJars`, `enrichers.asm`, `languageLevel`, `backend`, `symbolSolver`, and
  `redactKeyPatterns` (field values and body literals; see "Java body literals" below).
  **Auto-discovery rule (315): each declared list suppresses auto-discovery for its own lane and no
  other.** A non-empty `bytecodeRoots` suppresses compiled-output *directory* detection; a non-empty
  `dependencyJars` suppresses in-tree *jar* discovery. Neither suppresses the other — before feature
  315 declaring `bytecodeRoots` silently switched off in-tree jar discovery too, so following ER's own
  out-of-tree remedy cost the operator every dependency jar. An absent field and an explicit `[]` are
  indistinguishable and both mean "not declared". When the jar lane runs, one bounded
  `java-parse.dependency_jars_autodetected` INFO reports how many jars were admitted (with a 20-entry
  sample); no diagnostic at all means none were.
  **Parse cache and size keys (347, 379, 484, 486).** The run's parse cache admits units first-fit,
  with no eviction, until a byte budget of
  `floor((maxHeap − occupied heap) × parseCacheHeapShare ÷ retained bytes per source byte)` source
  bytes is resident. The ratio is measured per tree shape: cached trees share one empty list for
  every node's empty child, comment and observer lists (486), which lowers it from 484's 24 to
  `ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED` (18, measured on WFLY and CAMEL). If the JVM refuses that compaction, or
  `-Der.parse.astCompaction=off` is set, trees are left as parsed, the ratio is 24, and the INFO
  record says `astCompaction: off`. Cached trees are read-only: a plugin that needs to change a node
  clones it first. `AstTreeMutationGuardTest` pattern-checks production sources for the write calls
  (setters, adders, node-list writes, re-parenting constructors, `replace`, comment and observer
  changes); a write through a local alias is left to review. Occupied heap is the tenured pools' usage when the run's cache is created, so a
  server already holding bound projects gets a smaller budget; when more than half of the maximum
  heap is occupied, the budget is 0 and nothing is cached. It keeps every admitted unit until
  link extraction ends, unless a full garbage collection happens during the run: then it drops its
  parsed units and admits no more (G1, Parallel and Serial; other collectors have no such signal).
  That release is not an out-of-memory guard: it helps only when the first full collection frees
  enough, and occupancy includes garbage the collector has not reached yet.
  A unit that does not fit is still returned, just not kept. The `java.parse.parse-cache` manifest
  INFO reports the configuration and the budget ceiling (occupancy 0). The four keys:
  - `parseCacheHeapShare` (decimal, `0 < v ≤ 0.9`, default `0.4`). `0` is rejected, not read as
    "cache nothing".
  - `parseCacheMaxEntries` (default `0` = no entry cap). It applies together with the budget; it is
    never an LRU capacity. `1` keeps a single unit. Before 484 the default was `512`, and `0` meant
    a heap-unbounded cache; no setting restores that.
  - `parseUncacheMinBytes` (default `65536`). Files at or above it are parsed without comment
    attribution, and `0` attributes comments everywhere. **The name is historical:** since 484 it
    has no effect on caching, so there is no wipe and no exclusion.
  - `parseMaxFileBytes` (default `524288`, `0` = never refuse). It must stay strictly above
    `parseUncacheMinBytes` when positive; otherwise both keys fall back to their defaults with a
    WARN.

  Any malformed value gives the `java-parse` malformed-settings WARN and falls back to the key's
  default.

**Redaction is per-plugin, not global** — `properties.redactKeyPatterns`
(default `password, passwd, secret, token, api[._-]?key, credential`) and
`xml-fallback.redactKeyPatterns` (cannot be disabled).

**Java type names (519).** A Java type's `qualifiedName`, and every id built from it, is its package
followed by every type that lexically encloses it, through method and constructor bodies, initializers,
lambdas, anonymous class bodies and enum-constant bodies: a class declared in `Journal.post()` of
`com.acme` is `com.acme.Journal.Draft`, and its method is `java.method:com.acme.Journal.Draft#total()`.
Before 519 the name stopped at the first body (`com.acme.Draft`), which no source spelling reaches and
which could share an id with a top-level `com.acme.Draft`. Such types carry `localType: true`; type
resolution sees one only from its owner's body, never through the package or an import.

**Java body literals (470).** `java.method`, `java.constructor` and type artifacts carry
`bodyStringLiterals`: the string literals and text blocks of the member body (for a type, of its
initializer blocks), in source order, each value once. It is search text only (BM25 over
`searchableText`); it feeds no link, no CONTENT-phase field and no lexical join. A literal is dropped
when it is blank, holds no letter or digit, or already sits in feature 287's
`distinctiveStringLiterals`. Caps: 1,024 characters per literal, 4,096 per member (then
`bodyStringLiteralsTruncated: true`; the key is absent otherwise). Nested and local types are walked
as their own artifacts; lambdas and anonymous class bodies belong to the enclosing member.
`java.field` `value` is capped at 16,384 characters (was 2,000) and carries `valueTruncated: true`
only when cut. Both use `pluginSettings.java-parse.redactKeyPatterns` (same default as
`properties`): a body literal is withheld when it sits inside the initializer of a matching variable,
the value of an assignment to a matching name, any argument of a call or construction whose method or
type name matches, or the argument right after a matching string-literal key
(`put("db.password", value)`), what a method whose name matches returns (`getPassword()`), and any
operand of a call or `==`/`!=` whose receiver or another operand is a matching variable, field or
getter (`password.equals("x")`). A value withheld once is withheld at every other occurrence in the
same member, but not in other members of the file: a constant redacted as a field value is still
searchable where another method passes it as a plain argument. Only key names are matched, never values, so a credential under an
unmatched name such as `Authorization` is not caught by the default set — add a pattern for it.
Also not covered: key/value pairs in array initializers; assertion and stub chains, where the
credential sits inside an earlier call of the chain (`assertThat(u.getPassword()).isEqualTo("x")`,
`when(r.getToken()).thenReturn("x")`, `doReturn("x").when(s).getPassword()`); a cast or transformed
receiver (`((String) password).equals("x")`, `password.trim().equals("x")`); `switch` case labels;
a `java.field` `value` is redacted by the
field's own name only (`Map.of("db.password", "x")` keeps `"x"`); and feature 287's
`distinctiveStringLiterals` is never redacted. Patterns match anywhere in a name, so `token` also
withholds literals passed alongside `tokenizer` or `nextToken()`: the rule errs toward hiding.

### Examples

Minimal — a standard Maven project auto-discovers from `<modules>`,

```yaml
# retrieval-profile.yml — opt into index-time clustering (default OFF)
pluginSettings:
  clustering:
    enabled: true
```

Composed — roots, globs, manual link, and per-plugin config (keys verbatim from
repo fixtures):

```yaml
sourceRoots:
  java.source: [src/main/java]
  java.test:   [src/test/java]
include:
  - src/main/java/**/*.java
exclude:
  - target/**
manualLinks:
  - from: java.class:com.example.Foo
    to: db.table:FOO
    type: reads
    rationale: reflective access not statically visible
pluginSettings:
  clustering:
    enabled: true
  search:
    testDerankingFactor: 0.7
    tokenization: identifier-aware   # the DEFAULT; or: legacy (re-index required; it self-heals)
    affixSuffixes: [impl, dao, service, controller, manager, factory]   # domain-core stripping
    affixPrefixes: [abstract, base, default, generic, simple]
  sql-schema:
    roots: ["db"]
    extensions: [".sql", ".ddl"]
  xml-fallback:
    files: ["config/**/*.xml"]   # opt-in: without this, xml-fallback mints nothing
```

Safety: profiles preserve root-origin metadata; XML/XML-like plugins use safe
DOCTYPE handling (external entity/network DTD resolution off unless a profile
opts into a local, reviewed source); plugins never read outside configured roots.

---

## 10. Rules Checklist

For any plugin change, reviewers verify:

- [ ] Core modules still don't depend on plugin modules.
- [ ] All plugin-defined kinds/link types are **namespaced strings**.
- [ ] Every emitted artifact and link carries **evidence + confidence**.
- [ ] Emitted link types are a subset of the descriptor's `linkTypes`.
- [ ] Graph-impact behavior is covered by **fixture tests** over `samples/`.
- [ ] Tests use exact/behavior-focused assertions and meet the **2:1** budget.
- [ ] Optional-plugin absence degrades gracefully (still emits own artifacts).
- [ ] XML parsing uses safe DOCTYPE/entity handling; no reads outside roots.
- [ ] The plugin is registered via `META-INF/services` and added to the reactor + distribution.

---

*See also: [`ARCHITECTURE.md`](ARCHITECTURE.md) (module map, pipelines),
(evidence precision), and
(surface contracts).*
