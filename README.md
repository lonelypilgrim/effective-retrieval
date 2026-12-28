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
| MCP tools | Agent launch **up to 9 tools** plus optional behavior search. Legacy serve core tier **13 tools**; advanced adds **17** = **30 registered**. Explicit selection also offers er_project, er_lookup, open_source, cite_source, find_callers, find_usages, navigate_java, find_change_tests, trace_service_candidates and search_code_by_behavior |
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

Launch one Java process per trusted checkout. Check `tools/list` first.
The implicit menu offers the same nine deterministic tools on supported
ordinary and strict roots. Without ordinary access only
project diagnostics remain. An explicit list stays exact, so unavailable
operations can still refuse. Restart to change a menu.

Ordinary scans require secure directory streams, stable file keys and a
provider that can check link counts, ownership, permissions and change times.
The current provider uses Unix attributes on local Linux and macOS volumes.
Windows remains unqualified. Use the exact spelling returned by file search
for an explicit source scope, even on case-insensitive volumes. An incomplete
result can omit unsafe entries. Retry after checking local changes or links.
These reads compare observations in a trusted workspace. They cannot rule
out temporary changes by a hostile writer.

Read `er_project.capabilities` separately from index freshness. The
`operations` map covers selected agent tools. Check `verification`, `reason`,
`next`, `references` and `semantic` before relying on an optional mode.
Eligibility describes platform prerequisites only. A conditional model
still needs its separate grant, assets and fresh index. A configured model
on an unsupported host remains visible as configured, with semantic lookup
marked unsupported and omitted from the automatic menu. A refused request
cannot establish absence. Use `agent-project` to check the root from the CLI.
Its diagnostic session has no reference consumers.

For `find_callers`, `navigate_java`, `find_change_tests` and
`trace_service_candidates`, pass the `graphVerification` value from
`er_project.capabilities` when it is `strict` or `sites`. Omitting the field
`verification` requests strict checks, even on hosts without native support.
For example, `{"name":"save","verification":"sites"}` checks the reported
locations against the indexed files. It can miss new callers. To see only
stored relationships use `{"name":"save","id":"java.method:demo.Order#save()","verification":"indexed"}`
with `find_callers`. Neither scoped mode issues source handles.
`indexedComplete` describes the recorded caller set for this scope and page.
`currentComplete` stays unknown because imports, bindings and other files
can change. Reindex to include recent changes. Keep the default 8,192-byte
caller budget for a first pass. With tight limits, explicit evidence fields
can displace a row. Raise `maxBytes` after `increase_max_bytes` and follow
the cursor before drawing conclusions.

For checked direct calls by role, pass the same JSON to MCP `find_callers`
or CLI `agent-route`. Replace the generation with the current publication
identifier and use the exact method ID and name from that publication.

```json
{"name":"save","id":"java.method:demo.Order#save()","verification":"sites","generation":"CURRENT_GENERATION","evidenceRole":"both","known":[{"path":"src/main/java/demo/OrderController.java","line":12,"column":9}]}
```

`controller` selects production callers whose declaring type ends in
`Controller`. `test` selects indexed test sources, including possible mocks.
`both` combines them. Optional `known` accepts up to 32 entries including
duplicates. Only exact project-relative paths and one-based line and column
matches suppress checked sites. The server never opens an exclusion path.
Identifiers and paths allow up to 1,024 characters. CLI input is limited to
8,192 bytes. Omit other selectors, scope, cursor, inline and references.

The page reports `roleCount = excludedCount + sites.length + omittedCount`.
Exclusions precede `limit` (1–50, default 10) and `maxBytes` (1,024–32,768,
default 8,192). Omitted rows set `truncated`. If metadata or the first
remaining site cannot fit, the error is `response_limit`. Repeat with chosen
positions in `known` for alternatives. Exhaustive traversal is not guaranteed.
`unresolvedCount` includes unknown-scope evidence and unchecked observations
in the selected scopes before the controller name filter. Coverage stays
open even for `no_sites`. These static candidates grant no source handles
and establish neither execution nor dispatch. Refresh after source or
generation drift (`evidence_unavailable`).

For a production class method and its direct interface contracts, replace
`known` with `"serviceChange":true`. With `evidenceRole` set to `test` or
`both`, add `"testRoles":true` to MCP `find_callers` or use
`agent-route --test-roles JSON`. Supply the option once. False, non-boolean
and incompatible requests fail with `invalid_request` or CLI usage failure.
Only returned test sites gain `testRole` and `testReason`. In precedence order
the pairs are `stub/mockito_when`, `interaction/mockito_verify`,
`mock/mock_annotation`, `mock/mock_factory`, `fixture/setup`, `fixture/helper`,
`exercise_candidate/direct_construction` and `unknown/uncertain`. A candidate
requires checked Jupiter identity and a direct construction at the receiver
or its local binding. These are static hints at the exact token. Labels count
toward `maxBytes` and can displace whole sites or cause `response_limit`.

