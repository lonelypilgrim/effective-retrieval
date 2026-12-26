# Effective Retrieval — Plugin System

Use this guide to build a plugin, connect its facts to other plugins, or configure
the 25 shipped providers. [ARCHITECTURE.md](ARCHITECTURE.md) explains the runtime;
[README.md](README.md) covers build and startup.

## AI Quick Card

| Field | Contract |
|---|---|
| Purpose | Technology-owned extraction of artifacts, relationships and evidence |
| Discovery | JVM `ServiceLoader<RetrievalPlugin>`; **25** shipped providers |
| API | `retrieval-core-api`; Java-aware plugins may also use `retrieval-java-parse` |
| Entry point | `io.effective.retrieval.core.api.plugin.RetrievalPlugin` |
| Required method | `descriptor()`; extraction and other hooks have defaults |
| Configuration | Project-root `retrieval-profile.yml`, usually `pluginSettings.<pluginId>` |
| Integration | Public artifact IDs, `ArtifactLookup` and declared kinds/link types |
| Execution | Trusted in-process code; SDK admission checks are not a process sandbox |

Plugin discovery and the agent tool list are independent. Installing a
provider does not add its own MCP endpoint. See [agent lookup](README.md#agent-lookup)
for the platform-dependent default operations and optional behavior search.

## Table of Contents

1. [Design & Boundaries](#1-design--boundaries)
2. [The RetrievalPlugin SPI](#2-the-retrievalplugin-spi)
3. [The PluginDescriptor](#3-the-plugindescriptor)
4. [Extraction Contracts](#4-extraction-contracts)
5. [Plugin Lifecycle](#5-plugin-lifecycle)
6. [Authoring a Plugin](#6-authoring-a-plugin)
7. [Integrating with Other Plugins](#7-integrating-with-other-plugins)
8. [Plugin Catalog](#8-plugin-catalog)
9. [Per-Project Configuration](#9-per-project-configuration)
   - [Inspect settings](#inspect-available-settings)
   - [Roots and discovery](#root-resolution-and-the-name-walk)
   - [File selection](#file-selection-and-secret-skip)
   - [Activation](#how-plugins-are-enabled-disabled-and-tuned)
   - [Plugin settings](#plugin-settings-reference)
   - [Java parsing and search](#java-parsing-and-search-settings)
   - [Examples](#examples)
   - [Troubleshooting](#apply-and-diagnose-changes)
10. [Rules Checklist](#10-rules-checklist)

## 1. Design & Boundaries

A plugin owns a technology's parsing, conventions, artifacts, relationships and
diagnostics. Core owns storage, indexing orchestration, registries and retrieval.

- Depend on public core APIs, a format parser as needed, and the shared Java parse
  seam when applicable. Do not depend on core-runtime, Lucene/graph stores or
  another framework plugin's implementation.
- Declare required dependencies only when the plugin cannot operate without them.
  Optional integrations must preserve useful standalone output.
- Integrate through public IDs, kinds, link types and lookup interfaces. Keep
  framework decisions out of core switches and registries.
- Preserve source evidence and honest confidence. Parsing a configuration file
  does not make a name-based resolution exact.
- Honor file admission before reading or emitting facts. Bound parsing and
  diagnostic output; XML parsers must disable external entity/network DTD access.

Kinds and relationship types are extensible string contracts. New names should
avoid collisions; existing shared types such as `calls`, `reads` and `writes`
are intentional public vocabulary. The engineering rules are in the
plugin SDK rider.

## 2. The RetrievalPlugin SPI

The [current interface](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/plugin/RetrievalPlugin.java)
is authoritative. Only `descriptor()` is required:

| Hook | When to implement it |
|---|---|
| `descriptor()` | Identity, produced contracts and integration/configuration metadata |
| `artifactExtractors()` | Parse files into `Artifact` nodes |
| `linkExtractors()` | Resolve typed relationships between artifacts |
| `embedding()` | Optional pure projection of one owned artifact and its checked source range into bounded encoder input |
| `roleClassifiers()` | Assign plugin-owned architectural roles with provenance |
| `summarize(artifact)` | Deterministic summary from structured fields; no network, LLM or extra I/O; preserve a safe fallback |
| `entrypointKinds()` | Declare entrypoint kinds and handler-resolution chains |
| `structuralPlausibilityRules()` | Declare coverage expectations between your kinds and link families |
| `versionConflictPlan()` | Supply data for generic framework-version conflict handling |
| `indexInputFingerprint(profile)` | Fingerprint an effective built-in default not already represented by profile inputs |
| `reboundArtifactIds(artifacts, priorIds)` | Declare derived identities invalidated by changed bindings |
| `reboundArtifactIds(artifacts, RebindingContext)` | Use exact prior facts while retaining the same rebind/shrink protocol |
| `resolutionKeyDeriver()` | Map artifacts to resolution keys for safe bounded re-link |
| `crossFileAggregateKinds()` | Declare owned kinds assembled from file-local contributions |

### Embedding input

Provide an `EmbeddingProjection` with a declared kind and a revision. Change
the revision when the input recipe changes. A duplicate owner is an error.
Java methods keep the relative path, owner, method label and selected lines.
Overloads retain separate full IDs. For the optional Java method cache, the
compact projection supplies a relative path and a qualified signature. Keep
both representations deterministic. The host measures full input and may
choose the compact alternative above an operator threshold. A change to
either recipe requires a new revision. Only Java methods participate in
the persistent behavior cache. JAX-RS emits verbs, URL patterns and the
handler name. Reject inherited or malformed evidence. Never append arbitrary
metadata, load models, read other sources or do I/O in a projection. The host
checks file hashes, producer, claims and physical ranges, counts exclusions
and owns model selection, grants, transport and limits.

### StatementProvider

An optional provider can claim an exact artifact ID and locate one likely
invocation in the supplied checked source. The Java source plugin identifies
a unique overload and its stored start, then checks invocation expressions
and enclosing controls with JavaParser. Return candidate coordinates,
withheld for a parsed method with no safe choice, or unsupported for
refusal. Multiple owners suppress the result. Keep suggestions pure and
bounded. No project reads, model calls or execution claims belong here.
The runtime reconstructs the snippet and preserves the original open.

### LinkTypeSemanticContribution

A separate [ServiceLoader SPI](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/plugin/LinkTypeSemanticContribution.java)
describes how generic consumers use your relationships. Register its provider in
`META-INF/services/io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution`.

| Method | Meaning |
|---|---|
| `pluginId()` | Owning plugin; also used for deterministic conflict handling |
| `linkTypeTiers()` | Owned types mapped to core semantic tiers |
| `ownedArtifactKinds()` | Kinds included in clustering projections |
| `packetExpansions()` | Explicit default context-packet following rules: type, intent, direction and weight |
| `appendixFollows()` | Additional reverse follows when search `graphExpand` is enabled |
| `servedLinkFields()` | Owned link fields that graph responses may expose, in declared order |

Core tiers are `STRUCTURAL_STRONG`, `CROSS_STACK`, `DATA_ACCESS`,
`STRUCTURAL_MEDIUM`, `TEST`, `CONFIG` and `WEAK`. Declaring a tier does not itself
make every graph operation follow that type. Semantic-group expansion, packet
expansion and appendix following are distinct controls.

Only owned link types are accepted. Invalid/unowned declarations produce coded
diagnostics; conflicting declarations use deterministic resolution. Reserved
facet keys cannot be redeclared as arbitrary served fields. Check `link-census`
and the relevant query response to confirm a new relationship is consumed.

### Checking a declaration against source

An existing retrieval plugin can implement `DeclarationAnchorProvider`.
The runtime supplies a stored artifact ID, checked source text and the
one-based start from primary declaration or range evidence. Return the
one-based identifier line only after matching that exact declaration.
Return zero when unsupported, ambiguous or inconsistent. Multiple positive
providers invalidate the anchor. The Java source plugin uses the same
owner and parameter conventions as extraction and parses the supplied text
locally. It can identify a method name after leading annotations. No new
provider is installed and ordinary indexed artifacts are unchanged.

### Checking a direct Java invocation

The optional `ServiceSyntax` interface in core-api lets the Java source
plugin check simple parameter types, unshadowed field receivers and direct
class annotations on the selected declaration. The Spring plugin supplies
the `Wiring` allowlist for Profile, Primary, Qualifier and
ConditionalOnProperty. JPA implements `Tables` for explicit simple unquoted
table names on an entity class. The trace also needs the Spring Data JPA
repository binding. These capabilities operate on checked strings or
typed graph records. They never load project classes or evaluate annotation
arguments. Open coverage includes unsupported signatures and ambiguous
types. Test scope is excluded.

The optional `TestIdentityProvider` capability lives in `tests-junit`.
For navigation the runtime requires a single provider and an exact
directed `same_method_as` link confirmed in the source cache. The provider
checks producer, owner, method identity, test scope and the JUnit range
against the Java declaration name line and end. This also supports a
unique method with parameters. Require the selected Java declaration to
carry a fully qualified or explicitly imported JUnit 4 or Jupiter Test
annotation. A wildcard import alone supplies no proof.
The MCP test classpath includes this plugin for the same integration
used by the distribution. File-only navigation works independently.

The installed `java-source` plugin implements `InvocationProvider`. The
runtime requests a short-lived provider per caller query. It can reuse the
last parsed compilation unit during that read. Only indexed Java methods
with matching declaration identities and source ranges qualify. The
provider checks edge direction, target resolution, invocation form,
candidate identity, confidence and evidence locality. It returns the
evidence index and the exact method-name token location. A same-line
collision requires a one-to-one match to distinct simple receiver calls
under the exact-member rule. Method references, heuristic chains and
indistinguishable occurrences stay outside the verified set. No new
extraction facts or plugin configuration are required.

## 3. The PluginDescriptor

[PluginDescriptor](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/PluginDescriptor.java)
is a record with convenience constructors for smaller declarations:

| Fields | Responsibility |
|---|---|
| `id`, `version` | Stable producer identity and extraction implementation version |
| `required`, `optional` | Plugin/capability dependencies |
| `artifactKinds`, `linkTypes`, `diagnostics` | Public vocabulary produced by the plugin |
| `integrations` | Declared cross-plugin integration metadata |
| `tools`, `documentation`, `surfaces`, `workflows`, `playbooks` | Descriptions for tooling and documentation; metadata alone does not register a handler |
| `capabilities` | Generic runtime opt-ins, including incremental safety tokens |
| `configSchema` | Advertised keys, value types, defaults and descriptions |
| `edgeTypeDeclarations` | Optional relationship metadata; bare declarations derive from `linkTypes` when omitted |
| `structuralAttributes` | Plugin-owned attributes exposed to structural search |

Keep emitted kinds/types and their declarations synchronized. Bump the plugin
version when extraction output or identity behavior changes so cached facts are
not silently reused under an old implementation.

## 4. Extraction Contracts

### ArtifactExtractor (nodes)

```java
List<Artifact> extract(Path projectRoot, ExtractionContext context);
```

Use `context.accepts(projectRoot, file)` before reading/emitting a walked file.
This checks real-path containment as well as installed project/plugin selectors.
The relative-string overload alone does not perform the real-path check.

Artifacts require a deterministic kind-prefixed ID, producer, nonblank summary,
generation token and nonempty evidence. Store project-relative source paths and
1-based inclusive lines when known. Declare `FILE_LEVEL` when only the file is
known; do not manufacture a declaration range. Preserve stable ordering.

For Java ASTs, use the shared parse service/state; cached ASTs are read-only.
Use the SDK's safe XML utilities. `XmlStaxStackParser`/`XmlStartTagLines` locate the
opening `<` line of a multiline start tag; StAX's current location can point past
its closing `>`. Keep identity rules separate from location improvements.

### Cross-file aggregate records

A kind in `crossFileAggregateKinds()` is emitted once per `(artifact ID, source
file)` contribution. Evidence belongs to that file; all other components must
agree for the identity. Core assembles contributions through `AggregateEvidence`
with deterministic ordering and caps. Do not pre-merge evidence across files
before it enters the per-file cache. Declare only kinds the plugin produces.
`java-source` uses this for `external.java.type`.

### LinkExtractor (edges)

```java
List<Link> extract(LinkContext context);
```

`LinkContext` extends `ExtractionContext` and supplies the artifact set and scope.
Resolve targets through `ArtifactLookup` and public contracts. A link requires
source/target IDs, declared type, confidence, reason, producer and evidence.
Ambiguous/unresolved bindings must not be promoted to exact links.

For a dependency read used to compute another file's facts, call
`acceptsProjectInput(projectRoot, file)`. It enforces project admission, secret-skip
and path safety while intentionally ignoring the current changed-file/plugin
emission selector. Record the true project-input dependency; do not label such
analysis file-local merely because its emitted artifact has one source path.
Call `context.recordProjectInputDependence()` when a computed fact depends on
another admitted project input, and declare the applicable capability below.

### Incremental safety

| Opt-in | Obligation |
|---|---|
| `IncrementalCapabilities.PER_FILE_SAFE` | Every extractor honors admission and emits only file-local facts |
| `IncrementalCapabilities.PROJECT_INPUTS` | Declare cross-file project-input analysis that must be recomputed on indexing attempts |
| `IncrementalCapabilities.BOUNDED_RELINK_SAFE` | Plugin supports resolution-aware link closure; each eligible extractor must still opt in |
| `LinkExtractor.boundedRelinkSafe(context)` | True only for a source-file-local emitter whose active resolution mode is covered |
| `LinkExtractor.boundedOwnedLinkTypes(context)` | Complete explicit owned type set; empty means fall back to unrestricted re-link |
| `LinkContext.recordResolutionKeys(file, keys)` | Record every consulted resolution key, including misses, for the next closure |

Leave opt-ins absent until fixtures prove incremental/full fact equivalence,
including deletion, unchanged files and failed extraction. Re-link is per
extractor: bounding a re-parsing emitter must not restrict artifact-driven emitters.

### Skip diagnostics become receipts

Emit a diagnostic with the plugin producer, source path and an actionable reason
when processing skips a file. Supported `details.skipReason` values or the
recognized diagnostic suffixes classify skips into `too_large`, `parse_failed`,
`unreadable` or `other`; see
[SkipReceiptRules](retrieval-core-api/src/main/java/io/effective/retrieval/core/api/plugin/skip/SkipReceiptRules.java).
Core observes diagnostics before sampling, so a sampled display is not the skip
population. Receipt attribution can be unknown/unavailable; zero artifacts is
not enough to infer that a file was successfully processed.

A producer with an exhaustive set of simple, case-sensitive input extensions
can override `RetrievalPlugin.receiptInputSuffixes()`. Include every supported
root, configuration and auxiliary file type. Leave the default empty if unsure.
For example, the annotation entrypoint, JAX-RS and JUnit extractors require
`.java`. This rules out a text file. A Java filename alone still yields
`MATCH_UNKNOWN` when no evidence establishes processing.

The generation stores these exclusions only for unresolved domains. Recorded
production, skips, domain matches and resolved profile patterns take precedence.
This hook grants no extraction reuse and contributes no coverage counts.
Old snapshots retain their original answers until reindexed.

## 5. Plugin Lifecycle

1. Discover providers and validate descriptors/dependencies.
2. Register contracts and prepare project settings, selectors and parse state.
3. Run artifact extraction, then linking/role/aggregation phases.
4. Evaluate diagnostics, coverage and publication guards; publish or refuse a generation.

Plugins are trusted code in the host JVM. SDK selectors constrain cooperating
extractors; they do not prevent arbitrary filesystem/network calls by a plugin.
There is no process-level failure or resource sandbox.

Do not assume failed extraction rolls back every previously returned fact. The
coordinator can publish surviving facts from an incomplete first extraction as a
degraded generation, or refuse replacement and keep a prior generation serving.
Inspect plugin outcomes, generation health and diagnostics. Required dependency
and metadata conflicts can prevent startup; optional absence must remain useful.

## 6. Authoring a Plugin

### Minimal working example

This plugin indexes the identity of one `example.txt` file, with honest file-level
evidence. It deliberately performs no content parsing or incremental opt-in.
Use it as wiring, then add your format's bounded parser and link extraction.

Place it at
`retrieval-plugin-example-text/src/main/java/org/example/retrieval/ExampleTextPlugin.java`:

```java
package org.example.retrieval;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class ExampleTextPlugin implements RetrievalPlugin {
    private static final String ID = "example-text";

    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(ID, "0.1.0", List.of(), List.of(),
                List.of("example.document"), List.of(), List.of(),
                List.of(), List.of(), List.of());
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(this::extract);
    }

    private List<Artifact> extract(Path root, ExtractionContext context) {
        Path file = root.resolve("example.txt");
        if (!Files.isRegularFile(file) || !context.accepts(root, file)) {
            return List.of();
        }
        Evidence evidence = new Evidence(ID, "example.txt", null, null, null,
                "File exists in the admitted project scope", Confidence.EXACT,
                EvidencePrecision.FILE_LEVEL);
        return List.of(new Artifact("example.document:example.txt", "example.document",
                "root", "example.txt", "example.txt", "Example text file", "",
                "example.txt", Map.of("extension", "txt"), ID, "artifacts-1",
                List.of(evidence)));
    }
}
```

### Wire it into the build

1. Create `retrieval-plugin-example-text/pom.xml`, inheriting
   `io.effective.retrieval:effective-retrieval-parent:0.1.0-SNAPSHOT` and depending
   on `io.effective.retrieval:retrieval-core-api`. An
   [existing plugin POM](retrieval-plugin-properties/pom.xml) is a small template.
2. Add the module to the root reactor and a dependency in
   [retrieval-distribution/pom.xml](retrieval-distribution/pom.xml).
3. Add the provider file
   `src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin`
   containing `org.example.retrieval.ExampleTextPlugin` on its own line.
4. For new settings, advertise `PluginConfigKey` entries in `configSchema` and
   read them inside the plugin/SDK, keeping defaults and malformed-value behavior explicit.
5. Add precise extraction, link and graph-fixture tests. Cover missing/malformed
   files, exclusions, unsafe paths, optional dependencies, evidence and confidence.
   Add incremental/full and deletion fixtures before declaring incremental safety.
6. Run `./mvnw -pl retrieval-plugin-example-text -am test`, then
   `./mvnw clean verify` to exercise distribution discovery, shared contracts and
   coverage. Update inventories, root docs and applicable quality-gate wiring.

Changed IDs, schema fields, link semantics and confidence need explicit fixture
or golden coverage. The engineering budget is 2:1 executable-test-to-production
Java LOC, with justified plan exceptions; test behavior, not only parser construction.

## 7. Integrating with Other Plugins

Declare required/optional dependencies and integration metadata, then resolve
public artifacts through `ArtifactLookup`. A plugin may emit its own useful
artifacts when an optional target producer is absent, while omitting unresolved
links. Do not create a fake exact target merely to complete a desired path.

Entrypoint declarations supply handler-resolution chains for `trace_boundary_flow`.
Semantic contributions opt owned relationships into selected generic consumers.
For example, framework entrypoints can connect to Java handlers, persistence
mappings and shared table identities without those producers importing each other.

### Shared vocabulary (cross-plugin convergence)

- **`db.table` has six declaring producers:** `sql-schema`, `jpa-hibernate`,
  `mybatis`, `ofbiz-entity`, `properties` and `liquibase`.
- **`reads` / `writes`** are shared by `mybatis`, `ofbiz-entity`, `properties`
  and `entrypoint-xml`; producers must agree on target identity/semantics.
- **`test.junit.method` / `tests`** are shared by `tests-junit` and `ofbiz-testdef`.
- **`migration.risk` / `has_risk`** are shared by `java-source`, `spring-security`,
  `struts-xml` and `properties`.
- **`SearchLiteralFields`** reserves `bodyStringLiterals`,
  `distinctiveStringLiterals`, `annotationValues` and `value` for literal-content
  support. These fields must contain actual source literals, not identity metadata.
- **`LinkFacetFields`** reserves `defaultWalk` and `sites`. Default-excluded
  links can be admitted by explicit scopes/widening controls; leaf behavior and
  served `linkSites`/`linkFields` depend on the consumer contract.

Identity convergence is exact-ID based. Similar names alone do not merge nodes.

## 8. Plugin Catalog

<!-- CATALOG:BEGIN -->
**25 plugins** ship in the shaded distribution. The module for each ID is
`retrieval-plugin-<id>`. All are discovered; matching inputs/settings determine
what they produce. Specialized providers own framework/format semantics;
generic providers use shared format or configured rules.

### Specialized plugins (deep framework/format semantics) — 19

| Plugin id | Purpose | Artifact kinds | Link types |
|---|---|---|---|
| `freemarker` | Template identity and render/script relationships | `ftl.template` | `template.referenced_by` `template.loads_js` |
| `java-source` | Java types/members, calls, inheritance, type references and external types | `java.class` `java.interface` `java.enum` `java.record` `java.annotation` `java.method` `java.constructor` `java.field` `java.enum_constant` `java.record_component` `java.annotation_member` `migration.risk` `external.java.type` | `calls` `declares` `has_risk` `extends` `implements` `overrides` `exits_repository` `references_type` |
| `javadoc` | Generated Javadoc HTML and code references | `javadoc.class` `javadoc.method` | `documents` `javadoc.references` |
| `javascript` | JavaScript files, imports and endpoint references | `js.file` | `js.calls_endpoint` `js.imports` |
| `jaxrs` | JAX-RS routes and application mounts | `jaxrs.endpoint` `jaxrs.application` | `jaxrs.endpoint.handled_by` `jaxrs.endpoint.mounted_under` |
| `jpa-hibernate` | JPA/Hibernate mappings and tables | `jpa.entity` `db.table` | `maps_to` `references_entity` |
| `liquibase` | Changelog changesets and created tables | `db.table` `liquibase.changeset` | `changeset.creates_table` |
| `maven` | Maven modules, parents, aggregation and dependencies | `build.maven.module` | `declares_dependency` `parent_of` `aggregates` |
| `mybatis` | XML/annotation mappers and SQL table access | `mybatis.statement` `mybatis.mapper` `db.table` | `reads` `writes` `class.implements_statement` |
| `ofbiz-entity` | OFBiz entities/views and table access | `db.table` | `reads` `writes` |
| `ofbiz-testdef` | OFBiz test suites and test links | `test.suite.junit` `test.junit.method` | `tests` |
| `scheduling` | Spring schedules and Quartz jobs | `scheduling.scheduled_method` `scheduling.quartz_job` | `scheduling.runs` |
| `spring-beans` | Spring beans, MVC endpoints and HTTP client joins | `spring.bean` `spring.endpoint` | `configured_as` `injects` `spring.endpoint.handled_by` `spring.http.invokes` `feign.http.invokes` |
| `spring-data-jpa` | Repository/entity associations | `springdata.repository` | `repository_for_entity` `queries_entity` |
| `spring-security` | XML security rules and migration risks | `security.rule` `migration.risk` | `security.protects` `has_risk` |
| `sql-schema` | SQL tables and schema-changing scripts | `db.table` `sql.script` | `table.read_by` `table.written_by` `script.creates_table` `script.references_table` |
| `struts-xml` | Struts actions, backing beans and rendered templates | `struts.action` `migration.risk` | `bean.backs_action` `renders_template` `has_risk` |
| `tests-junit` | JUnit tests and production-code associations | `test.junit.method` | `tests` `same_method_as` |
| `web-xml` | Servlet/filter/listener declarations and routes | `web.servlet` `web.filter` `web.listener` `web.mapping` | `web.routes_to` `web.handled_by` |

### Generic & framework-agnostic plugins (format/heuristic/config-driven) — 6

| Plugin id | Purpose | Artifact kinds | Link types |
|---|---|---|---|
| `annotation-entrypoint` | Configured trigger annotations | `entrypoint.annotated` | `entrypoint.annotated.handled_by` |
| `entrypoint-xml` | Configured XML entrypoint/service rules | `entrypoint.profile` `entrypoint.profile.service` `entrypoint.profile.service_route` | `entrypoint.profile.handled_by` `entrypoint.profile.service.handled_by` `entrypoint.profile.service_route.invokes_service` `writes` `entrypoint.profile.handler_bean` |
| `lexical-join` | Name-based relationships across existing artifacts | — | `lexical.resolves_config_key` `lexical.binds_class` |
| `markdown` | Markdown documents, sections, links and trust metadata | `doc.file` `doc.section` | `doc.contains` `doc.references` `doc.superseded_by` `doc.supersedes` |
| `properties` | Property entries, configuration targets, SQL-shaped values and risks | `config.property` `migration.risk` `db.table` | `configures` `has_risk` `reads` `writes` |
| `xml-fallback` | Configured generic XML elements | `xml.element` | — |

<!-- CATALOG:END -->

**Spring MVC handler signatures.** Reindex after upgrading `spring-beans` to
0.1.3. If same-name Java methods exist, a signed endpoint requires a unique
matching qualified signature and source file. A mismatch emits
`spring.endpoint_unresolved`. Legacy name-only endpoints retain the overload
warning and deterministic selection. With no indexed methods, a controller
class can still provide an inferred fallback.

**Native Feign request lines (`feign.http.invokes`).** Spring's plugin joins an
interface method with literal `@RequestLine("VERB /path")` to endpoints exposing
`urlPatterns`, including `jaxrs.endpoint` and `spring.endpoint`. It strips query
strings, normalizes slashes and replaces template variables with `{}`. Verbs
match `httpMethods` plus `derivedHttpMethods`; an empty method set accepts any
verb. Links are `INFERRED`; multiple matches add `feign.http.invokes_ambiguous`.
Non-literal annotation values add `feign.request_line_not_literal` and no link.
This establishes a route match, not a base URL/host/authentication match. There
is no constant folding, and literal path segments do not match template segments.
The spring-beans producer must be active. `spring.http.invokes` is a separate,
character-for-character path contract without this verb/template normalization.

### Dependency edges between plugins

Required dependencies are descriptor contracts, not merely shared vocabulary.
For example, `spring-beans`, `jpa-hibernate` and `tests-junit` require
`java-source`. JAX-RS can emit endpoints without Java-source, omitting handler
links when their Java targets are unavailable. Check the provider's descriptor
when choosing an optional integration; a shared `db.table` kind is not itself a
required-plugin dependency.

## 9. Per-Project Configuration

### Profile shape

Create `retrieval-profile.yml` at the root of the project being indexed.
[ProjectProfileLoader](retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/profile/ProjectProfileLoader.java)
reads these top-level keys:

| Key | Shape | Purpose |
|---|---|---|
| `sourceRoots` | Map of known root kind to relative path lists | Shared source/resource roots |
| `include` | List of project-relative Ant globs | Optional project-wide allow-list |
| `exclude` | List of project-relative Ant globs | Project-wide exclusions; exclude wins |
| `pluginSettings` | Map of namespaces to settings | Plugin-specific settings plus shared `search`, `clustering`, `java-parse` blocks |
| `manualLinks` | List of `{from, to, type, rationale}` | Explicit operator links with `MANUAL` confidence |

The profile's internal `id`/derived hash and Java record field names are not
extra YAML configuration keys. Missing configuration uses defaults. Malformed
YAML/shapes/unsafe entries produce diagnostics and can fall back to defaults or
drop entries; a job continuing does not prove that every setting was accepted.

### Inspect available settings

```bash
./index.sh /absolute/path/to/project plugins config-schema mybatis --format json
./index.sh /absolute/path/to/project plugins root-scope mybatis --format json
```

The CLI exposes descriptor-advertised schemas and root-scope metadata. The
advanced MCP `get_plugin_info` surface also exposes plugin information. Some
providers have an empty advertised schema even though SDK/specialized settings
exist; use the provider's source and diagnostics for those cases.

Unknown keys in a plugin with a schema produce `<id>.unknown_setting`. Common
framework keys `roots`, `include`, `exclude`, `filePatterns` are accepted by the
validator; actual effect requires the plugin's extraction path to consume them.
A namespace or flag that happens to validate is not a global activation control.

### Root resolution and the name-walk

For plugins using `PluginRootResolver`, precedence is:

1. Valid `pluginSettings.<id>.roots` override.
2. Matching named `sourceRoots` kinds.
3. Plugin defaults and applicable layout discovery.

Known kinds are `java.source`, `java.test`, `resource.main`, `resource.test`,
`web.resource`, `sql.source`, `jsp.source`, `ftl.source` and `generated.source`.
Use relative paths; absolute/`..` escapes and symlink escapes are refused or
reported. Valid configured roots that do not exist do not silently regain the
default roots; malformed roots can fall back. Inspect `<id>.no_roots_match`,
`<id>.malformed_settings`, `<id>.defaults_displaced` and root-origin metadata.

FreeMarker, JavaScript and web-xml also use `PluginNameWalk` to find eligible
files outside resolved roots. A `sourceRoots` declaration alone does not bound
that walk. A valid per-plugin `roots` override suppresses it, even when those
roots are missing. The walk prunes hidden/build/dependency directories, rejects
unsafe paths and test-scoped candidates, and applies project/plugin selectors.
JavaScript's additional walk is limited to `webapp`/`static` ancestry.

Markdown uses its own `docsRoots` (files or directories); Javadoc searches for
Javadoc directories, including generated output. Do not apply one plugin's root
semantics to another merely because both accept a `roots`-shaped setting.

<a id="secret-skip"></a>

### File selection and secret-skip

Global include/exclude patterns match **project-relative paths**, without a
leading slash. Plugin include/exclude further narrows admitted inputs; it cannot
restore a globally excluded file. `filePatterns` matches **file names**, not
paths, and still respects content/format recognition. Java-source and properties
keep their supported extension families locked.

Default build/hidden-directory exclusions apply when no user include/exclude
patterns are configured. If you supply those patterns, explicitly retain the
exclusions you need. Discovery helpers can additionally prune directories.

Always-on secret-skip rejects `.key`, `.pem`, `.env`/`.env.*` and non-code files
whose **file name** contains `secret`. A directory named `secrets` alone does not
exclude all descendants; recognized code extensions are exempt from the
name-containing-secret rule. This is a file-admission rule, not general content
redaction or a guarantee that all credentials are detected.

### How plugins are enabled, disabled, and tuned

There is **no global plugin on/off key**, and no universal
`pluginSettings.<id>.enabled`. Classpath presence determines discovery. Ordinary
providers produce facts when their input families are present.

| Provider/control | Activation or default |
|---|---|
| `annotation-entrypoint` | Inert until `annotations` is configured |
| `entrypoint-xml` | Inert until `rules` is configured |
| `xml-fallback` | Inert until `files` globs are configured |
| `lexical-join` | Emits lexical links; ordinary graph walks exclude them unless their widening controls admit them |
| `java-source.referencesType` | Type-reference links default on; `false`/`off` disables this relationship family |
| `clustering.enabled` | Shared index-time clustering defaults false |

To narrow extraction, use the file/root controls supported by the provider.
Removing a provider from a custom distribution also requires checking dependent
plugins. `roots: []` is not a universal disable switch.

### Plugin settings reference

Settings below are under `pluginSettings.<id>`. Use `config-schema` for advertised
types/defaults; root and file selection behavior is described above.

| Plugin(s) | Relevant settings |
|---|---|
| `java-source` | `referencesType`; Java file family is fixed |
| `spring-beans`, `jaxrs` | No plugin-specific schema advertised; input admission and integration availability still matter |
| `mybatis` | `filePatterns`, `databaseId`, finite nonsecret `identifierValues` for symbolic SQL identifiers |
| `jpa-hibernate`, `spring-data-jpa`, `spring-security` | `filePatterns` and supported root/selection controls |
| `sql-schema` | `roots`, `extensions` (no advertised schema at present) |
| `liquibase` | `filePatterns`, `changelogs`, `searchPath` |
| `ofbiz-entity` | `filePatterns`; `ofbiz-testdef` has no plugin-specific schema advertised |
| `tests-junit` | Test-root discovery and shared source roots; no plugin-specific schema advertised |
| `freemarker` | `filePatterns`, `extensions`, `scriptSrcInterpolationPrefixes` |
| `javascript` | `filePatterns`, `extensions`, `maxFileSizeBytes` |
| `struts-xml` | `filePatterns`, `resolveByActionPath`, `actionPathPatterns` |
| `web-xml`, `maven`, `scheduling` | `filePatterns` |
| `properties` | `redactKeyPatterns`; property file family is fixed |
| `markdown` | `docsRoots`, `filePatterns`, heading/body/file/reference caps, default kind/status, archive/rejected controls and `docs.rules` |
| `javadoc` | `roots`, `filePatterns`, class/method body, file-byte and reference caps |
| `annotation-entrypoint` | `annotations`, `attributeMapping` |
| `entrypoint-xml` | `rules` describing XML entrypoint/service extraction |
| `xml-fallback` | `files`, `maxElementsPerFile`, `redactKeyPatterns` |
| `lexical-join` | No plugin-specific schema advertised; lexical inclusion is a query-time concern |

### Property file discovery

With **no retrieval-profile.yml**, the properties plugin also looks for direct
`*.properties` files at the project root, in `conf`, and in
`src/main/webapp/WEB-INF` at the project and detected module roots. It infers
modules from main resource or Java source roots with the standard Maven suffix.
It never recursively searches these additional locations. It skips hidden files,
generated directories and symlinks on this path. Any existing profile, even an
empty one, keeps the established resource-root behavior. Adding a profile for a
different setting can therefore remove these automatic discoveries. Include all
desired property roots explicitly to retain them.

```yaml
pluginSettings:
  properties:
    roots: [src/main/resources, conf, web/src/main/webapp/WEB-INF]
    include: ["src/main/resources/**", "conf/*.properties", "web/src/main/webapp/WEB-INF/*.properties"]
    exclude: ["conf/private.properties"]
```

Explicit roots replace defaults and use the existing recursive root walker.
Global exclusions and secret-file checks still apply. An override with no
existing directories does not grant access elsewhere. Key-based redaction
applies to logical declarations, including continuations and escaped keys.
A custom `redactKeyPatterns` replaces the built-ins. Ordinary values are
searchable. Exclude private files or configure suitable key patterns. The
canonical source of a duplicate key is the first path in lexical order, even
when it came from an additional location.

The extra scan considers at most 2,048 inferred main-root entries, 64 module
locations, 4,096 direct entries per directory, and the first 128 candidate
files in relative name order. An overflowing directory contributes no files.
An input above 256 KiB or 512 physical lines contributes no new declarations.
Keys longer than 8,192 Java character units and ambiguous protected keys
are omitted with a bounded `properties.malformed` warning on every root.
After a line overflow, the next edit rechecks this plugin's files to keep the
warning current. Normal per-file reuse resumes once all inputs fit.
The supplemental limits are independent of the incremental change set. Look for
`properties.discovery_limited` when a limit applies or secure directory handles
are unavailable. Specify a narrower root when needed. On
`properties.discovery_changed`, check access and retry on a stable tree.

Reindex after upgrading to properties 0.2.0. Inventory or profile changes may
require a full rebuild. Content edits within the same selection can reuse
unchanged facts. For rollback restore the previous JAR and profile and force
a rebuild on the prior configuration.

### Java parsing and search settings

Reindex after upgrading to Java source plugin 0.1.12. A direct first statement
such as `return Meter.rate(n);` can now identify a public static overload when
`n` is a primitive method parameter and the declared type matches exactly.
This refinement requires another class in the same package, a simple class
qualifier and a top-level caller without inheritance, generics or static imports.
It skips conversions, nested expressions and competing statements on the same
line. For an empty result, check the source for other forms. Static evidence
cannot establish runtime behavior.

Reindex with Java source plugin 0.1.11 for unqualified calls like `save(3)` inside a simple top-level class. The public instance overload must be declared in that class and match one primitive literal exactly. This rule excludes inheritance, type parameters, static imports, lambdas, casts, and conversions. It records the static target only.

Reindex with Java source plugin 0.1.10 for overloads on simple, explicitly typed local receivers. An exact public primitive signature can provide a method target when all argument types come from literals or primitive casts. This requires a package or single-import match and an ordinary top-level caller without inheritance or generic parameters. External classpaths, generated code, reference conversions, boxing and widening are outside this check. Confirm the source before claiming runtime behavior.

The Java source plugin 0.1.9 indexes direct calls such as `new Basket().empty()` when the class and directly declared method are unambiguous. Reindex to obtain these edges. The creation and the call keep separate constructor and method evidence. Anonymous bodies, unsupported receiver scopes and competing signatures can still leave gaps. The plugin does not derive a runtime target from this relationship.

`java-parse`, `search` and `clustering` are shared configuration namespaces, not
additional ServiceLoader plugin IDs.

| Namespace/key | Current behavior |
|---|---|
| `search.tokenization` | `identifier-aware` default; `legacy` supported. Index input and open-time compatibility check; re-index after changing |
| `search.testDerankingFactor` | Default `0.7`, valid range `[0,1]` |
| `search.affixPrefixes`, `search.affixSuffixes` | Domain-core matching affixes; changing them is configuration, not a framework-specific core rule |
| `java-parse.languageLevel`, `backend` | Default `auto` / `javaparser` |
| `java-parse.enrichers.asm` | Auto; explicit bytecode inputs can improve resolution |
| `java-parse.enrichers.symbolSolver` | Explicit on/off override; legacy Java-source symbol-solver settings remain supported |
| `java-parse.bytecodeRoots`, `dependencyJars` | Nonempty lists suppress autodiscovery only for their own directory/JAR lane; `[]` behaves like absent |
| `java-parse.externalDependencyRoots` | Explicit allow-list for out-of-tree dependency paths; no blanket external access |
| `java-parse.parseMaxFileBytes` | Default 524288 bytes; sources at/above the threshold are skipped with diagnostics |
| `java-parse.parseCacheHeapShare` | Default `0.4`; cache admission uses a bounded share of available JVM heap |
| `java-parse.parseCacheMaxEntries` | Default `0` means no entry-count cap; the byte budget still applies |
| `java-parse.parseUncacheMinBytes` | Default 65536; disables comment attribution at/above this size; `0` attributes all comments. Historical name: no longer controls caching |
| `java-parse.redactKeyPatterns` | Name-based redaction for eligible Java field/body literal extraction |

Cached ASTs are shared read-only and released at the end of their phase or under
the cache's memory rules. Redaction is scoped to supported literal contexts and
matching names; it is not arbitrary value/secret detection. The properties and
XML fallback producers have their own redaction settings.

### Examples

Minimal: keep layout defaults and opt into clustering.

```yaml
pluginSettings:
  clustering:
    enabled: true
```

A project with explicit source/config locations and opt-in fallback extraction:

```yaml
sourceRoots:
  java.source: [src/main/java]
  java.test: [src/test/java]
  resource.main: [src/main/resources]
pluginSettings:
  sql-schema:
    roots: [db]
    extensions: [.sql, .ddl]
  mybatis:
    roots: [config/mappers]
    filePatterns: ["*Mapper.xml"]
    databaseId: postgres
  annotation-entrypoint:
    annotations: [com.example.JobHandler]
  xml-fallback:
    files: ["config/custom/**/*.xml"]
  java-source:
    referencesType: false
  search:
    tokenization: identifier-aware
manualLinks:
  - from: java.class:com.example.OrderService
    to: db.table:ORDERS
    type: reads
    rationale: reviewed reflective access
```

Manual links require real valid endpoint identities and a rationale; an accepted
YAML shape does not establish that the referenced artifacts exist.

A deliberate global allow-list, separate from the example above:

```yaml
include: ["src/**", "config/**", "db/**"]
exclude: ["**/target/**", "**/build/**", "**/node_modules/**", "**/.*/**"]
```

This excludes root README/docs and any other family outside the allow-list. Add
all desired families or omit the allow-list to retain layout defaults.

### Apply and diagnose changes

1. Save the profile before indexing; re-index after changing extraction settings.
   Plugin/profile/input fingerprints control reuse; changed analysis shape can
   require a full rebuild. A process restart alone does not regenerate facts.
2. Inspect status, plugin diagnostics and root-origin/coverage metadata.
3. Check admission before debugging a parser: correct project root, existing
   roots, include/exclude, file-name patterns and safe paths.
4. Check optional integration availability and unresolved target diagnostics.
5. For skipped files, inspect persisted receipts through the advanced MCP
   `manage_project_index action=receipts` surface. Distinguish unknown attribution
   from a recorded skip or processing with zero artifacts.

CLI diagnostic recipes and field contracts are available through `tool-docs` and
the operator guide. Do not add an unadvertised
`--project-root` flag to a command; `index.sh` supplies the root for its supported
launch forms.

## 10. Rules Checklist

- [ ] Core remains independent of framework plugin implementations.
- [ ] IDs, produced kinds/types, settings and dependencies are declared consistently.
- [ ] Evidence, precision, confidence and ambiguity match observable source facts.
- [ ] Extraction honors project/plugin admission and safe input paths.
- [ ] Parsers bound work and disable unsafe external XML/entity access.
- [ ] Optional integrations remain useful when absent.
- [ ] Incremental claims have full/incremental/deletion/failure fixtures.
- [ ] ServiceLoader, reactor and distribution wiring are exercised.
- [ ] Tests assert exact graph behavior, diagnostics and negative cases.
- [ ] Catalog, configuration reference and root counts match the implementation.

Java service traces use the same Java 17 syntax checks as declaration verification and standalone JPA extraction. A newer language construct can leave proof unavailable even on a newer runtime.
