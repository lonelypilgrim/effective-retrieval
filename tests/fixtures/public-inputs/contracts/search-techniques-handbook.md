# Search Techniques Handbook — what improved retrieval in Effective Retrieval (ER), and by how much

**Audience:** an agent building or tuning code search in *another* project. This file is
self-contained: every technique is described well enough to re-implement without reading ER's
code, and every effect is quoted with its dataset, sample size and source so you can judge how far
it transfers.

**Snapshot:** ER `master` at `27ec6eb2e` (2026-10-27). Measurements were taken 2026-06 → 2026-09.
ER is a local-first Java code-retrieval engine: plugins extract typed **artifacts** (classes,
methods, fields, tests, config properties, SQL tables, doc sections …) and typed **links** (calls,
implements, tests, injects …) into a Lucene index and an immutable graph snapshot, served to agents
over MCP and a CLI. No embeddings and no LLM sit on the ranking path.

**Self-contained.** Nothing here requires access to ER's repository, issue tracker or specs:
internal run names are defined in the [Glossary](#0-glossary), parameter values are stated
inline, and §10 lists the ER-side sources only for readers who happen to have them. A separate
catalog of golden tests (`retrieval-golden-test-catalog.md`) covers how to *prove* these
techniques on a new corpus; this document does not depend on it.

**Applicability.** Every measurement here is on **Java** corpora (enterprise monoliths, libraries,
bug-report benchmarks). The mechanisms are language-neutral where noted; the magnitudes are not —
re-measure on your own corpus before quoting a number. Terms used throughout are defined in the
[Glossary](#0-glossary).

**How to read a technique card.** Each card has the same fields:

| Field | Meaning |
|---|---|
| **What** | The technique in one or two sentences. |
| **How** | Mechanism and the exact parameter values ER ships. |
| **Evidence** | Measured effect, with dataset, n, statistic and source. |
| **Pros / Cons** | Trade-offs that were observed, not hypothesised. |
| **ER default** | Whether it is on when nobody asks for it. |
| **Transfer** | `ADOPT` (do it), `ADOPT-IF` (do it when the stated condition holds), `MEASURE-FIRST` (plausible but unproven), `AVOID` (measured not to pay). |

---

## Contents

0. [Glossary](#0-glossary)
1. [Quick card — the techniques that moved the numbers](#1-quick-card)
2. [Evaluation instruments and golden sets](#2-evaluation-instruments-and-golden-sets)
3. [The ranking pipeline end to end](#3-the-ranking-pipeline-end-to-end)
4. [Technique catalog](#4-technique-catalog)
   - [A. Corpus coverage](#a-corpus-coverage--fix-these-before-tuning-anything)
   - [B. Tokenization and lexical matching](#b-tokenization-and-lexical-matching)
   - [C. Phased deterministic ranking](#c-phased-deterministic-ranking)
   - [D. Query shaping](#d-query-shaping)
   - [E. Noise and precision controls](#e-noise-and-precision-controls)
   - [F. Graph-aware retrieval](#f-graph-aware-retrieval)
   - [G. Page and response shaping](#g-page-and-response-shaping)
   - [H. Agent-facing routing and honesty signals](#h-agent-facing-routing-and-honesty-signals)
5. [The cumulative ladder on one benchmark](#5-the-cumulative-ladder-on-one-benchmark)
6. [Techniques measured and NOT adopted](#6-techniques-measured-and-not-adopted)
7. [Measurement lessons — how these numbers were nearly wrong](#7-measurement-lessons)
8. [Open headroom](#8-open-headroom)
9. [Porting recipe for a new project](#9-porting-recipe-for-a-new-project)
10. [Provenance index](#10-provenance-index)

---

## 0. Glossary

| Term | Meaning |
|---|---|
| **Artifact** | One indexed unit with a stable id, a `kind`, a name, a qualified name, a source location and an extraction confidence. Kinds seen in this document: `java.class`, `java.method`, `java.constructor`, `java.field`, `test.junit.method`, `doc.section`, `doc.file`, `config.property`, `db.table`, `liquibase.changeset`. |
| **Link** | A typed, directed edge between artifacts (`calls`, `implements`, `overrides`, `extends`, `tests`, `injects`, `declares`, `…handled_by` …), each with its own confidence. |
| **Confidence** | ER's evidence ladder with weights: `EXACT` 1.0, `MANUAL` 1.0, `INFERRED` 0.85, `HEURISTIC` 0.55. "Capped to HEURISTIC" means the reported confidence is lowered to 0.55; rank is not changed. |
| **Match phase / tier** | Which lexical stage produced a row: `EXACT`, `PROBE`, `CONTENT`, `BM25`, or `GRAPH` (the graph appendix). Every row carries exactly one. |
| **Anchor** | An `EXACT` or `PROBE` row in the candidate list — evidence that the query names something real. |
| **Seed** | A row whose neighbours the graph walk explores. **Priority seed** = a seed injected by name resolution rather than by lexical rank. |
| **Appendix** | The block of `GRAPH` rows added after (or among) the lexical rows; never score-blended. |
| **Served default** vs **record default** | What an MCP tool or CLI command applies when the caller omits a parameter, vs the default inside ER's internal controls object. They differ for `graphExpand`, `subjectSeed` and the page size; this document always means the served default. |
| **Code point** | One Unicode scalar value; all query lengths are counted in code points, not bytes or UTF-16 units. |
| **Arm** | One configuration under test in a benchmark run. **Variant** = which query text was sent. |
| **Fired** | The long-query guard changed the query (the input was over its threshold). |
| **Blank row** | A benchmark instance where the system returned no results at all. |
| **Exposure** | DIRECT / PARTIAL / INDIRECT — whether the query text names all / some / none of the gold files (by basename or class name). |
| **Moat query** | A query a typed graph should answer better than text (callers, covering tests, implementers). **Control** = a query text already answers, used to detect harm. |
| **Floor-pinned** | A query whose baseline finds no gold at depth K, so it can register a gain but never a loss. |
| **R@K, Hit@K, MRR, meanRecall@K** | Recall at K = \|gold ∩ top-K\| / \|gold\|; Hit@K = 1 if any gold in top K; MRR = mean of 1 / rank of the first gold; meanRecall@K = R@K averaged over queries. All file-level metrics map artifacts to their source file and keep the first occurrence. |
| **W / L / T** | Paired per-query wins, losses, ties of treatment vs control. Ties are excluded from the sign test. |
| **Sign test** | Exact binomial test on wins vs losses under p = 0.5. |
| **Version-clustered bootstrap** | Resample *project versions* (not instances) with replacement, because bugs in one version share an index and are correlated. |
| **`full-001`, `full-002`** | The two full-corpus Bench4BL runs (§2.1). `full-001` (2026-08) predates the long-query guard and the response-shape fix; `full-002` (2026-09-10) is the current headline. |
| **Slice** | A pinned, version-clustered subset of Bench4BL — 1,000 scored instances over 205 versions and all 42 subjects — used as a ~30-minute per-change gate instead of the ~6-hour full run. Never re-sampled; absolute numbers from it are not quotable, paired deltas are. |
| **Gate** | A pre-registered pass/fail measurement (statistic, population, threshold fixed before the run) that a change must clear before its default flips. |
| **MCP tools named here** | ER serves agents over the Model Context Protocol. `search_artifacts` is the ranked search this document is about; `resolve_symbol` maps a name to an artifact id (T34); `search_source` is a grep-like text search (T35); `assemble_related_context` builds a context packet from a search (T38); `explain_stack_trace` parses a stack trace into frames. Each also exists as a CLI command. |
| **Graphify, CBM** | Third-party code-graph retrieval tools used as external baselines. |

---

## 1. Quick card

Ranked by measured effect on the outcome. "Bench4BL" = 7,007 real bug reports; "SWE-bench" = 43
Java tasks; "moat" = 91-query hand-labelled OpenMRS roster (all defined in §2).

| # | Technique | Measured effect | Where | Transfer |
|--:|---|---|---|---|
| 1 | **Index the whole corpus** — recover source roots from `package` declarations, not build-tool conventions | ER R@10 0.186 → **0.331**; two repos went from 12 / 190 artifacts to 17,999 / 82,048 | SWE-bench | `ADOPT` |
| 2 | **Identifier-aware tokenization on the index side** (split `ContainerSearchService` → `container search service`, keep the original) | R@5 0.248 → **0.510**, Hit@5 0.256 → 0.605, MRR 0.201 → 0.395 | SWE-bench | `ADOPT` |
| 3 | **Classify test code by path segment, not by a closed list of Maven paths** | R@10 0.547 → **0.624**; gold file rank 35 → 2 | SWE-bench | `ADOPT` |
| 4 | **Never return an empty page for a long query** — reduce a >1,000-char query to *first line + extracted identifiers* | +0.0363 R@10 on 2,459 long reports; **+0.243** on the 739 that verbatim search missed; blank rows 11 → 0 | Bench4BL | `ADOPT` |
| 5 | **Production scoping** (`testScope=PROD` + `pathFilter=**/*.java`) for bug-localization queries | **+0.027** R@10, 376 better / 61 worse, 4–6 % fewer tokens | Bench4BL | `ADOPT-IF` the caller wants production code |
| 6 | **Graph appendix** — 1 reverse hop over typed links from the top lexical seeds, appended after lexical rows | meanRecall **2.9×–3.8×** vs off (moat); +249 gold labels / −5 at K=25 | moat | `ADOPT-IF` you have a typed graph and the query asks *callers / tests / implementers* |
| 7 | **Subject seeding** — resolve identifier-shaped query tokens by name and force them into the expansion seed set | moat meanRecall@25 +42 % (0.2205 → 0.3131); *covers* family 0.156 → **0.948** | moat | `ADOPT` (if #6) |
| 8 | **Appendix placement + additive window** — reserve a slot budget for graph rows *and* never evict a lexical row to make room | meanRecall@25 0.2906 → 0.3926; gold lost 5 → **0** | moat | `ADOPT` (if #6) |
| 9 | **Strict phase order** — exact id/name > structured probe > content token > BM25 > graph, never interleaved by score | Structural guarantee; underpins every other result | all | `ADOPT` |
| 10 | **Suppress unsupported BM25-only rows** — a nonsense identifier returns *nothing*, not confident noise | Negative controls go from false positives to empty | unit goldens | `ADOPT` |
| 11 | **Fix the response-shape and byte-budget traps** so a large result is never served as zero rows | 429 of 6,403 rows had been scored 0 while ~100 rows existed | Bench4BL | `ADOPT` |

**Two cross-cutting warnings before you copy anything:**

- **Graph expansion helps "who calls / tests / implements X" and *hurts* "where is the bug" unless
  scope filters apply to it.** On SWE-bench, 72 of 94 graph rows were test files; once they carried
  paths they cost MRR (0 W / 8 L / 35 T, p = 0.0078) until `testScope` was applied to the appendix.
- **Configure baselines fairly before you believe a comparison.** A BM25 baseline with camelCase
  splitting "significantly beat" ER (p = 0.0042) only because ER's splitting was off; matched, BM25
  won no metric significantly.

---

## 2. Evaluation instruments and golden sets

Four instruments produced every number in this handbook. If you port a technique, port the
instrument shape too — several techniques looked good or bad only because of instrument defects
(§7).

### 2.1 IQLoc / Bench4BL — bug report → fixed files (the large-scale benchmark)

| Property | Value |
|---|---|
| Task | Given a bug report, rank the production `.java` files that the fix changed. |
| Size | **7,007** scored instances, **1,571** project versions, 42 subjects (run `full-002`, 2026-09-10). The earlier run `full-001` stopped at 1,158 versions / 6,403 instances; figures labelled `full-001` come from it. |
| Query variants | `A` = title + description (the full report); `T` = title only. |
| Arms | `ER-FULL` = served default; `ER-PROD` = `testScope=PROD` + `pathFilter='**/*.java'`; `ER-PROD-VERBATIM` = ER-PROD with the long-query guard switched off; `GRAPHIFY` = an external graph tool. |
| Metrics | recall@10 (primary), hit@10, MRR, tokens per page. |
| Strata | **Exposure**: DIRECT = every fixed file's basename/class name appears in the report; PARTIAL = some do; INDIRECT = none do. |
| Statistics | Paired per instance; 95 % CI by **version-clustered bootstrap**; exact sign test on wins/losses. |
| Gold caveat | Gold is production `.java` only, so any filter that removes tests or non-Java files can only *gain* here. |
| Source data | The "Extended Bench4BL" set from the IQLoc project: 7,483 bug reports, 5 groups (Spring, Apache, Wildfly, Commons, JBoss), 42 subjects, 1,578 (subject, version) pairs. Each version's source is checked out from the subject's upstream git tag (99.2 % exact tag match; 7 versions / 61 bugs unresolvable). |
| Request shape | Each arm sends one search per instance with `maxResults = 100` and a 65,536-byte response budget; result rows are mapped to files and deduplicated, first occurrence wins. |

Headline at `full-002`:

| Arm / variant | n | recall@10 | hit@10 | MRR | tokens/page |
|---|--:|--:|--:|--:|--:|
| ER-FULL / A | 7,007 | 0.628 | 0.715 | 0.495 | 16,479 |
| ER-PROD / A | 7,007 | **0.655** | **0.742** | **0.510** | 15,787 |
| ER-PROD / T | 7,007 | 0.598 | 0.683 | 0.468 | 14,841 |
| ER-PROD-VERBATIM / A | 7,007 | 0.642 | 0.728 | 0.492 | 15,774 |

ER-PROD beats Graphify on the same 6,403 instances by **+0.221** recall@10 (0.439 → 0.660,
CI [+0.207, +0.234], 2,197 W / 318 L). On `full-001` ER's cold-query median was 22 ms against
Graphify's 471 ms, and its index 11.4 MB against 41.2 MB.

By exposure (ER-PROD / A): DIRECT **0.902** (42.2 % of bugs), PARTIAL 0.590 (12.2 %), INDIRECT
**0.444** (45.6 %). Half the corpus names none of the files it needs, and that half scores half as
well — see §8.

### 2.2 SWE-bench Multilingual, Java subset — issue → patched files (the small, diagnostic benchmark)

| Property | Value |
|---|---|
| Task | Rank the production `.java` files changed by the gold patch, from the issue text. |
| Size | **43** tasks over 6 repos (lombok 17, lucene 9, gson 9, druid 5, javaparser 2, rxjava 1). |
| Baselines | Okapi **BM25** (k1 = 1.5, b = 0.75, camelCase splitting on), Graphify, CBM, `NONE`. |
| Normalization | Native results mapped to repo-relative paths, first-occurrence dedup; two lists scored: `java` (primary) and `native` (shows the context cost of non-code rows). |
| Gold isolation | Gold patches are readable only by the scorer, asserted programmatically. |
| Statistics | Exact two-sided sign test per task; bootstrap CI (10k resamples). |
| Source data | `SWE-bench/SWE-bench_Multilingual` (Hugging Face), split `test`, 300 rows; a row is Java iff its gold or test patch touches a `.java` file → exactly 43. Gold = production `.java` files the patch modifies; test files never count. |
| Query | The raw `problem_statement` (variant "full") or the issue title (variant "title"). Hand-tuned queries were rejected: appending three identifiers by hand moved a graph tool's gold from outside the top 10 to ranks 2–3. |

ER arms on this benchmark (all share one index per task):

| Arm | What it sends |
|---|---|
| `ER` | Plain search, served defaults. |
| `ER-code` | `pathFilter` restricted to `*.java` files. |
| `ER-code-prod` | `ER-code` + `testScope = PROD`. |
| `ER-ident` | `ER-code-prod` on an index built with identifier-aware tokenization (before it became the default). |
| `ER-lexical` | Graph expansion and subject seeding switched off. |
| `ER-graph` | Only the `GRAPH` rows of the `ER` result. |

Small n makes this a *diagnostic* instrument: it found four defects (§5) that the large benchmark
then confirmed or sized.

### 2.3 Moat roster — hand-labelled OpenMRS queries (the graph-claim instrument)

| Property | Value |
|---|---|
| Task | Queries that a typed graph should answer better than text: *callers of X*, *tests covering X*, identifier lookups in five pre-registered shape classes (`nl-phrase`, `identifier`, `dotted-config`, `separator-cased`, …). |
| Size | v5: **91** queries = **59 moat + 32 controls**; ground truth committed as reviewable label files and attested by a human. |
| Metrics | `meanRecall@K` at K = 5, 10, 25; controls judged by **per-label rank dominance** (not precision@K — see §7). |
| Decision rule | Depth-complete one-sided sign test at α = 0.05 with Bonferroni across depths; the deciding depth is the most cautious one; ties are excluded from n, so a 0-loss pass needs ≥ 6 same-direction pairs. |
| Diagnostics | `floor_pinned` rows (baseline hit count 0 → can gain, never lose); set-valued `kept / lost / gained` gold accounting so a gain cannot hide a loss. |

Baseline with graph expansion off: meanRecall@25 ≈ **0.148**.

### 2.4 Golden tests that guard behaviour

| Golden | What it pins |
|---|---|
| **Byte-identity envelope goldens** (search, traverse, impact) | A refactor or a default-off feature changes *no* served byte. Canonical serializer with key-sorted maps and fixed-format doubles; a capture switch that always fails the test when set, so it cannot be left on. |
| **Named-query acceptance goldens** | e.g. `PatientServiceImpl savePatient` must rank the implementation's method first on a fixed four-candidate set. |
| **Negative controls** | A nonsense identifier (`NoSuchOpenmrsMethodXYZ`) must return zero rows; whole-token controls (`discontinue` must not match `discontinueOrder` under legacy tokenization) are pinned to the mode they test. |
| **Totality / adversarial populations** | e.g. the long-query guard is pinned over an enumerated adversarial input set so it can never return the caller's long text unreduced. |
| **Sabotage records** | Every guard must go red under a named mutation of its input; a guard that cannot fail is deleted or rewritten. |

---

## 3. The ranking pipeline end to end

```
caller query
  │
  ├─ [D] hard ceiling: > 25,000 code points → refuse (bounded empty page + code)
  ├─ [D] verbose-query guard: > 1,000 code points → first line (≤ 500) + identifiers (≤ 40 terms), cap 1,000
  │
  ├─ LEXICAL TIERS (Lucene), each tier capped by the engine's own refusal, never by length:
  │    1. EXACT    — artifact id / legacy id                                  score 1.0
  │    2. PROBE    — identifier probe: exact name 1.0 · affix domain-core 0.95 · contains 0.85
  │                  ≥2-token structural probe: type/member ladder 0.55–0.98
  │    3. CONTENT  — plugin-declared structured content tokens (e.g. table names)   1.0
  │    4. BM25F    — weighted fields heading 3.0 / codeRefs 1.5 / body 1.0, score ÷ query's top score
  │                  (skipped when the ≥2-token probe already matched)
  │    every row × testDerankingFactor 0.7 if it lives in test code
  │
  ├─ rank(): dedup by id (first phase wins) → drop score < minScore (0.25)
  │          → sort by phase, score desc, field, role, source status, artifactId
  │
  ├─ [E] BM25 suppression: no EXACT/PROBE anchor → drop BM25 code rows with no genuine token support,
  │       cap surviving BM25 rows to HEURISTIC; anchor present → only cap BM25 rows to HEURISTIC;
  │       roleDemote moves message-bundle rows to the end
  │       (recallFloor, opt-in: never empty when lexical evidence existed)
  │
  ├─ [F] graph appendix (served default ON): seeds = top 15 pre-kind-filter rows + priority seeds
  │       from subject resolution; 1 reverse hop over typed links; ≤ 5 per seed, ≤ 25 total (+ ≤ 10 promoted lexical neighbours, 473),
  │       edge confidence ≥ 0.55; neighbours pass the same kind / module / test-scope filters;
  │       tie-break subject-coupling; placement reserved-budget; window additive
  │
  ├─ [E] consumer filters: phaseFilter (exclude phases), minConfidence (floor)
  │
  └─ [G] page: default 30 rows; byte budget; advisory hints shed before any row is shed
```

The two properties that make the rest composable:

1. **Phase order is an invariant.** A text score can never outrank an identity match, so every
   lexical heuristic can be tuned inside its own tier without reasoning about the others.
2. **Graph rows are an appendix, not a blend.** Lexical and graph scores were never calibrated
   against each other, so ER merges by *position*, never by score.

---

## 4. Technique catalog

### A. Corpus coverage — fix these before tuning anything

#### T1. Source-root recovery from `package` declarations

| | |
|---|---|
| **What** | Find every Java source root, including non-Maven layouts (`src/core/`, `lucene/<module>/src/java/`), by reading each file's `package` declaration and deriving the root that makes the path match it. |
| **How** | Additive: after conventional roots resolve, recover a root for any `.java` file not already under a resolved root. For a file declaring `package a.b.c;`, the root is its directory minus the trailing `a/b/c` — **only if the directory actually ends with those segments** (otherwise a misplaced file would invent a root above the project). Roots are derived only from files the scan visited, so refused subtrees (`build/`, `target/`, hidden, symlink escapes) cannot re-enter. No threshold — an earlier version gated recovery on "no roots resolved at all" and was wrong on the very repo it was written for, because two fixture directories resolved conventionally. |
| **Evidence** | SWE-bench: lombok completeness 0.0022 → 0.5823 (12 → 17,999 artifacts); lucene 0.0020 → 0.9183 (190 → 82,048). ER R@10 **0.186 → 0.331**, ER-code 0.256 → 0.401. ER vs NONE went from 5–0 (p = 0.0625, not significant) to 16–0. A controlled 2×2 (same 252 files, only the directory changed) showed the build file is irrelevant and the directory layout decisive. |
| **Pros** | Largest single fix measured; no ranking change; a control repo (druid) recovers 0 roots. |
| **Cons** | Fixes the artifact side only; the failure was *silent* — the index reported `ok: true, freshness: FRESH` over an empty graph. |
| **ER default** | ON (part of source-root auto-detection). |
| **Transfer** | `ADOPT`. Also add a loud diagnostic when `matchedFileCount ≫ 0` but `artifactCount ≈ 0` — ER still lacks it. |

#### T2. Segment-wise test-code classification

| | |
|---|---|
| **What** | Decide whether a file is test code by matching *path segments* against a test-segment set, guarded by a source-root set, instead of five literal Maven/Gradle fragments. |
| **How** | Case-insensitive segment match against `test, tests, testfixtures, integrationtest, integrationtests, test-resources, testresources`; a test segment that appears *below* a source-root segment (`java`, `main`) is a production package literally named `test(s)` (lucene ships `…/src/java/…/internal/tests/…` as production), so it does not count. The final segment (the file name) never decides, so a production class may be called `TestHarness`. Segment comparison keeps `latest`, `contest`, `attestation` out. The same predicate stamps the index and filters queries, so deranking (T17) and scoping (T18) both depend on it. |
| **Evidence** | lombok: **1,386** test files had been classified production. Query `SuperBuilder`: gold `HandleSuperBuilder.java` rank **35 → 2**, Java candidates 68 → 7 — on the *default* scope, through deranking. SWE-bench ER-code-prod R@10 **0.547 → 0.624**; on title queries 0.710 → 0.780, and ER's lead over BM25 became significant for the first time (R@10 12 W–2 L–29 T, p = 0.0129). Blast radius measured *before* the change: 5 of 6 corpora byte-identical. |
| **Pros** | Improves the default path without any caller flag. |
| **Cons** | An unguarded segment rule reclassified 240 lucene production files — the guard is load-bearing. |
| **ER default** | ON (one predicate shared by index-time stamping and query-time filtering). |
| **Transfer** | `ADOPT`. Measure the reclassification count on every corpus before switching. |

### B. Tokenization and lexical matching

#### T3. Identifier-aware tokenization on the index side

| | |
|---|---|
| **What** | Split identifiers into parts at index time (`ContainerSearchService` → `container`, `search`, `service`) **and keep the original token**, so both `"container search"` and the exact name match. |
| **How** | Chain: `StandardTokenizer` → `WordDelimiterGraphFilter` with flags `GENERATE_WORD_PARTS \| GENERATE_NUMBER_PARTS \| SPLIT_ON_CASE_CHANGE \| SPLIT_ON_NUMERICS \| PRESERVE_ORIGINAL` (no catenation) → `FlattenGraphFilter` (index side only) → `LowerCaseFilter` → `RemoveDuplicatesTokenFilter`. The same chain without the flatten step analyzes queries. Applied only to the three analyzed BM25F fields (`headingText`, `bodyText`, `codeRefsText`) through a per-field wrapper; every other field keeps `StandardAnalyzer`. Identity fields (`id`, `name`, `searchableText`, keyword fields) stay on stock analysis so the EXACT/PROBE/CONTENT tiers do not move. The mode is **stamped into the index commit**; an index built under the other mode is refused with a re-index prompt rather than served under a mismatched analyzer. |
| **Evidence** | SWE-bench, same corpus and queries, only this setting changed: Hit@1 0.116 → 0.233, Hit@5 0.256 → **0.605**, R@5 0.248 → **0.510**, R@10 0.406 → 0.547, MRR 0.201 → 0.395. On the unscoped path: Hit@1 0.047 → 0.186, MRR 0.130 → 0.314. Moat: +111 % meanRecall@10. Vs Graphify: 14 W–1 L, p = 0.0010. |
| **Pros** | Largest *ranking* lever measured; no new code was needed once built. Index-size growth is modest on a large corpus: at 935,493 artifacts distinct terms **+0.11 %**, `bodyText` postings +61 %, on-disk **1.16×**. |
| **Cons** | Breaking for existing indexes (full rebuild). A part like `service` floods every `*Service` type — the moat control that "regressed" turned out to be a list-length artefact (§7), but part-dilution is real for very common parts. The flip broke 19 tests whose premise was whole-token matching; plan for re-pinning. Small-corpus probes of term growth do not extrapolate (+31 % predicted vs +0.11 % measured). |
| **ER default** | `identifier-aware` since 2026-09-04; `legacy` remains selectable per project. |
| **Transfer** | `ADOPT`. Do the splitting **index-side**; see T4 for why query-side alone fails. |

#### T4. Query-time camelCase expansion alone (the legacy approach)

| | |
|---|---|
| **What** | Expand the *query* into camel constituents (`containerSearch` → `container`, `search`) as extra `SHOULD` clauses. |
| **How** | Each camelCase query token is split into its constituents, and each constituent is added as an extra optional clause; the response reports which tokens matched and what was searched. |
| **Evidence** | It cannot make `"container search"` match `ContainerSearchService` when the index stores `containersearchservice` as one term — the constituents are terms the index never wrote. ER's own architecture notes claimed it did until the identifier-aware work measured otherwise. (Legacy mode still reaches partial matches through the probe tier's constituent wildcards.) |
| **Pros** | No re-index. |
| **Cons** | Mostly inert on the BM25 tier. |
| **ER default** | Used only under `legacy` tokenization. |
| **Transfer** | `AVOID` as a substitute for T3. |

#### T5. BM25F field weighting

| | |
|---|---|
| **What** | Score headings, code references and body prose as separate weighted fields inside the BM25 tier. |
| **How** | Each issued token is fanned across `heading` (boost **3.0**), `codeRefs` (**1.5**), `body` (**1.0**), all `SHOULD`; `searchableText` is deliberately *not* queried because `body` holds the same string and would double-count. Default `BM25Similarity` (Lucene's k1 = 1.2, b = 0.75); weights are query-time boosts, profile-overridable. Each BM25 score is divided by the query's top BM25 score, so BM25 rows land in (0, 1] — which is why phase, not score, must decide order across tiers. |
| **Evidence** | Correct by construction for documentation artifacts. On an all-Java corpus `headingText` / `codeRefsText` carry df = 0 for the moat query tokens, so the weighting is inert there. |
| **Pros** | Cheap; makes doc headings outrank incidental mentions. |
| **Cons** | Only helps where the fields are populated; did not stop doc sections outranking code on prose queries (T24). |
| **ER default** | ON. |
| **Transfer** | `ADOPT-IF` you index documentation alongside code. |

#### T6. Affix-stripped domain-core matching

| | |
|---|---|
| **What** | A plain domain word (`organization`) strongly matches a framework-affixed type (`IbatisOrganizationDao`). |
| **How** | Strip configured prefixes (`abstract, base, default, generic, simple`) and suffixes (`impl, dao, repository, service, controller, manager, provider, factory, bean, entity, dto, vo`) from camel constituents; if the query's domain core ⊆ the name's domain core, emit a PROBE row at **0.95** (below exact 1.0, above contains 0.85). A would-empty guard keeps literal tokens for all-affix names. Custom lists *replace* defaults. |
| **Evidence** | Targeted fix with an acceptance golden. A later proposal to *derank* by affix was measured: **0 of 121** top-5 SWE-bench results matched only through an affix constituent, so deranking would have corrected nothing. |
| **Pros** | Additive — never demotes a pre-existing match. |
| **Cons** | The default list is Java-OO-specific. |
| **ER default** | ON (matching only). |
| **Transfer** | `ADOPT-IF` your corpus uses layered naming. `AVOID` affix-based deranking. |

#### T7. Structured content tokens (CONTENT tier)

| | |
|---|---|
| **What** | A query token that exactly equals a plugin-declared content term (a Liquibase table name such as `concept_class`) yields a deterministic CONTENT match at 1.0 instead of falling to BM25. |
| **How** | Plugins declare content tokens; the tier sits between PROBE and BM25; inside the tier, `DEFINES` sorts before `REFERENCES`, primary changesets before generated snapshots. |
| **Evidence** | Acceptance goldens per feature; no aggregate benchmark (Bench4BL gold is Java only). |
| **Pros** | Gives non-code artifacts the same exact-match dignity code has. |
| **Cons** | Raises volume; needed two follow-ups for in-tier ordering. |
| **ER default** | ON. |
| **Transfer** | `ADOPT-IF` you index schema/config artifacts. |

### C. Phased deterministic ranking

#### T8. Strict phase order

| | |
|---|---|
| **What** | `EXACT > PROBE > CONTENT > BM25 > GRAPH`; a row's phase is compared before its score. |
| **How** | One comparator: phase, then normalized score desc, then matched-field order (`id` before `name` …), then content role and source status, then `artifactId` as the terminal tie-break. An artifact found by several tiers is deduplicated *after* sorting, so it keeps its best-ordered row (highest phase, then highest score). Rows below `minScore` (0.25) are then dropped. |
| **Evidence** | Structural. The cost: a row carries **one** phase assigned by dedup, so lane attribution is destroyed at fusion — no later serialization can tell you which lanes found it. |
| **Pros** | Predictable; each tier is tunable in isolation; deterministic output enables byte-identity goldens. |
| **Cons** | Rank fusion across tiers is impossible by design; lane-level ablation needs separate arms. |
| **ER default** | ON (invariant). |
| **Transfer** | `ADOPT`. Keep a total order ending in a stable id. |

#### T9. Identifier probe with indexed candidate generation

| | |
|---|---|
| **What** | A deterministic name probe with three tiers — exact name/qualified name **1.0**, affix domain-core **0.95**, contains **0.85** — over candidates generated by an indexed superset query. |
| **How** | The query is normalized by trimming and lower-casing; names are compared in the same normalized form. Candidate query is a *provable superset* of what the per-document predicate accepts, so output is byte-identical to a full scan at O(matching docs) cost. |
| **Evidence** | Byte-identical goldens; latency win only. |
| **Pros** | Fast and exact. |
| **Cons** | Superset proof must be maintained whenever the predicate changes ("golden churn ⇒ stop"). |
| **ER default** | ON. |
| **Transfer** | `ADOPT`. |

#### T10. Multi-token structural probe with a type/member ladder

| | |
|---|---|
| **What** | For queries of ≥ 2 tokens (`PatientServiceImpl savePatient`), score the first token against the candidate's *type* and the last against its *member name*, so the intended implementation wins instead of tying with every same-named method. |
| **How** | Type tier bands EXACT 0.95 / PREFIX 0.85 / CONTAINS 0.75 / SUBSTRING 0.65 / SPLIT-ONLY 0.55, plus a member offset ≤ 0.03 (EXACT 0.030, PREFIX 0.020, CONTAINS 0.010). Bands never overlap, all sit below exact 1.0 and above `minScore` 0.25 even after test deranking (×0.7). The probe also joins test-class context to members (compound test queries). When it matches, the free BM25 tier is skipped. |
| **Evidence** | Fixed a flat-0.9 tie that put the intended implementation *last*; named-query goldens. |
| **Pros** | Precise for "Type member" queries, which agents issue constantly. |
| **Cons** | First-token-is-type is a heuristic; prose queries do not benefit. |
| **ER default** | ON. |
| **Transfer** | `ADOPT`. |

#### T11. Required tokens match name or qualified name

| | |
|---|---|
| **What** | `requiredTokens` stay AND across tokens, but one token is satisfied by the artifact's name *or* qualified name — the same surface the plain search matched. |
| **Evidence** | `search PatientServiceImpl savePatient` with both required had returned nothing while the plain search found the method. |
| **Transfer** | `ADOPT` — make every filter's matching surface equal to the ranker's. |

### D. Query shaping

#### T12. Verbose-query guard: first line + extracted identifiers

| | |
|---|---|
| **What** | When a caller pastes a whole bug report, search for the report's first line plus the identifiers in it, instead of the full text. |
| **How** | Fires above **1,000 code points** (`THRESHOLD`). Executed query = first line (≤ **500** code points, `TITLE_BUDGET`) + up to **40** identifier terms (`MAX_TERMS`), total ≤ 1,000 (`OUTPUT_CAP`). Placed at the single entry point both MCP and CLI cross, *above* the cursor fingerprint (paging continues the same executed text) and above suppression, seeding and hints (so every diagnostic describes the query that ran). `queryMode: verbatim` disables it per call. The response reports a `queryReduction` block (mode, reason, executed query, original length); it is *absent* when nothing happened.<br><br>Algorithm: (1) blank, `verbatim`, or ≤ 1,000 code points → unchanged. (2) *first line* = text up to the first line separator (`\n \r \v \f U+0085 U+2028 U+2029`), stripped, capped to 500 code points. (3) *terms* = the extractor's output over the **whole** text (T13). (4) executed query = first line + `' '` + terms joined by spaces, capped to 1,000 code points. (5) If that holds no letter or digit, fall back to the first 500 code points of the text, re-anchored at its first letter or digit. Every cap cuts at the last whitespace inside the window, never mid-token. |
| **Evidence** | Gate population (299 Bench4BL instances, 131 versions, 10 subjects; the guard fires on 129 of them): **+0.0659** R@10, 30 W / 7 L, p = 1.9e-04, CI [+0.034, +0.099]; blank rows 11 → 0; cost 344 µs mean (< 0.2 % of search latency). Full corpus (`full-002`, 2,459 fired bugs): **+0.0363** [+0.0231, +0.0494]. It is two opposite effects: on the 739 fired bugs verbatim search missed, **+0.243** (226 better, 0 worse); on the 1,720 it already found, **−0.053** (93 better, 191 worse). Threshold chosen from the effect's own distribution: win share 0.57–0.60 at 500–1,000 chars, 0.75 above 1,000, 0.94 above 3,000. |
| **Pros** | Closes three failure modes on one input dimension at once: envelope growth (~3.5 bytes per query char), Lucene automaton/clause blow-up, and ranking dilution. Neither half (title alone, identifiers alone) clears the gate on its own; the combination does. |
| **Cons** | Real damage on reports verbatim search already handled. A slice over-stated the full-corpus effect 2× (§7). |
| **ER default** | ON (`queryMode: auto`). |
| **Transfer** | `ADOPT`. Report it as rescue + damage, never as a single delta. |

#### T13. Identifier extractor — recogniser order is a contract

| | |
|---|---|
| **What** | The extractor that feeds T12 runs recognisers in **descending precision**: FQN tail → `*.java` file name → underscore identifier → call receiver (`foo.bar(`) → camelCase → capitalised `TypeName`. |
| **How** | Two caps have two tails: the output cap truncates the *last terms*, the term-count cap silences the *last recogniser to run*. `TypeName` matches every capitalised English word (`Yesterday`, `However`), so it runs **last**. Terms shorter than 3 code points are dropped; dedup is case-insensitive and keeps the first spelling seen; extraction stops at 40 terms. |

Recognisers, in run order (Java regex syntax; the captured group is the term):

| # | Recogniser | Pattern | Emits |
|--:|---|---|---|
| 1 | FQN | `\b((?:\p{Ll}[\p{L}\p{N}_]*\.){2,}\p{Lu}[\p{L}\p{N}_]*)\b` | the simple class name after the last `.` (`org.foo.bar.Baz` → `Baz`) |
| 2 | Java file | `\b([\p{L}\p{N}_$]+)\.java\b` | the file stem (`Gson.java` → `Gson`) |
| 3 | Underscore | `\b([\p{L}\p{N}]+(?:_[\p{L}\p{N}]+)+)\b` | `MAX_SIZE`, `snake_case_name` |
| 4 | Called method | `\.(\p{Ll}[\p{L}\p{N}_]*)\s*\(` | `toJson` from `gson.toJson(` |
| 5 | lowerCamel | `\b(?>(\p{Ll}[\p{L}\p{N}]*(?:\p{Lu}[\p{L}\p{N}]*)+))\b` | `savePatient` |
| 6 | TypeName | `\b(\p{Lu}[\p{L}\p{N}]*)\b` | `PatientService` (and, unavoidably, `However`) |

Stoplist (case-insensitive): `the and for with this that from have has been not you your are was were
will can could should would about into over under after before when while then than exception
error string object integer boolean list map set test java org com please thanks hello steps expected
actual version description summary environment attachment comment issue bug fix fixed patch reproduce`.

| | |
|---|---|
| **Evidence** | Fixing three residuals (underscore identifiers extracted to nothing; sentence-openers consuming the 40-term budget; mid-identifier truncation) was a measured null on ranking: Δ R@10 +0.0015, CI [−0.0029, +0.0062]. It is a correctness fix, not a lever. |
| **Transfer** | `ADOPT` the ordering rule and the Java-vocabulary stoplist with T12. |

#### T14. Bound query construction by the engine's refusal, not by length

| | |
|---|---|
| **What** | Every place where Lucene clause count or automaton size grows with the query catches the engine's own refusal (`TooComplexToDeterminize`, `maxClauseCount`) and retries with the largest accepted prefix of the issued terms. |
| **How** | Caps are per builder **and** re-checked on the *combined* query with filters (a disjunction that is the only `MUST` is inlined beside `FILTER` clauses at rewrite). A required-clause set is never partially applied — a sub-search is skipped whole, because dropping part of a `MUST` widens the query while rows still claim every token matched. Each bound emits a `query_bound.*` diagnostic. A hard ceiling of **25,000** code points refuses (never truncates) before any of this. |
| **Evidence** | 134 distinct failing queries all recover; 18 of 344 long benchmark rows refused at rewrite were recovered by the combined-query check. Length is a bad proxy: 315 identical characters throw where 6,167 of prose do not. |
| **Transfer** | `ADOPT`. Never raise `maxClauseCount` as the fix — it moves the wall. |

#### T15. Query framing: full report vs title

| | |
|---|---|
| **What** | Which text to send: the whole report, the title, or both. |
| **Evidence** | **The two benchmarks disagree, and the large one is right for the common case.** SWE-bench (n = 43, pre-guard): title queries lifted ER-code-prod R@10 0.547 → 0.710 and made BM25 *worse* at Hit@1 (0.419 → 0.256) — "a long body is evidence to a bag-of-words scorer and noise to a phased matcher". Bench4BL (n = 6,168, pre-guard): title-only is **worse on 90 %** of bugs (−0.047); the whole apparent win came from 628 bugs where ER returned *nothing* on the full report (0.000 vs 0.4325 on the title). At `full-002`, with the guard on, full report beats title: 0.655 vs 0.598. An oracle `max(A, T)` was worth +0.102 on `full-001`; "A, falling back to T when A is blank" realised 0.6427 vs 0.6044. |
| **Transfer** | `AVOID` telling callers to send titles only. Fix the retriever so long queries degrade instead of emptying (T12, T14). |

#### T16. Multi-query rank fusion (RRF)

| | |
|---|---|
| **What** | Run full-report, title and identifiers as three searches and fuse with reciprocal rank fusion. |
| **Evidence** | `T_ID → RRF(A, T, ID)`: +0.0331, p = 0.041, CI [+0.010, +0.059] on the corrected harness (was p = 0.058 before a harness fix). Costs **3 calls, 2.9× tokens (46,125 vs 15,761), 3.9× latency**. `RRF(T, ID)` vs concatenated `T_ID`: +0.011, p = 0.85 — concatenation is as good as fusion at half the cost. Fusion does not rescue blank rows: an empty list contributes nothing. |
| **ER default** | Not shipped; deferred. |
| **Transfer** | `MEASURE-FIRST`. Concatenate before you fuse. |

### E. Noise and precision controls

#### T17. Test-code deranking

| | |
|---|---|
| **What** | Multiply the score of any row in test code by a factor. |
| **How** | `testDerankingFactor` **0.7**, profile-configurable in [0, 1]; applied in every lexical tier before sorting. Depends on T2 for what "test code" means. |
| **Evidence** | Its effect on lombok only appeared once T2 classified lombok's tests correctly (rank 35 → 2 on the default path). |
| **Pros** | Soft: tests remain reachable for "what tests X" queries. |
| **Cons** | Only as good as the test classification under it (T2): lombok's tests were never deranked until T2 recognised them. |
| **ER default** | ON (0.7). |
| **Transfer** | `ADOPT`. |

#### T18. Production scoping (`testScope=PROD` + `pathFilter=**/*.java`)

| | |
|---|---|
| **What** | Two non-scoring filters: exclude test code, and restrict to Java source paths. |
| **How** | Filters, never ranking: `testScope` ∈ {ANY, PROD, TEST}; `pathFilter` globs over the stored source location. Since 2026-09-04 the graph appendix honours `testScope` too, applied **before** the per-seed quota so a rejected neighbour does not consume a slot. |
| **Evidence** | Bench4BL: **+0.0272** R@10 [+0.0229, +0.0316], 376 better / 61 worse, 4–6 % fewer tokens, largest on INDIRECT (+0.039). SWE-bench: path scoping alone R@10 0.446 → 0.523. On gson, applying `testScope=PROD` to the appendix moved the gold files to ranks 1–2 (hit@1 0 → 1, MRR 0.5 → 1.0). |
| **Pros** | Large, cheap, honest. |
| **Cons** | Bench4BL can only see the gain side (gold excludes tests and non-Java); the two switches are unattributed. A caller who wanted a test, config or doc loses it. |
| **ER default** | OFF (served default is `ANY`, no path filter). Whether to change that is open, because Bench4BL cannot see the cost side. |
| **Transfer** | `ADOPT-IF` the agent's intent is production code (bug localization, implementation lookup). Expose it as an explicit flag. |

#### T19. Suppress unsupported BM25-only rows

| | |
|---|---|
| **What** | When the candidate list has no EXACT or PROBE anchor, drop BM25 rows with no genuine query-token support, so a nonsense or wrong-kind query returns zero rows instead of confident noise. |
| **How** | Runs on the ranked list. If any row is EXACT or PROBE → go to T20 instead. Otherwise: *distinctive query tokens* = the query's camel/separator constituents of length ≥ 2, minus a generic set (`get, set, is, has, method, name, class, type, value, id`). A BM25 row is *supported* iff one of those tokens equals a constituent of the row's simple name or simple qualified name, split by the same splitter (so the check is self-consistent whatever the index holds). Non-BM25 rows (CONTENT, GRAPH) always pass. Only code kinds (`java.*`, `test.*`) can be dropped; config, SQL and doc kinds are matched on real content and never suppressed. Every surviving BM25 row is capped to `HEURISTIC`. `includeFuzzyMatches` keeps all BM25 rows (still capped). |
| **Evidence** | Negative-control goldens; refined against standing negative-control probes. |
| **Pros** | "Nothing" is the right answer to a non-existent identifier; confident noise is worse. |
| **Cons** | Can empty a result that had weak but real lexical evidence → see T21. |
| **ER default** | ON. |
| **Transfer** | `ADOPT`. |

#### T20. Confidence capping when an anchor exists

| | |
|---|---|
| **What** | When an EXACT or PROBE row coexists with BM25 rows, cap those BM25 rows' reported confidence to `HEURISTIC` (no drop, no reorder, no score change). Pair with consumer filters applied last: `phaseFilter` (a set of phases to exclude) then `minConfidence` (drop rows whose confidence weight is below the named level). |
| **Evidence** | Makes the confidence model load-bearing; no ranking delta claimed. |
| **Transfer** | `ADOPT` if your consumers read confidence. |

#### T21. Recall floor

| | |
|---|---|
| **What** | When T19 would drop the whole set, keep the suppressed rows capped to `HEURISTIC` instead of returning empty. |
| **ER default** | OFF (`recallFloor`). |
| **Transfer** | `ADOPT-IF` your agents treat an empty page as "does not exist" (an empty page misleads them more than a weak one). |

#### T22. Role demoter for message bundles

| | |
|---|---|
| **What** | `config.property` rows whose role is `message-bundle` (i18n keys) are capped and sunk below higher-value co-matches — never excluded. |
| **How** | Runs after T19–T21. If at least one non-bundle row is EXACT or PROBE, or has confidence above `HEURISTIC`, move every message-bundle row (stable order) to the end of the list and cap it to `HEURISTIC`; otherwise change nothing. The `role` is assigned at extraction time from the properties file's provenance. |
| **Evidence** | Motivated by an agent A/B on the OpenCMS codebase where a "find the SQL query properties" task scored 0 of 4 because i18n message keys buried the real configuration; acceptance goldens, no aggregate benchmark. |
| **ER default** | ON (`roleDemote`). |
| **Transfer** | `ADOPT-IF` you index i18n bundles alongside configuration. |

#### T23. Member rollup

| | |
|---|---|
| **What** | When a type and its members all match, nest the member rows under the type (bounded children) instead of N sibling rows that saturate the page. |
| **ER default** | OFF (`collapseMembers`) — riskiest flip of its batch; no benchmark claim. |
| **Transfer** | `MEASURE-FIRST`. |

#### T24. Documentation outranking code on prose queries (a problem, with a measured mitigation)

| | |
|---|---|
| **What** | On a prose bug report, BM25 favours prose artifacts: README/CHANGELOG sections ranked above the right code. |
| **Evidence** | gson: raw top-10 was *entirely* markdown (36 of 60 results were doc sections; 50 native results yielded 3 Java files); normalized to `.java` paths, both gold files sat at ranks 1–2. On an early full-text SWE-bench run, ER Hit@1 was 0.070 on the Java-normalized list and **0.000** on the native list. Giving the BM25 baseline the same docs did **not** harm it (R@10 0.593 → 0.622) — the defect is ER's *ranking* of docs, not their presence. `--kind java.method` as a fix moved one gold file up and dropped the other. |
| **Mitigation measured** | Path scoping to code (T18) — R@10 0.446 → 0.523. |
| **Transfer** | `AVOID` removing docs from the index. Derank or scope doc kinds for code-localization intents. Always score both a native and a code-normalized list. |

### F. Graph-aware retrieval

All of F requires a typed link graph (calls, implements/overrides/extends, tests/covers, injects,
route → handler). The appendix is the only place graph structure moves search results.

#### T25. The graph appendix

| | |
|---|---|
| **What** | After lexical ranking, take the top lexical rows as seeds, walk **one reverse hop** over typed links, and append the neighbours as `GRAPH` rows after the lexical block. |
| **How** | `MAX_SEEDS` 15, `MAX_HOPS` 1, `MAX_PER_SEED` 5 (a hub-volume guard), `MAX_INJECTED` 25, minimum edge confidence 0.55; neighbour score = seed score × confidence weight. The followed link types are a frozen set: `calls`, `tests`, `injects`, the HTTP/route `handled_by` family, `invokes_service` and `bean.backs_action`; documentation references and other high-fan-out, low-signal edges are not followed. Confidence weights: `EXACT` / `MANUAL` 1.0, `INFERRED` 0.85, `HEURISTIC` 0.55. Stage order is binding: edge-confidence floor → drop dangling edges → active kind / module / test-scope filter → score → per-seed quota → multi-seed dedup (a neighbour reached from several seeds keeps its highest-score row; ties go to the seed whose id sorts first) → drop neighbours already in the lexical list → global cap **last**, so filtered or duplicate rows never consume a slot. Each row carries a provenance record (seed id, seed score, real edge type, real confidence). **Seeds come from the pre-kind-filter candidate set, and neighbours pass the active kind filter** — the first version seeded after the filter, which stripped the named subject (a method) from a `kindFilter=test.junit.method` query and produced zero lift. |
| **Evidence** | Moat: +0.0724 meanRecall at every K with zero control-precision regression (first version). Once member seeding, placement and tie-break (T28–T30) had landed, the posture decision measured meanRecall 0.0727 / 0.0764 / 0.0955 → 0.2094 / 0.2882 / 0.3435 at K = 5 / 10 / 25 — **2.88× / 3.77× / 3.60×** — with sign-test wins 26 W / 0 L, 29 W / 0 L, 33 W / 1 L and byte-identical control summaries. Set-valued: **+249** gold labels at K = 25 and **−5**, and 5 of 6 losses were invisible to hit counts. On bug localization it is small: 5.3 % of ER hits on Bench4BL. |
| **Pros** | Answers what text cannot: callers, covering tests, implementers. The walk is cheap — profiling found **zero** samples in the graph walk; the latency that blocked the default flip was a probe re-analysing stored documents (fixed: p95 271 → 152 ms). |
| **Cons** | ER's walk is reverse-only, so it answers "what depends on X" and "what tests X", not "what X needs" — on SWE-bench 72 of 94 appendix rows were tests. Two shipped defects hid it entirely: graph rows carried no structured location (so file-level scorers dropped all of them), and scope filters did not apply to them (T18). |
| **ER default** | ON at the served surfaces since 2026-08-08 (the internal record default is still `false`). |
| **Transfer** | `ADOPT-IF` the intent is relational. Gate it by intent or scope for bug localization. Keep it an appendix — §6. |

#### T26. Inheritance expansion

| | |
|---|---|
| **What** | A sibling switch that walks reverse `implements` / `overrides` / `extends` so an interface query reaches concrete implementations. |
| **Evidence** | Mechanism and safety goldens; recall A/B deferred (corpus absent at ship). |
| **ER default** | OFF (`implExpand`). Kept separate from T25 so the two lifts stay attributable. |
| **Transfer** | `MEASURE-FIRST`. |

#### T27. Subject seeding

| | |
|---|---|
| **What** | Resolve identifier-shaped query tokens to artifacts **by name** (independent of BM25) and inject them as *priority seeds* retained ahead of the 15-seed slice, so a subject that BM25 buried still drives the walk. |
| **How** | Split the query on whitespace; a token is *subject-shaped* only if it contains an ASCII uppercase letter, a `.` or a `#` (all-lowercase and snake_case tokens are ignored). Resolve each by exact name through the name → id resolver (T34). A token seeds only if it resolves uniquely or to at most 5 candidates with nothing omitted (distinctiveness cap); at most 5 subject seeds per query, ordered by resolution confidence then id, deduplicated by id. Every rejected token is recorded with a reason (`UNRESOLVED`, `NON_DISTINCTIVE`, `AGGREGATE_TRUNCATED`). No-op unless T25 or T26 is on — and it must not open the expansion gate by itself, or a no-op trips a spurious "expansion empty" diagnostic and breaks byte-identity. Priority seeds are a separate argument, never appended to the lexical seed list (which would truncate the buried subject). |
| **Evidence** | Moat meanRecall@25 0.2205 → **0.3131** (+42 %) with control precision byte-identical. Default flip certified at **13 W / 0 L / 42 T, p = 0.00012** at K = 5; the *covers* family went **0.1558 → 0.9477** meanRecall@25 and four queries that returned nothing returned their full covering set. Cost p95 153 → 162 ms (ratio 1.06). |
| **Pros** | Fixes multi-word queries where intent tokens (`tests`, `callers`) dominate BM25. |
| **Cons** | A resolved *type* cannot reach callers of its *methods* in one hop (callers link to methods) → T28. |
| **ER default** | ON at served surfaces since 2026-08-11. |
| **Transfer** | `ADOPT` with T25. |

#### T28. Member seeding

| | |
|---|---|
| **What** | Also seed the resolved type's declared methods and constructors, so one reverse `calls` hop reaches method callers. |
| **How** | Follow `declares` links from each type subject to `java.method` / `java.constructor` members; keep at most 10 per subject and 25 in total, ordered by in-scope reverse-edge degree desc, then id. No-op unless subject seeding and expansion are both on. |
| **Evidence** | Reachability census: **100 %** of ground-truth callers reachable from members vs 0–13 % from the type alone. But the sign test returned 0 W / 0 L / 55 T, and one query failed because an equal-score cap degenerated to alphabetical selection (→ T30). Shipped uncertified by maintainer decision. |
| **ER default** | OFF (`memberSeed`). |
| **Transfer** | `MEASURE-FIRST`; needs T30 to pay. |

#### T29. Appendix placement (reserved budget)

| | |
|---|---|
| **What** | Decide *where* graph rows sit: after the first `offset` lexical rows, a reserved budget of graph rows, then the rest — instead of after the entire lexical list. |
| **How** | `OFFSET` 10, `BUDGET` 10 (chosen so they fill a 20-row page exactly). For a page of `maxResults` rows: effective budget = 0 if `maxResults ≤ 1`, else `min(10, maxResults − 1)`; effective offset = `min(10, maxResults − budget)` — the offset shrinks first, because reachability is the point. Rows are merged by position; no scores are compared. The alternative `trailing` (all graph rows after all lexical rows) stays selectable. |
| **Evidence** | With trailing placement, `PatientService callers`' correct, EXACT-confidence callers sat at ranks **175–179** against a 20-row window, and 23 of 55 moat rows could not show *any* appendix improvement at K = 25. Reserved budget: meanRecall@25 **0.2906 → 0.3926**, sign test passing at every depth. |
| **ER default** | `reserved-budget` whenever expansion is on. |
| **Transfer** | `ADOPT` with T25 — an appendix nobody can see is a null result, not a negative one. |

#### T30. Subject-coupling tie-break for bounded selections

| | |
|---|---|
| **What** | When candidate scores tie (an EXACT subject × EXACT edges → every candidate scores 1.0), order by `score desc → coupling degree desc → id asc` instead of `score desc → id asc`. Feature 528 inserts one step before the id: at equal score and coupling, a candidate reached through a plugin-declared appendix follow ranks first, so the id's kind prefix no longer decides (every `jaxrs.endpoint:` row used to lose to every `java.` row). |
| **How** | *Coupling degree* of a candidate = the number of distinct (seed, edge type) pairs through which **this query's** seeds reach it — query-relative, not the candidate's global in-degree (which would return the corpus's most-called classes for every query). A caller touching six members of the subject outranks one calling a single utility once. Two passes: collect every qualifying candidate and count its degree, then select — counting during selection would rank a candidate low *because* it had already been cut. When every degree is 1 and no candidate is a plugin-declared appendix follow (528), the rule reproduces the alphabetical one exactly. |
| **Evidence** | On one roster query (callers of a service type), 295 distinct callers tied and 25 were drawn **by name**, none of the 10 ground-truth callers among them. After: meanRecall@25 0.3903 → 0.3937; sign test `INSUFFICIENT_EVIDENCE` (best depth 3 W / 1 L / 51 T, p = 0.3125); no depth failed. |
| **ER default** | `subject-coupling`. |
| **Transfer** | `ADOPT` the principle: any bounded selection on a score plateau needs a meaningful second key. |

#### T31. Additive appendix window

| | |
|---|---|
| **What** | Graph rows are *added* to the page rather than taken out of `maxResults`, so turning expansion on can never evict a lexical row the off-posture would have served. |
| **How** | After placement merges the two blocks, scan forward from the page offset and cut immediately after the `maxResults`-th **non-appendix** row (or at the end). The page therefore always holds exactly the lexical rows the expansion-off page would hold, plus whatever graph rows fall between them. Paging cursors count non-appendix rows. |
| **Evidence** | Gold lost vs expansion-off: **0** at every depth where the reserved window lost 5; first-K rows identical on 100 % of queries; p95 ratio 1.044 / 0.990 / 1.028 at K = 5 / 10 / 25; mean bytes ×1.13–1.30. |
| **Cons** | A page may exceed `maxResults` by up to the appendix size (≤ 25, plus up to 10 rows feature 473 promoted out of the lexical block). |
| **ER default** | `additive`. |
| **Transfer** | `ADOPT` — it converts expansion from a trade into a pure gain. |

### G. Page and response shaping

#### T32. Default page size chosen by a pre-registered rule

| | |
|---|---|
| **What** | Serve **30** rows when the caller omits `maxResults`. |
| **Evidence** | Single-page recall@10 loss vs a 100-row page: 0.020 / 0.014 / **0.007** / 0.003 at 20 / 25 / 30 / 40 rows (n = 1,000). Rule: smallest K with loss < 0.01 and CI excluding ≥ 0.02. On Bench4BL, at a 4,000-token budget ER kept **95 %** of its recall. |
| **Transfer** | `ADOPT` the method, not the number. |

#### T33. Byte budgets must never turn a large result into zero rows

| | |
|---|---|
| **What** | A response over its byte budget must shed advisory content first, then rows from the tail — never the whole payload, and never by moving rows to a different JSON shape. |
| **Evidence** | Over 65,536 bytes ER returned `{result: {data: [...]}, truncated: true}` instead of `{data: [...]}`; a client reading the documented key saw nothing. **429 of 6,403** benchmark rows scored 0 while ER had returned ~100 rows (upper-estimate rescore 0.6044 → 0.6608). Empty rate by query length: < 1k chars 0 % → ≥ 7k chars **100 %**. Separately, a page whose advisory hints alone exceeded the bound was served with zero rows; hints that echoed the raw query broke the budget on long verbatim queries. |
| **Transfer** | `ADOPT`: one response shape, rows trimmed from the tail, hints shed first and disclosed, nothing that echoes the raw query unbounded. |

### H. Agent-facing routing and honesty signals

These do not change ranking; they change what the agent does next, which changed outcomes in
agent runs.

| # | Technique | What | ER default | Transfer |
|---|---|---|---|---|
| T34 | **Name → id resolver** (`resolve_symbol`) | Map a symbol in any common form to a unique artifact id, or an honest candidate/none set; collapse class ↔ own-constructor twins. Lets the agent skip search when it already knows a name. | ON | `ADOPT` |
| T35 | **Separate filesystem text lane** (`search_source`) | Bounded grep-like search over all source files (XML, templates, CSS …) as its *own* tool, never merged into typed ranking. When its query looks like a composed code name, it returns one hint pointing to `resolve_symbol`. | ON | `ADOPT` — never fuse the text lane into typed ranking (§6) |
| T36 | **`queryGrounding`** | Present only when none of the query's distinctive tokens exists as an identifier in the index — "this name is not in the code". False-alarm rate 0/400 (Wilson [0, 0.0095]). | ON | `ADOPT` |
| T37 | **`bm25FalsePositiveRisk` / `rankExplanation`** | Per-row risk flag and an opt-in explanation of phase, matched fields and tokens. | risk ON, explanation opt-in | `ADOPT-IF` agents calibrate trust |
| T38 | **Context packets seed through the same suppression path** | `assemble_related_context` seeds from search; it now uses the same suppression as every other surface so a packet cannot anchor on a row search would drop. | ON | `ADOPT` — one ranking policy for every consumer |

### Other mechanisms in the pipeline (no measured ranking effect)

They matter for correctness, cost or agent workflow, and a re-implementation will need them.

| Mechanism | What it does | Note |
|---|---|---|
| **Structured filters** (`kindFilter`, `producer`, `requiredTokens`, `prohibitedTokens`, `testScope`, `pathFilter`, `module`) | Non-scoring Lucene `FILTER` clauses. | Invariant: a filter never changes the relative order of the rows it keeps. |
| **Cursor pagination** | `pageInfo.cursor` encodes a fingerprint of the result-defining inputs (executed query, filters, controls that changed the result) plus the offset; a mismatched replay is refused with a diagnostic rather than silently restarting. | The fingerprint must cover *only* result-defining inputs, or replaying a cursor fails to advance. |
| **Near-miss suggestions** | When `resolve_symbol` finds no exact name, a fuzzy name query (at most 2 edits, collector capped at 200 hits) returns candidates whose Damerau–Levenshtein distance is recomputed exactly, ordered by (distance, name, id). For a dotted type name (520), an exact read of the simple name is merged in, so the 200-hit cut cannot drop a same-name class, and rows at one distance are ordered first by the trailing, then the leading, qualified-name segments they share with the request. For a member name with an owner (521), such as `Type#member`, `pkg.Type#member` or `pkg.Type.member`, the same merged read compares each row's owner (its stored name before `#`, else before the last `.`) with the written owner instead. | Suggestions, never results. Recompute the distance with the metric the fuzzy query accepts against: the engine's score is a similarity, not a distance, and plain Levenshtein disagrees on transpositions (`OrderSevrice` → `OrderService` is 1 edit, not 2). |
| **Legacy table ids** | A legacy `db.table` id form is resolved to the canonical qualified table id as a single EXACT row. | Corpus-specific. |
| **Semantic-group expansion** | Opt-in widening of the appendix to plugin-declared link tiers (structural, cross-stack, data access, test). | OFF and deliberately absent from the agent schema: its named risk is harm and the instrument could register a loss on only 5 of 55 rows. |
| **Latency engineering** | Indexed probe candidates (T9), a cached index reader, serialize-once responses, and not re-analysing stored documents per probe term. | Took graph-on p95 from 271 to 152 ms with byte-identical output. 83% of the graph-on cost was the probe re-running the analyzer over whole stored documents; the graph walk itself measured zero samples. |
| **Index-mode stamp** | Tokenization mode and schema version are written into the index commit and checked at open. | The serving process must read the same profile the indexing process used. A defect once validated the stamp against the built-in default on the serve path, so an identifier-aware index was refused by every process except the one that wrote it. |

---

## 5. The cumulative ladder on one benchmark

SWE-bench Java, 43 tasks, ER-code-prod (code paths + production scope), recall@10:

| Step | Change | R@10 | Defect class |
|---|---|--:|---|
| 0 | As found | 0.256 | — |
| 1 | Source-root recovery (T1) | 0.406 | silent corpus blindness |
| 2 | Identifier-aware tokenization default (T3) | 0.547 | analyzer shape |
| 3 | Segment-wise test classification (T2, feeding T17/T18) | 0.624 | silent misclassification |
| 4 | Title queries instead of full body (T15 — *see the Bench4BL caveat*) | 0.780 | query dilution |

Two of the four were invisible until an earlier one was fixed. After step 3, on title queries, ER
beats the BM25 baseline significantly for the first time: R@10 12 W–2 L–29 T (p = 0.0129), MRR
24 W–9 L–10 T (p = 0.0135). The BM25 baseline itself (R@10 0.593) is the bar to beat on *any* new
corpus; a 40-line BM25 with camelCase splitting is a strong, cheap baseline (~1,690 tokens, ~56 ms
per query vs ER's ~11,540 tokens / ~2.5 s per CLI invocation on this benchmark).

A small structural signal worth a larger run: seeded expansion with identical seeds found indirect
gold Graphify missed (Indirect-Discovery@5 — recall@5 over gold files that neither the query
names nor the seeds belong to — 0.333 vs 0.000) returning **2 files against 79** — n = 9,
not conclusive.

---

## 6. Techniques measured and NOT adopted

| Technique | Why not | Evidence |
|---|---|---|
| **Blend graph and lexical rows by score** | The two score scales were never calibrated; ER merges by position only. | Design decision, held since the appendix first shipped. |
| **Trigram / literal-density leg inside BM25 ranking** | A low-precision leg degrades the fused list below the better single lane. | Identifier splitting's own gate failed at −0.40 precision@10 before diagnosis; literature (Bruch 2022 on fusion; CodeGrep 2026). Trigram as a *candidate generator* under EXACT/PROBE is still open. |
| **Always-on RRF hybrid fusion** | +0.033 for 3 calls and 2.9× tokens; concatenation equals fusion at half the cost. | T16. |
| **`minShouldMatch` to fix precision** | Cannot separate precision from recall here. | `ceil(k/2)` cut a query 34 → 11 rows, spent 4.4 % meanRecall, left the control at exactly 0.1000; `mm = k` took meanRecall@10 to 0. |
| **Affix-based deranking** | Would correct nothing. | 0 of 121 top-5 results matched through an affix alone. |
| **First-N-characters truncation (`HEAD500`)** | Worth nothing once a harness defect was fixed. | +0.0012, 24 W / 23 L, p = 1.0; cannot reach identifiers buried in a stack trace. |
| **Title-only queries as advice to callers** | Loses on 90 % of bugs. | T15. |
| **Excluding docs from the index** | Removes real coverage; the defect is ranking. | BM25 with the same docs is unharmed (R@10 0.622). |
| **Kind filter as a precision fix** | Drops gold. | `--kind java.method` lost one of two gold files; `java.class` lost both. |
| **Length-based query bounds** | Engine cost is content-dependent. | 315 identical chars throw; 6,167 chars of prose do not. |
| **Raising `maxClauseCount` / determinize limits** | Moves the wall instead of bounding work. | T14. |
| **Personalized PageRank over the graph** | Would *replace* a measured 2.9–3.8× bounded expansion; published best code-localization results use plain filtered neighbourhood expansion. | A 2026-08 literature review; left as a possible bounded challenger, not a default. |
| **Dense embeddings / learned sparse on the fact path** | Not shipped by policy (framework facts > lexical > summaries > embeddings > LLM guesses); the best permissive code-sparse models were licence-disqualified for an Apache-2.0 project. | Project policy; licence screen. |
| **Using index `completeness` as a retrieval-health signal** | It does not predict recall (flat to inverse). | Bench4BL `full-001`: completeness 0.7–0.8 → 0.688; = 1.0 → 0.555. |
| **Optimising the graph walk for latency** | It was never the cost. | Zero profiler samples; 82.9 % of the delta was the probe re-analysing stored documents. |

---

## 7. Measurement lessons

Each of these produced a plausible, wrong number in this programme before it was caught. They are
the most transferable part of this document.

1. **Ablate the baseline's advantages.** BM25 had camelCase splitting and ER did not; that alone
   was ~1/5 of BM25's lead (BM25 without it: MRR 0.483 → 0.389, Hit@1 0.419 → 0.302).
2. **Check what the metric is a function of before designing a remedy.** `precision@K =
   |GT ∩ topK| / |topK|` divides by rows *returned*. With single-label controls it measured list
   length: a control "lost" 0.40 with its label at rank 1 in both arms. Use per-label rank dominance,
   or `hits@K / K`.
3. **Count gold sets, not hit counts.** A count cannot see harm a gain offsets: expansion gained 249
   labels and lost 5, and 5 of 6 losses were invisible to counts.
4. **A row that cannot lose cannot measure harm.** If the baseline finds nothing for a query
   (`floor_pinned`), the query can only show gains; on the moat side 50 of 55 rows could not
   register a loss (floor-pinned, or unscorable because the baseline returned no rows). Report loss
   capacity alongside any verdict.
5. **Report guard-like effects as rescue and damage.** The query guard is +0.243 on 739 bugs and
   −0.053 on 1,720 — the net (+0.036) hides 191 regressions.
6. **Quote a slice's interval, not its point.** A 1,000-instance slice said +0.073 for the guard;
   the full corpus said +0.036; the slice's lower bound was right.
7. **Read the response shape the tool actually emits.** A truncated response moved its rows to a
   different key; the harness scored 429 non-empty pages as zero. Also, where the response hoists
   fields shared by every row into one defaults object, merge them back into each row before
   reading per-row fields.
8. **An empty answer from an unbound or empty index is not a retrieval result.** Byte-identity
   "proofs" that compared 264 empty `not-indexed` responses, and a capacity study run against a
   server with no index bound, both passed. Assert the index is bound *and* non-empty first.
9. **Score at every depth, with the rule fixed in advance.** Picking K after seeing results is a
   free parameter; ER runs the sign test at K = 5, 10, 25 with Bonferroni and takes the most
   cautious depth.
10. **Page size and probe depth are different knobs.** A single 100-row request truncated at ~70 rows
    on one corpus; depth must come from paging.
11. **Pin controls explicitly across binaries.** After a default flip, an omitted parameter means
    OFF on the old build and ON on the new one.
12. **Freeze provenance at run start.** Reading `git HEAD` per version relabelled 1,215 of 1,366
    indexes mid-run; fingerprint the jar.
13. **Verify fixes on the real repository, not only a synthetic fixture** — the source-root fix's
    first gate was wrong on the very repo it targeted.
14. **Small-corpus cost probes do not extrapolate.** Term growth +31 % on 1,169 synthetic docs vs
    +0.11 % at 935,493 real artifacts.

---

## 8. Open headroom

| Gap | Size | Notes |
|---|---|---|
| **INDIRECT bugs** (report names none of the fixed files) | 45.6 % of Bench4BL at recall@10 **0.444** vs 0.902 DIRECT; moved only +0.016 between runs | ER's graph step is reverse-only (callers, tests, implementers). Forward reach — *what does the named code use* — is untried in search. |
| **Prose queries rank docs above code** | Hit@1 lost entirely on native lists (T24) | Intent-aware doc deranking is unmeasured. |
| **Large multi-module corpora** | recall@10 0.856 below 250 files vs 0.437 at 3k–8k files (`full-001`; not re-derived on `full-002`) | Worst subjects are big multi-module projects. |
| **Stack traces** | Reports with a stack trace scored *lower* on full text than on title in `full-001`; an in-run check suggests this does not survive removing blank rows | ER has a stack-trace parser (`explain_stack_trace`) that the search path does not use. |
| **Served default scoping** | +0.027 available (T18) | Changing the default needs a benchmark that can see the cost side — Bench4BL's gold excludes tests and non-Java files, so it can only register the gain. |
| **Cost per result** | ER ~466 tokens per returned file vs Graphify ~78 | Precision per token, not recall, is ER's open competitive question against BM25. |

---

## 9. Porting recipe for a new project

Order matters: each step's effect was invisible until the previous one was in.

1. **Build the instruments first** (§2): a paired benchmark with exposure strata and clustered CIs; a
   small diagnostic set with a fairly configured BM25 baseline; negative controls; byte-identity
   goldens for anything meant to be behaviour-preserving.
2. **Make the corpus complete and correctly classified** — T1, T2, plus a loud
   "files matched, nothing extracted" diagnostic.
3. **Tokenize identifiers on the index side** — T3 (word-delimiter + preserve original; stamp the
   mode into the index; refuse a mismatch).
4. **Phased deterministic ranking** — T8–T11 with a total order ending in a stable id; BM25F (T5)
   if you index docs.
5. **Make long queries degrade, never empty** — T12–T14, and fix the response shape (T33).
6. **Precision controls** — T17 deranking, T19 suppression, T20 confidence cap; expose T18 scoping
   as an explicit flag and decide its default with a benchmark that can see both sides.
7. **Only then add graph expansion** — T25 with pre-filter seeding, T27 subject seeding, T29
   placement, T30 tie-break, T31 additive window, scope filters applied to graph rows, and a
   location on every graph row. Gate it by intent if bug localization is a primary use.
8. **Agent signals** — T34–T38.

Starting parameter values (ER's shipped defaults):

| Parameter | Value |
|---|---|
| BM25F boosts heading / codeRefs / body | 3.0 / 1.5 / 1.0 |
| Probe tiers exact / domain-core / contains | 1.0 / 0.95 / 0.85 |
| Type/member ladder bands | 0.95, 0.85, 0.75, 0.65, 0.55 + member offset ≤ 0.03 |
| `minScore` | 0.25 |
| Test deranking factor | 0.7 |
| Query guard threshold / output cap / first-line budget / max terms | 1,000 / 1,000 / 500 / 40 |
| Hard query ceiling | 25,000 code points (refuse) |
| Graph seeds / hops / per seed / total / min edge confidence | 15 / 1 / 5 / 25 / 0.55 |
| Subject seeds distinctiveness / aggregate cap | 5 / 5 |
| Default page size | 30 rows |

---

## 10. Provenance index

**Public sources** — enough to rebuild the instruments without ER:

| Instrument | Public source |
|---|---|
| Bench4BL / IQLoc | The "Extended Bench4BL" bug-localization dataset distributed with the IQLoc project (bug reports + fixed-file gold); subject source checked out at each version's upstream git tag. |
| SWE-bench Java | Hugging Face `SWE-bench/SWE-bench_Multilingual`, split `test`, filtered to the 43 rows whose patches touch `.java` files. |
| Moat roster | Queries and labels are ER-internal; the corpus is the open-source OpenMRS core repository. Rebuild the *shape* (§2.3), not the labels. |

**ER-internal sources** — for readers with access to the ER repository at the snapshot commit
`27ec6eb2e`. Nothing above depends on them, and paths may have moved since.

| Topic | Code | Evidence |
|---|---|---|
| Lexical tiers, ranking, bounds | `retrieval-index-lucene/.../LuceneArtifactSearch.java`, `MemberQueryRanker.java`, `SearchSettings.java`, `AffixStripper.java`, `QueryShapeBounds.java` | `specs/040`, `066`, `090`, `092`, `119`, `125`, `132`, `144`, `385`, `388` |
| Tokenization | `TokenizationMode.java`, `IdentifierAnalyzers.java` | `specs/351-identifier-aware-tokenization/`; commit `7a8fa65c4` |
| Suppression / confidence / demote / floor | `retrieval-core-runtime/.../service/Bm25SuppressionPolicy.java` | `specs/133`, `137`, `289`, `295`, `296` |
| Query guard and extractor | `.../service/search/VerboseQueryGuard.java`, `QueryIdentifierExtractor.java`; `retrieval-core-api/.../QueryGuardBounds.java` | `specs/384-query-guard-input-reduction/measurement/`, `specs/391`, `392`, `393` |
| Graph appendix | `.../service/search/GraphExpansionReranker.java`, `SubjectSeedResolver.java`, `SubjectMemberSeedExpander.java`, `ReservedBudgetPlacement.java`, `SubjectCouplingTieBreak.java`, `AdditiveWindow.java` | `specs/280`, `293`, `299`, `309`, `310`, `311`, `313`, `314`, `319`, `363`, `364`, `365` |
| Pipeline orchestration | `.../service/AgentSearchReadModel.java` | — |
| Corpus coverage | `PackageDeclarationRootDetector`, `TestScopePredicate` | commits `a752ef9cc` (test scope), `f54e35d35` (scope on appendix), `7f8a23010` (graph-row locations) |
| Bench4BL | `benchmarks/iqloc-bench4bl/` | `reports/FULL-002-full-corpus-at-de41f2e.md` |
| SWE-bench Java | `benchmarks/swebench-java/` | `reports/summary.md`, `er-ident/`, `full-A-007/`, `scope-full/`, `scope-title/`, `bias-check/` |
| Moat roster | `docs/tests/moat-eval/openmrs/` | `wiki/programmes/moat-eval.md` |
| Programme summaries | — | `wiki/programmes/search-lucene.md`, `retrieval-controls.md` |