For compact verified pages add `"ranked":true` to the `serviceChange` JSON
in MCP or CLI. Omit it for legacy ordering and snippets. Ranked sites retain
proof and token coordinates, alternate controllers and tests starting with a
controller when available, and prefer mapped controllers and JUnit identities
within their roles. Each grade takes one site per file per round. Both
`testRoles` and `explainDispatch` remain available under their usual rules.
Ranking excludes `known` and `recoverFrom`.

Add `"witness":true` to a ranked request to receive `"witness":true` on every
page, including empty pages. Each site gains `lineHash`, the 64 lowercase
hex digits of SHA-256 over the checked UTF-8 line with whitespace preserved
and the line ending excluded. Its `proofCount` counts all eligible positions
with the same caller, callee and proof before pagination (1–10,000). These
fields count toward `maxBytes` and grant no source access. Omit `witness`
to keep the original response. Only Boolean true is accepted.

Repeat the exact request with the returned `cursor`, preserving even omitted
defaults. Each read rechecks the selected publication and consumed sources.
The cursor grants no access. Restart on `invalid_cursor`. The page reports
`roleCount = offset + sites.length + omittedCount`. A missing cursor ends the
site walk even if omitted contracts keep `truncated` true. Unresolved proofs
remain separate. If the envelope or next site exceeds `maxBytes`, restart
with a larger budget after `response_limit`.

For missing positions, add `"recoverFrom":["java.method:p.PayController#submit(Port)"]`
to the same verified `serviceChange` JSON in MCP or CLI. Supply 1–8 distinct
indexed method IDs in the requested scope. The server checks those callers
and the selected production declarations for direct calls through simple
fields or parameters to public zero-argument instance void methods. It
accepts same-package types and explicit single imports. Ambiguous bindings,
overloads and unsupported syntax yield no additional evidence.

`recovery.sites` contains separate `origin: "source"` observations with
one-based method-name lines and Unicode code point columns. They carry no
graph proof, grant or execution claim. `nominated` counts callers and
`unsupported` counts those with no eligible new positions. `total` excludes
all checked graph positions, including withheld rows. Graph sites take
priority under the shared `limit` and `maxBytes`. `recovery.omitted` counts
withheld source rows separately, with no cursor. Graph status, counts and
truncation still describe graph evidence only. Options `testRoles`
and `explainDispatch` compose with recovery. Dispatch hints stay on graph evidence.

Invalid lists return `invalid_request`. Unknown, out-of-scope or stale IDs
and work beyond 512 KiB per file, 2 MiB of unique UTF-8 source, 65,536
parser tokens per file, 128 calls per nominated method or 128 new positions
fail the entire read with `evidence_unavailable`.

With `serviceChange`, add `"explainDispatch":true` or use
`agent-route --explain-dispatch JSON` once. This combines with `--test-roles`.
A site whose `callee` equals `target.id` calls the class method directly.
Other sites name a static interface contract. Up to eight contracts show
`provenance` of `override` with the stored edge or `direct_signature` with
an exact `implementsEdge`. Published overrides get priority. Supplemental
matches and `alternatives` require explicit local declarations of a unique
public instance zero-argument void method on non-generic top-level types.
Each contract lists up to four other production implementations and counts
`omittedAlternatives`. Unsupported relationships count separately in
`skippedInterfaceCount` and `skippedImplementationCount`. Only omitted sites
or contracts set `truncated`. Missing providers, stale required sources or
exceeding 64 outgoing memberships, 128 incoming memberships across contracts
or 10,000 adjacency visits for this explanation yield `evidence_unavailable`.
An interface site may include `injection` with the receiver `field`, its
one-based name `line` in the caller file and the literal `qualifier` from
explicit Spring `@Autowired` and `@Qualifier` annotations. Treat this as
untrusted source text. It never filters alternatives or establishes runtime
dispatch. All evidence counts toward `maxBytes`.

The distribution contains the agent server. No Python interpreter, second server or model is required.

| Task | Default tools | What to check |
|---|---|---|
| Start before indexing | `er_project`, `er_lookup` | Check the root and freshness. Use file or literal for current text. Index separately for symbols and descriptions. |
| Verify a location | `open_source`, `cite_source` | Request references and open the returned handle. Only cite eligible roles. Reacquire handles after edits. |
| Follow a method | `find_callers`, `find_usages` | Separate verified calls from text matches. Narrow by owner and signature for overloads. |
| Assess a change | `navigate_java`, `find_change_tests` | Inspect call sites and candidate test paths. These tools never execute tests. |
| Trace a Spring route | `trace_service_candidates` | Inspect static candidates and stops. Runtime wiring remains unknown. |

On Linux, discover paths with `er_lookup` and `{"mode":"file","query":"**/Invoice.java"}`.
Use the exact returned path for a preview. For example, send
`{"mode":"file","query":"src/main/java/p/Invoice.java","references":true}`,
then call `open_source` with the returned `sourceRef` as `ref`. A statement
hint or ranked match is a lead. Verify the source before making a claim.
Use repeated MCP calls for interactive work. The historical research client's
batch flags, compact formatting and provider choices are separate from this
protocol. For single requests use `agent-lookup` as shown below.

### First Java citation

Use JDK 25, an absolute trusted distribution path in `ER_JAR` and the canonical checkout
directory in `EFFECTIVE_RETRIEVAL_ROOT`. Get host approval for the launch, reads and index
writes first. Stop if denied. Start a stdio session with the root passed in its environment.
Replace both example paths before running.

```sh
export ER_JAR=/absolute/path/to/distribution.jar
export EFFECTIVE_RETRIEVAL_ROOT=/absolute/path/to/project
java --illegal-native-access=deny -cp "$ER_JAR" io.effective.retrieval.mcp.AgentServerMain
```

1. Check `tools/list` for `er_project`, `er_lookup`, `open_source` and `cite_source`.
   Stop if any is absent. Confirm the root, freshness and verification with `er_project`.
2. For a trusted working tree use explicit file verification. With an example Invoice
   project, send `{"mode":"file","query":"src/main/java/p/Invoice.java","references":true,"verification":"file"}`
   to `er_lookup`. Pass the returned `sourceRef` as `ref` to `open_source`. This is a preview.
   For strict verification on supported Linux hosts, first authorize native access
   for the entire trusted classpath. Replace the JVM flag with `--enable-native-access=ALL-UNNAMED`
   at launch and use `"verification":"strict"` in both lookups (steps 2 and 4).
   Stop on refusal.
3. When missing or out of date, index separately with
   `java -jar "$ER_JAR" index "$EFFECTIVE_RETRIEVAL_ROOT"` and check for FRESH in
   `er_project`. If interrupted or busy, check for a running writer before retrying.
   Use current file or literal lookup while waiting. Incomplete access cannot prove absence.
4. Send `{"mode":"symbol","query":"p.Invoice#save(int)","references":true,"verification":"file"}`
   to `er_lookup`. Check the exact ID and `sourceLine`, then call `cite_source` with
   `{"ref":"<sourceRef>","role":"declaration"}`. Match path, line, role and untrusted text.
   After an edit, restart or `stale_reference`, check freshness and select again in the
   current session. A declaration alone cannot prove execution.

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
        "-cp",
        "/absolute/path/to/effective-retrieval/retrieval-distribution/target/retrieval-distribution-0.1.0-SNAPSHOT.jar",
        "io.effective.retrieval.mcp.AgentServerMain"
      ],
      "env": {
        "EFFECTIVE_RETRIEVAL_ROOT": "/absolute/path/to/project"
      }
    }
  }
}
```

#### Direct launch on other hosts

Install JDK 25 and Maven on the build host. The repository scripts forward
to the installed Maven. Build with `./mvnw clean verify` on POSIX or
`.\mvnw.cmd clean verify` in PowerShell. Use the absolute path to the
shaded JAR and a canonical project directory. For example, from the build
checkout on POSIX, with the project path adjusted for your system,

```sh
EFFECTIVE_RETRIEVAL_ROOT="$(cd '/path/to/my project' && pwd -P)" || exit 1
export EFFECTIVE_RETRIEVAL_ROOT
java --illegal-native-access=deny -cp "$(pwd -P)/retrieval-distribution/target/retrieval-distribution-0.1.0-SNAPSHOT.jar" io.effective.retrieval.mcp.AgentServerMain
```

For PowerShell, the equivalent launch syntax is

```powershell
$env:EFFECTIVE_RETRIEVAL_ROOT = (Get-Item -LiteralPath 'C:\work\my project' -ErrorAction Stop).FullName
$jar = (Get-Item -LiteralPath '.\retrieval-distribution\target\retrieval-distribution-0.1.0-SNAPSHOT.jar' -ErrorAction Stop).FullName
& java --illegal-native-access=deny -cp $jar io.effective.retrieval.mcp.AgentServerMain
```

The process waits for MCP requests on stdin. Configure a client with the
same command, individual arguments and environment. Inspect `tools/list`
and `er_project` before requesting evidence. With native access denied,
choose explicit file or site verification on eligible local filesystems.
Strict verification requires supported Linux x86-64 with native access
enabled as above. Windows execution remains unqualified and may expose
only project diagnostics. The shell launcher `index.sh` is for CLI commands.

Use an absolute canonical root. The agent entry accepts no arguments. Set
`ER_MCP_TOOLS` to replace the menu. To include a management tool, name it
explicitly and set `ER_MCP_TOOL_TIER=advanced`. A tier alone adds nothing.
An invalid selection, the typo `ER_MCP_TIER`, or an invalid project directory
stops launch. Check stderr if the client cannot connect. Keep stdout for JSON-RPC.

For the legacy catalog or rollback, unset the tool list, tier and behavior
options and replace the final three arguments with `-jar`, the JAR path
and `serve`. This restores 13 core tools. That launcher also supports the
30-tool advanced tier. Check `tools/list` before using examples from either catalog.

For producing commands (`index`, `index reindex`, `snapshot import`), exit **0**
accepts the result, **1** reports failure, **2** a usage error, and **3** a
published degraded generation (`PARTIAL` or `INVALID`). `--degraded-ok` accepts
the degraded result with exit 0; it does not repair the generation.

## Agent Surface

With the legacy core catalog, use this retrieval loop.

1. Check readiness and the indexed project before trusting results.
2. Find candidates with `resolve_symbol` for a known name or `search_artifacts`.
3. Read actual source with `get_code_fragment`; follow typed relationships or
   request a bounded context packet when the question spans files.
4. Answer with source paths and line ranges. Inspect confidence, missing
   evidence and degraded-state diagnostics before making an absence claim.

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

### Choose a Java tool catalog

Set `ER_MCP_TOOLS` to an ordered, comma-separated list of exact tool names.
For example, set `ER_MCP_TOOLS=er_project,resolve_symbol,search_source`
and `EFFECTIVE_RETRIEVAL_ROOT` to an existing absolute canonical project
directory before starting the Java server. Restart to change either setting.
With no override, the tier catalogs below apply to legacy serve.
An empty, repeated, unknown or out-of-tier name stops startup. Select
`read_cached_result` to support deferred answers. Otherwise replies use direct
delivery. The selection controls discovery and invocation. It provides no
filesystem isolation. Other tools that accept their own project root retain
that behavior. Run only on a trusted local checkout.

The additional `er_project` operation reports the pinned directory, server
version, plugin versions, selected tools, model configuration and publication
state. A producer version mismatch reports STALE. Missing support for Unix
file identities, linked publication files and linked Lucene storage prevent
a fresh observation. Checking the project leaves asynchronous job records
untouched. Without an explicit directory it uses the launch directory. Use
`{}` for a publication check or `{"health":true}` for a current Java file
comparison. The CLI equivalent is `java -jar "$ER_JAR" agent-project '{"health":true}'`.
The CLI runs with only the project operation selected. A fresh publication can
have edited files. No health result authorizes a citation.

For config drift, include the last successful `health.observation` as
`baseline` with `health=true` on the same project and generation. Compare
only observations you trust. Config covers XML, YAML, properties and Gradle
files. Module counts group Java files by the path before `src` or by parent.
Hidden entries and directories named build, target, node_modules or out are
excluded. The scan can include files ignored by Git. Unsupported links,
special files, unstable inputs or exceeded limits prevent a complete result.
Limits are 32 levels, 50,000 entries, 64 modules, 2 MiB per input, 64 MiB in
total and 64 KiB per reply. Use a smaller checkout if needed.

After `invalid_request` check the argument names and types. After
`invalid_baseline` or `baseline_unavailable`, recheck the publication and
request a new observation. Restart after `project_unavailable`. A
`response_too_large` error withholds the entire reply. Try the basic check.

#### Verify a route before asking an agent to explain it

With a current full Linux index, pass this JSON to `find_callers` or
`agent-route` to compare two goals from one start.

```json
{"indexedRoute":true,"start":"java.method:p.Web#list()","goals":["java.method:p.Store#read()","java.method:p.Cache#read()"]}
```

The scope is directed calls in this index, through three hops. Source coverage
is open. A unique shortest route names the winner. Its path lists zero-based
observation ordinals from start to goal. Each observation includes the source
position, original link ID and confidence. Multiple shortest invocation
sequences tie, even for the same goal. Absent applies only within the bounded
index. Incomplete withholds the decision. Check the limits for unsupported
calls, conflicting sites, 64 expanded methods, 4096 visited adjacency entries,
128 witnesses or the 32 KiB response budget. Interface calls stop at the
declared method unless stored outgoing calls continue the route.

Use `agent-route` on an authorized, complete diagram of directed calls. Use local aliases only. Keep source mappings private. The caller must check authorization, generation and the entire packet before inference and again before sharing the result. ER treats generation as an opaque label. The search covers only the supplied edges.

```bash
java -jar "$ER_JAR" agent-route '{"generation":"v1","relation":"calls","start":"N0","goals":["N2","N3"],"complete":true,"rows":[["N0","N2","W1","EXACT"],["N3","N0","W2","INFERRED"]]}'
```

This returns a unique one-hop proof via W1. ER searches up to three hops to either goal, reports a tie without picking a path and limits absence to that bound. The input allows 1–20 rows with distinct witnesses, EXACT or INFERRED confidence and two distinct goals other than the start. Node and witness IDs use N and W respectively followed by one to three digits. Use 1–128 ASCII letters, digits or `._:-` for generation. The single JSON argument must fit 8,192 UTF-8 bytes.

To have ER write the sentence directly, add `"render":true` to the request and omit `explanation`. ER returns `explanationStatus` equal to `rendered` and the sentence in `explanation`. Witnesses follow the computed path. Ties name no winner and absence is limited to three hops in the supplied diagram. No language model is required. Omit `render` or pass false to retain the original behavior.

An external agent can add `"explanation":"In this diagram, the unique shortest route takes 1 hop via W1 and uses only exact edges."` to this object. For submitted text, publish only a response with `explanationStatus` equal to `accepted`. A rejected explanation leaves the proof intact. No model runs inside ER.

Either start with “In this diagram, ” or “Within the supplied graph, ”. For a unique route, use the form above with the computed length (1 hop, 2 hops or 3 hops), witnesses joined by “ then ” in path order and “includes inferred calls” in place of “uses only exact edges” if applicable. For a tie, use “multiple shortest routes tie at 2 hops.” with the actual length. For absence, use “neither goal is reachable within 3 hops.” Include the period and no other text.

#### Optional Java encoder

The Java host can run a private Qwen3 Embedding 0.6B Q8_0 job for
`java.method` or `jaxrs.endpoint` through `LocalEmbeddings.encode`. This API
requires a fresh private Linux publication, installed pinned native assets,
native access and an external operator grant. Each job stages about 710 MiB
and checks authority throughout. The provider returns transient suggestions
to its Java caller. A vector cannot verify a source claim. Ordinary lookups
need no model. No weights are included. CodeRankEmbed has no qualified
Java runtime here.

#### Optional behavior search

A Linux operator can explicitly store private Qwen vectors for indexed Java
methods. Follow the private setup and rollback guide.
Run ordinary indexing first, then refresh immediately or batch published
changes with the separate watch command. Unchanged inputs reuse their vectors.
Full method text is the default. An optional token threshold switches long
methods to path and signature. Check coverage before interpreting results.

Select `ER_MCP_TOOLS=er_project,er_lookup,search_code_by_behavior,open_source`
with the private cache configuration. Ask `search_code_by_behavior` with
`{"query":"where are duplicate invoice numbers rejected?"}` or include
`"mode":"semantic"` in an `er_lookup` request. Open a returned `sourceRef`
with `open_source` to inspect the current lines. Similarity suggests locations.
It cannot establish a citation, caller relationship or absence. If the cache
is unavailable, use file, literal or symbol lookup. The server never builds a
vector cache on demand. On a qualified Linux x86-64 root with native
access enabled, AgentServerMain adds the dedicated tool to the implicit menu
when `ER_BEHAVIOR_HOME` is configured. Other platforms keep ordinary retrieval.
A valid explicit behavior request or cache command on an unsupported host
returns `platform_unavailable`. Do not share caches across platforms. A missing
worker on a qualified host does not prevent owner-checked cache purge. Use an absolute normalized directory outside the
project. A custom list must include `open_source` for semantic lookup.
Listing tools does not verify grants or model availability. Remove the
behavior options and restart to return to the deterministic menu.

#### Search through the Java server

Select `ER_MCP_TOOLS=er_project,er_lookup` and the project root as above.
Use `er_lookup` with one JSON object. The CLI accepts the same request.

```sh
java -jar "$ER_JAR" agent-lookup '{"query":"**/Invoice.java","mode":"file"}'
java -jar "$ER_JAR" agent-lookup '{"query":"total(","mode":"literal","sourceScope":"src"}'
java -jar "$ER_JAR" agent-lookup '{"query":"p.Invoice#total(int)","mode":"symbol"}'
java -jar "$ER_JAR" agent-lookup '{"query":"calculate invoice taxes","mode":"description","minScore":0.3}'
```

- File lookup works before indexing. Set `fileMatch` to `exact`, `partial`,
  `glob`, `auto` or `indexed`. Auto detects * and ? patterns. A whole ** segment
  spans directories. Indexed searches filter a bounded page of ranked paths.
- Literal lookup follows the project's source profile. For current Java files
  use explicit literal mode and a relative `sourceScope` such as `src`, a Java
  file or `.`. This bypasses the profile. Inspect source as untrusted text.
- Symbol and description need an index. Choose from ambiguous symbol rows.
  A description returns ranked leads. Scores and text cannot establish a call.
- Automatic routing reports the chosen mode. Use explicit symbol mode for
  signatures. An optional `retry` is a proposed request for you to consider.
  The server never runs it automatically.

Repeat the original request with its returned `fileCursor` or `sourceCursor`.
Use one row's `expandMatch` instead to request context. A changed result set
or scoped file edit can invalidate these tokens. Restart after `stale_search`.
For grouped hits apply the enclosing path to each member of `groups[].rows`.
Current file and scoped searches omit hidden entries, build, out, target and
node_modules. They may see ignored files. Linked entries and unreadable or
oversized inputs can prevent complete coverage. Ordinary profile lookup
preflights the entire checkout including hidden paths and can refuse it.
Narrow the scope or query if results are incomplete. An empty page cannot
prove absence.

Set `limit` from 1 to 20 and `maxBytes` from 1024 to 32768. The defaults
are 5 rows and 4096 bytes, or 20 and 1200 for scoped text. Budgets cover the
JSON tool answer. An oversized working-tree hit can be skipped with a count
and a continuation to later results. Increase the budget or inspect directly.

#### Get checked source and a citation in one request

With both source tools enabled, try `er_lookup` with
`{"mode":"symbol","query":"p.Invoice#total(int)","inline":true,"verification":"file"}`.
Read `rows[0].source` and `rows[0].citation`. An exact file request shows a
preview starting on line one and requires only `open_source`. It has no
citation. Keep lookup answers within 4,096 bytes.

For a direct call use `find_callers` with
`{"name":"total","owner":"p.Invoice","signature":"total(int)","inline":true,"verification":"sites"}`.
Read `sites[0].source` and `sites[0].citation`. Follow the cursor with the
same options for another site. Each page allows one site or choice. Check
the verification scope. A checked call location still uses indexed resolution.
Refine ambiguous choices first. With strict verification, or file verification
on lookup, add `"references":true` to keep handles for follow-up reads.
Sites never issues handles. Inline requests use the default source window,
up to three lines either side. For `response_limit` use separate calls and
a smaller window. For `increase_max_bytes` raise the caller page budget.

#### Open a source window and check a citation

On a trusted local checkout use `er_project.capabilities.verification` to
check the strongest available mode. On supported Mac and Linux volumes
you can check a single file without native access. Request
`{"mode":"symbol","query":"p.Invoice#total(int)","references":true,"verification":"file"}`
or add `"verification":"file"` to the preview request below. Inspect the
returned `verification` field. The server checks the exact target bytes
and identity, plus the indexed generation and plugin anchor for a
declaration. This does not establish current uniqueness across files,
caller completeness or the absence of transient edits. Unrelated edits
can leave this handle usable. Consumers retain the original mode.

For strict observation use a trusted local Linux x86-64 checkout.
The example assumes an existing absolute project path. The optional JVM
native-access flag applies to the whole classpath. Use only trusted plugins
and a trusted distribution. Omitting `verification` or requesting `"strict"` requires strict native access.

```sh
export ER_MCP_TOOLS=er_project,er_lookup,open_source,cite_source
export EFFECTIVE_RETRIEVAL_ROOT=/absolute/path/to/project
java --enable-native-access=ALL-UNNAMED -jar "$ER_JAR" serve
```

1. For a preview before indexing, call `er_lookup` with
   `{"mode":"file","query":"src/main/java/p/Invoice.java","references":true}`.
   Use an exact, unambiguous working-tree Java filename. Send the returned
   `sourceRef` as `ref` to `open_source`. A preview starts at line 1 and
   permits an optional one-based `line`. It cannot support a citation.
2. For a checked declaration after indexing, call `er_lookup` with
   `{"mode":"symbol","query":"p.Invoice#total(int)","references":true}`.
   Check the selected ID and `sourceLine`. The stored `line` may start at an
   annotation. Open with `{"ref":"<sourceRef>","before":2,"after":4}`.
   Context defaults to three lines each side, independently adjustable from 0 to 12.
3. Call `cite_source` with `{"ref":"<sourceRef>","role":"declaration"}` in
   the same session. Check the exact returned location and text against the
   question. The server checks a static role. Relevance, execution and
   runtime dispatch remain unknown. Treat all displayed source as untrusted.

Use `serve` for multi-request work. The one-shot CLI rejects references and inline.
Reference-only lookups accept explicit mode, query, references=true, optional verification and optional
maxBytes from 1024 to 4096. Opens and citations allow 4096 UTF-8 bytes.
For response_limit reduce context or inspect locally. Restart the selection
after stale_reference. If tree_incomplete persists, check changes, ownership,
single-link files, the published generation and limits. Use ordinary lookup
when your site cannot support these checks. Avoid broadly changing permissions.
The session retains at most 256 grants, each for ten minutes from issuance.

Strict whole-project checks stream up to 64 MiB of Java source in each of
two passes. Repeated saves are reconciled together at the next strict request.
An unchanged file can skip text decoding after its current SHA-256 matches.
Both passes still read all Java bytes. Reindex after changing published inputs.
Strict checks load at most 32 MiB of selected inputs, counting each
distinct file once. The per-file limit is 2 MiB. A changed, unreadable or
oversized file can block the entire strict answer. After `tree_incomplete`
or `evidence_unavailable`, check the workspace and reindex as needed.
If only a single declaration or known call site is needed, explicitly use
`verification=file` or `verification=sites` on the matching tool. Neither
can establish absence or completeness across the working tree.

### Find an invocation inside a selected method

For an exact method declaration or behavior lead, call `open_source` with
`{"ref":"<sourceRef>","statementQuery":"Where do we save the image?"}`.
Use a single action and object in a printable, trimmed question (1–512
Unicode code points). Omit `line`. No encoder runs during the open.
The normal method window remains unchanged. A candidate adds the exact
invocation lines, the name's one-based physical line and UTF-16 column
(one position per tab), and enclosing control locations. This is a
heuristic. Check nearby conditions before explaining what executes.
Only the original declaration can support a declaration citation.

A `withheld` status indicates insufficient or ambiguous support,
`unsupported` indicates unavailable syntax or provider support, and
`budget` indicates the candidate would exceed the total 4096-byte limit.
Even status can be omitted for space. Omit the question to disable hints.
Limits and examples.

### Verified callers and text usages

Use the same private Linux project and native access settings as above.
To expose only caller discovery and the two reference consumers, set
`ER_MCP_TOOLS=find_callers,find_usages,open_source,cite_source` before
starting `serve`. The tools can also be selected independently.

* Ask `find_callers` for `{"name":"save","scope":"tests"}`. Use
  `production` or `all` (default) for other caller scopes. Refine
  `ambiguous` by repeating the name with the exact `id` from a choice,
  or add `owner` and `signature` such as `"save(int)"`.
  A relative declaration `path` and its one-based name `line` work together.
  Check the returned target, source line, enclosing caller, confidence and
  one-based Unicode code point column. For a site, pass its `sourceRef`
  as `ref` to `cite_source` with `"role":"call"`. The target uses
  `"role":"declaration"`. Use `impact` for downstream graph questions.
* Ask `find_usages` for `{"name":"save","sourceScope":"src"}` to see
  current Java substrings, including comments, even before indexing.
  Scope defaults to `.`. Repeat with `sourceCursor` or expand one
  match with `expandMatch`. Check diagnostics and any skipped hits.

For file and JUnit navigation, set
`ER_MCP_TOOLS=er_lookup,navigate_java,find_change_tests,open_source,cite_source`.
Use the indexed Linux project and a single server session.

1. Call `er_lookup` with `{"mode":"file","query":"src/test/java/ApiTest.java","references":true}`.
   Pass the preview's `sourceRef` to `navigate_java` as `fileRef`, with
   `"name":"save"` for matching declarations and invocations in the file.
2. Add `"test":"repeats"` to restrict calls to one test. For a known
   test you can omit the file. Resolve ambiguous names with a returned
   test ID. Omit the target name for just the test declaration.
   Test proof requires a fully qualified JUnit 4 or Jupiter Test annotation
   or its single-type import. Wildcard imports alone leave proof unsupported.
3. Call `find_change_tests` with `{"name":"save","owner":"p.Api","signature":"save()"}`.
   Inspect the test declaration and static calls in each direct or
   one-intermediate path. On a truncated first page, a direct test may also
   include `otherInvocations` for additional verified calls in that same test
   to the same target. These optional locations use remaining space and
   grant no source access. Follow the cursor for each full path.
   A separate `suggestions` list contains leads
   that can include naming matches. It makes no execution claim.
4. Use `open_source` with `ref` and cite only the returned `sourceRole`
   (test, declaration or call). Both navigation tools default to eight
   rows and 8192 bytes. Repeat unchanged with `cursor` or restart with
   a larger budget. For wide files select an exact test. For high fan-in
   targets follow individual steps with `find_callers`.

For Spring MVC, select `ER_MCP_TOOLS=trace_service_candidates`. To
also expose the broader boundary tool set `ER_MCP_TOOL_TIER=advanced`
and `ER_MCP_TOOLS=trace_service_candidates,trace_boundary_flow`.
Use a private Linux tree with a full index. Call
`trace_service_candidates` with
`{"route":"/books/{id}","verb":"GET","evidencePaths":true}`.
Use the route template exactly. GET, POST, PUT, DELETE and PATCH are supported.

* On `invalid_request`, check `next`. When `remove` is present, you may
  retry once by removing those display flags from your original request.
  Keep the selector and verification unchanged. No retry runs automatically.
  A refusal does not show that a route or caller is absent.
* To start from a service edit instead, pass the exact implementation
  `{"id":"java.method:app.BookService#list()"}` or its declaration
  `{"name":"list","path":"src/main/java/app/BookService.java","line":24}`.
  Use strict verification only. Each candidate identifies a possible static
  HTTP caller confirmed by tracing forward, including the invocation location.
  A handler can have no proven persistence paths. Check the limits and counts
  for unsupported observations, unresolved checks, unexamined leads and omitted
  rows. Only eight of up to 32 pending leads are checked. Results fit 6 KiB.
  An empty list cannot rule out other callers. Path indexes refer to the
  original forward trace for the row's route and verb.
* After an edit or expired reference, keep the exact implementation ID and
  discard old grants. Once a clean full index is ready, ask
  `trace_service_candidates` for
  `{"id":"java.method:app.BookService#list()","references":true}`.
  Enable `cite_source` or `open_source` in the same session. Use
  `target.sourceRef` as `ref` and cite with `role` set to `declaration`.
  Check the returned generation and current line. Even `no_candidates`
  can establish the declaration. It cannot establish an HTTP caller.
  On `target_not_found` check for deletion, rename or signature changes
  before choosing another ID. Never substitute a nearby overload. The ID
  selects what exists now, including a replacement with the same signature.
  Static Java evidence cannot confirm deployment configuration.
* Start with the handler. Inspect each service implementation separately.
  Only a `stored_call` identifies a repository method. A
  `source_observation` shows a field invocation with an unresolved target.
  Neither establishes execution, active wiring or a database operation.
* When no interface candidate is available, the trace can follow a field
  declared as a concrete Spring service. A `direct` marker cites the service
  annotation. The service and implementation refer to the same class method,
  with no override. Overloaded names and ambiguous receivers stay unresolved.
  The fallback inspects up to eight class targets and skips handlers with
  more than 128 field uses. Subclass dispatch and proxies remain unknown.
  For direct paths, `table.line` locates the name literal. Separate calls grouped
  under a repository type can appear as unresolved observations when each
  has independent source evidence. The mapping proof retains its own line.
* To keep each answer beside its evidence, pass `{"route":"/books/{id}","verb":"GET","investigation":true}`.
  Use strict verification and leave compact and evidencePaths disabled.
  Each mapped path has a zero-based `ref` with branch and path indexes. Read
  the handler, candidate call and implementation together with that path's
  operation, repository and table positions. For delegation, follow
  `via.call` to `via.implementation`. The answer uses the implementation
  containing the repository operation and the verified table spelling.
  Inspect `operationKind` before relying on a method target. Missing spelling
  leaves the path without an answer. Check limits and omitted counts even
  when only one candidate fits the 6 KiB view. Counts only cover observed
  candidates. Repeat the same request and compare generation and evidence
  before reusing a reference. These are static possibilities. Runtime dispatch,
  SQL, execution and the backing store remain unknown.
* For a compact view pass `{"route":"/books/{id}","verb":"GET","compact":true}`.
  This retains names, relative paths, lines, operation evidence strength, stored
  repository method targets, mapped table IDs, limits and uncertainty. Omit
  `compact` to see the full signatures, field bindings and proof identifiers.
  Enabling both `compact` and `evidencePaths` returns `invalid_request`.
* Omit `evidencePaths` for a smaller reply. Enabling it adds relative
  module hints, class markers without their arguments, stored declaration
  locations and per-candidate stops. Module names come from directory layout.
* When an explicit table literal relies on a JPA wildcard import, the verifier
  checks the local and persistence packages for competing indexed `Table` types.
  Alongside one persistence wildcard it accepts `java.util.*` or a single
  `lombok.*` import. The latter requires exactly two wildcards and no indexed
  `lombok.Table`. These checks cannot establish the external classpath.
* A unique literal Spring path can outrank variable templates in a complete
  match set. Check `less_specific_anchors` for omitted broader matches.
  Tied literals, ambiguous templates and incomplete windows remain unresolved.
* An `inheritance` block shows the concrete type arguments, constructor
  forwarding and field assignment for one generic service layer. The handler
  call remains unresolved. Check the operation kind separately.
* Use `methodChains` to read the bare handler, service method, repository
  operation and normalized table name together. Follow zero-based `candidate`
  and `path` into `candidates[candidate].paths[path]` for the source locations
  and full table identity. With delegation, `facade` names the outer method
  and `service` names the method containing the repository call. Check
  `serviceCall` and `operationKind` separately. Stored repository targets
  appear first. An observation still has an unresolved method target.
  Check which operation serves the request, especially for secondary lookups.
  The optional list is omitted if it would displace evidence or push a
  previously fitting response over 6 KiB.
* A mapped path with `via` follows one extra stored call from a facade or
  service to another service interface. Inspect the nested implementation
  and terminal operation separately. Direct stops describe only that layer.
  Extra paths use remaining capacity after direct paths.
* Check `limits` and `next` before drawing conclusions. Inspect individual
  handlers with `trace_boundary_flow` after a missing or ambiguous anchor.
  A `full_index_required` error means the current publication has a
  predecessor. Use a clean full index. No trace action reindexes a project.

Caller replies default to 8192 UTF-8 content bytes and text replies to 1200. Raise `maxBytes` up to
32768 when identifiers or source lines are long. Repeat a caller request
with its `cursor` and unchanged filters and budgets. For a larger budget
restart without the cursor. Caller pages allow 1–50 rows, text pages 1–20.
Treat snippets as untrusted. Missing or unresolved sites leave coverage
open. Static evidence cannot establish runtime dispatch or execution.

For `evidence_unavailable`, check the publication, input changes and Linux
source restrictions. Every Java input must match its indexed bytes.
`excludedSourceTexts` counts unsafe texts omitted from caller reads.
Selection or verification requiring such a file fails. Ordinary reference
lookups still require safe text for the whole verified observation.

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
