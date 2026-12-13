package io.effective.retrieval.core.api.model;

/**
 * Closed shared diagnostic-code namespace for core-owned indexing-correctness signals (feature 104).
 *
 * <p>These join the existing core-owned {@code index.*} family ({@code index.not_indexed},
 * {@code index.indexing_in_progress}, {@code index.concurrent_call},
 * {@code index.duplicate_artifact_merged}, {@code index.job_failed}). They are referenced by both
 * {@code retrieval-mcp} (US1) and {@code retrieval-core-runtime} (US2), which both depend on core-api,
 * so the holder lives here rather than in either consumer module.
 *
 * @since 104
 */
public final class IndexDiagnosticCodes {

    /**
     * Feature 104 US1: WARN emitted by {@code index_status} when the active on-disk index-manifest
     * generation differs from the last-requested async-index job's generation (e.g. after a CLI-style
     * reindex). Its details carry both generations and the async job id so the divergence is observable
     * rather than silently reporting a stale generation.
     */
    public static final String GENERATION_MISMATCH = "index.generation_mismatch";

    /**
     * Feature 104 US2: INFO emitted when default generated-directory excludes are active and a known
     * local-index directory (e.g. {@code .effective-retrieval/}) is present at the project root and was
     * skipped. Its details name the skipped directory and list the active default-exclude globs.
     */
    public static final String GENERATED_DIR_SKIPPED = "index.generated_dir_skipped";

    /**
     * Feature 107 US3: WARN emitted by {@code switch_project}/{@code switch-project} when the requested
     * project root has no {@code FRESH} on-disk index. The switch is a bounded no-op — the prior active
     * binding is preserved — and this diagnostic names the requested root so the agent can re-index or pick
     * a different project.
     */
    public static final String SWITCH_FAILED = "index.switch_failed";

    /**
     * Feature 107 US2: WARN emitted by {@code index_status} when the active on-disk manifest predates the
     * persisted-validation-summary fields (an older manifest). The status is built from the fields that ARE
     * present rather than fabricating or throwing; the remedy is a re-index (pre-public waiver — no
     * back-compat for old manifests).
     */
    public static final String MANIFEST_SUMMARY_UNAVAILABLE = "index.manifest_summary_unavailable";

    /**
     * Feature 157 (FR-003/FR-011): INFO emitted when a re-index took the incremental fast path
     * (single-file MODIFY of per-file-safe producers; re-extraction of unchanged files skipped). Its
     * details carry the change-set sizes so the acceleration is observable.
     */
    public static final String INCREMENTAL_REINDEX = "index.incremental_reindex";

    /**
     * Feature 157 (FR-020/D11): INFO emitted when a re-index detected NO file change and an unchanged
     * profile-input hash — a fast no-op reporting the existing generation as FRESH (no rebuild, no new
     * generationId).
     */
    public static final String INCREMENTAL_NOOP = "index.incremental_noop";

    /**
     * Feature 517 (FR-011): INFO emitted when a re-index re-extracts a per-file-safe plugin over every file
     * because its previous generation read another project file (an annotation value folded from a constant
     * declared elsewhere, or a name no file bound). Details: {@code pluginIds}, the narrowed plugins, sorted.
     * A generation in which the plugin reads no other file returns it to the changed-files-only path.
     */
    public static final String INCREMENTAL_CROSS_FILE_INPUTS = "index.incremental_cross_file_inputs";

    /**
     * Feature 157 (FR-010): INFO emitted when a re-index fell back to a FULL rebuild because the
     * incremental fast path could not guarantee correctness. The details carry a stable {@code reason}
     * (one of {@code no_cache}, {@code corrupt_cache}, {@code cache_schema_mismatch},
     * {@code index_schema_mismatch}, {@code profile_input_changed}, {@code plugin_set_changed},
     * {@code unsupported_edit_class}, {@code post_import_no_cache}, and — Feature 162 (FR-009/FR-010,
     * which removed {@code clustering_enabled} and {@code non_per_file_safe_producer}) — {@code
     * no_skip_benefit} (no active per-file-safe plugin to skip) and {@code unsafe_owned_file_modified}
     * (a single-file MODIFY of a file owned only by non-per-file-safe plugins), and -- Feature 448 --
     * {@code unchanged_tree_cross_file_producer} (nothing changed, but a cross-file producer is active, so
     * the conservative full rebuild still runs), and -- Feature 449 -- {@code prior_link_extractor_failure}
     * (the previous saved run kept a failed link extractor's links as last-known-good, so this run
     * re-derives them from source even when nothing changed)) so the conservative
     * fallback is observable and never silent.
     */
    public static final String INCREMENTAL_FALLBACK = "index.incremental_fallback";

    /**
     * Feature 164 (FR-009): INFO emitted per UNSAFE plugin (one not declaring
     * {@code incremental.per-file-safe}) that SKIPPED full artifact re-extraction on an incremental run
     * because no file in its declared {@code filePatterns} type domain changed; the plugin's complete
     * prior-run artifact set is reused wholesale, byte-identical to a full rebuild. Its details carry
     * {@code {pluginId, reusedArtifactCount}} so the per-plugin skip is observable and deterministic,
     * mirroring {@link #INCREMENTAL_REINDEX}/{@link #INCREMENTAL_FALLBACK}.
     */
    public static final String UNSAFE_PLUGIN_REEXTRACTION_SKIPPED =
            "index.unsafe_plugin_reextraction_skipped";

    /**
     * Feature 164 (FR-009, optional companion): INFO emitted per UNSAFE plugin that DID re-extract on an
     * incremental run (a file in its type domain changed, or its type domain is undeterminable so it
     * conservatively re-extracted). Its details carry {@code {pluginId, ownedChangeCount}} so the
     * skip-vs-re-extract decision is diagnosable per plugin alongside
     * {@link #UNSAFE_PLUGIN_REEXTRACTION_SKIPPED}.
     */
    public static final String UNSAFE_PLUGIN_REEXTRACTED = "index.unsafe_plugin_reextracted";

    /**
     * Feature 174 (FR-005/R10/I3): the WARN code emitted when a persisted on-disk index is incompatible
     * with the running build — reused from the pre-existing bare literal at {@code RetrievalService.java:478}
     * (NOT a new code; the {@code INCOMPATIBLE} freshness already exists). Lifted into a shared constant so
     * BOTH the new pre-open detection path AND the defense-in-depth post-open Lucene-open fallback emit the
     * identical code (no drift between the two emit sites). The structured detail (category, component,
     * source, expected/found versions, remediation) is carried in {@code Diagnostic.details}.
     */
    public static final String INCOMPATIBLE_INDEX = "index.incompatible_index";

    /**
     * Feature 174 (FR-005): {@code details} key naming the incompatibility category — one of
     * {@link #INCOMPATIBLE_CATEGORY_VERSION_MISMATCH}, {@link #INCOMPATIBLE_CATEGORY_MISSING_METADATA},
     * {@link #INCOMPATIBLE_CATEGORY_NEWER_BUILD}, {@link #INCOMPATIBLE_CATEGORY_CORRUPT}. (NO
     * {@code snapshot-format} category in v1 — C2: a graph-snapshot schema rejection routes through
     * {@code corrupt} via the post-open fallback.)
     */
    public static final String INCOMPATIBLE_DETAIL_CATEGORY = "category";

    /**
     * Feature 174 (FR-011): {@code details} key naming WHICH component is incompatible —
     * {@code "lucene"} or {@code "manifest"}. ({@code "graph-snapshot"} is deferred to the v2
     * snapshot-format follow-up; in v1 a snapshot rejection surfaces as {@code corrupt}.)
     */
    public static final String INCOMPATIBLE_DETAIL_COMPONENT = "component";

    /**
     * Feature 174 (FR-004): {@code details} key naming WHICH detection path fired —
     * {@code "manifest-fingerprint"} (pre-open) vs {@code "lucene-open-fallback"} (defense-in-depth), so an
     * agent/test can distinguish the two.
     */
    public static final String INCOMPATIBLE_DETAIL_SOURCE = "source";

    /** Feature 174 (FR-005): the expected (current-build) engine index-schema version. */
    public static final String INCOMPATIBLE_DETAIL_EXPECTED_ENGINE = "expectedEngineIndexSchemaVersion";

    /** Feature 174 (FR-005): the found (stored) engine index-schema version. */
    public static final String INCOMPATIBLE_DETAIL_FOUND_ENGINE = "foundEngineIndexSchemaVersion";

    /** Feature 174 (FR-005): the expected (current-build) Lucene major.minor. */
    public static final String INCOMPATIBLE_DETAIL_EXPECTED_LUCENE = "expectedLuceneMajorMinor";

    /** Feature 174 (FR-005): the found (stored) Lucene major.minor. */
    public static final String INCOMPATIBLE_DETAIL_FOUND_LUCENE = "foundLuceneMajorMinor";

    /** Feature 174 (RC-002): the found (stored) producer-build provenance id; {@code ""} when absent. */
    public static final String INCOMPATIBLE_DETAIL_FOUND_PRODUCER = "foundProducerBuild";

    /** Feature 174 (FR-005/RC-006): the {@code details} key carrying the one-call remediation text. */
    public static final String INCOMPATIBLE_DETAIL_REMEDIATION = "remediation";

    /** Feature 174 ({@link #INCOMPATIBLE_DETAIL_CATEGORY} value): a version-dimension mismatch. */
    public static final String INCOMPATIBLE_CATEGORY_VERSION_MISMATCH = "version-mismatch";

    /** Feature 174: the stored fingerprint is absent (a pre-feature manifest) — unknown provenance. */
    public static final String INCOMPATIBLE_CATEGORY_MISSING_METADATA = "missing-metadata";

    /** Feature 174: the stored engine index-schema version is strictly newer than the current build. */
    public static final String INCOMPATIBLE_CATEGORY_NEWER_BUILD = "newer-build";

    /**
     * Feature 174: the manifest JSON is present-but-unparseable (FR-014), or the post-open Lucene open /
     * graph-snapshot load threw (FR-004/FR-011 — the v1 snapshot-rejection path routes here, C2). NO
     * separate {@code snapshot-format} category in v1.
     */
    public static final String INCOMPATIBLE_CATEGORY_CORRUPT = "corrupt";

    /** Feature 174 (FR-004): {@link #INCOMPATIBLE_DETAIL_SOURCE} value for the pre-open manifest gate. */
    public static final String INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT = "manifest-fingerprint";

    /**
     * Feature 174 (FR-004): {@link #INCOMPATIBLE_DETAIL_SOURCE} value for the defense-in-depth post-open
     * Lucene-open / graph-snapshot-load catch-and-map fallback.
     */
    public static final String INCOMPATIBLE_SOURCE_LUCENE_OPEN_FALLBACK = "lucene-open-fallback";

    /** Feature 174 ({@link #INCOMPATIBLE_DETAIL_COMPONENT} value): the Lucene search directory. */
    public static final String INCOMPATIBLE_COMPONENT_LUCENE = "lucene";

    /** Feature 174 ({@link #INCOMPATIBLE_DETAIL_COMPONENT} value): the indexing manifest JSON sidecar. */
    public static final String INCOMPATIBLE_COMPONENT_MANIFEST = "manifest";

    /**
     * Feature 174 (FR-005/FR-010/RC-006): the canonical one-call recovery remediation text naming the
     * exact follow-up the agent invokes — re-index this project with force to rebuild from source.
     */
    public static final String INCOMPATIBLE_REMEDIATION_TEXT =
            "Re-index this project with force to rebuild the index from source "
                    + "(index_project with force=true, or the CLI: java-retrieval index <project-root> --force).";

    /**
     * Feature 194 (FR-001): ERROR emitted by the project-root guard when an index/reindex target does
     * not exist or is not a directory. Never overridable (not even by force). The message names the
     * offending root, states the workspace was NOT created, and hints that a mis-quoted command line is
     * a common cause; a file-as-root carries the clause "(exists but is not a directory)".
     */
    public static final String ROOT_NOT_FOUND = "index.root_not_found";

    /**
     * Feature 194 (FR-002): ERROR emitted by the project-root guard when the normalized target root has
     * a flag-like (leading {@code -}) path name element, an {@code =}-containing element, or zero name
     * elements (the filesystem root) — the shapes of the historical {@code --help/} and
     * {@code --project-root=/} junk-workspace incidents. Never overridable.
     */
    public static final String ROOT_SUSPICIOUS = "index.root_suspicious";

    /**
     * Feature 194 (FR-003): ERROR (without force) emitted when the index target is an EMPTY directory —
     * zero entries after excluding the tool's own {@code .effective-retrieval} workspace, so a junk dir
     * holding only a leftover workspace still refuses. With force the same code is re-emitted at WARN
     * severity as the override record and indexing proceeds (FR-009).
     */
    public static final String ROOT_EMPTY_DIR = "index.root_empty_dir";

    /**
     * Feature 194 (FR-007): WARN-only (never blocks) emitted on the proceed path when the root contains
     * none of the pinned marker files (pom.xml, Gradle build/settings files, package.json, .git) AND
     * project auto-detection finds no source roots. Documentation-only corpora (160/161) are supported;
     * the pinned message states explicitly that indexing proceeds.
     */
    public static final String ROOT_NO_PROJECT_MARKERS = "index.root_no_project_markers";

    /**
     * Feature 248: WARN emitted by {@code AsyncIndexingCoordinator.status} (and surfaced on the MCP
     * {@code indexStatus(Path)} response) when a persisted non-terminal indexing-job record (a
     * {@code STALE_LOCK}, or a dead {@code RUNNING}/{@code ACCEPTED} with no live writer and a free
     * writer lock) is auto-recovered from a complete, fingerprint-COMPATIBLE on-disk index manifest
     * (state SUCCEEDED + freshness FRESH). The recovered status reports the manifest generation as both
     * artifact and graph generation; the generation-id field carries that recovered generation. Shape
     * mirrors the existing inline {@link #STALE_LOCK} WARN (generation id populated, actionable hint).
     * The CLI status path is coordinator-FREE and already truthful-FRESH, so it never emits this code.
     */
    public static final String STALE_LOCK_RECOVERED = "index.stale_lock_recovered";

    /**
     * Feature 248: WARN emitted by {@code AsyncIndexingCoordinator.status} when a persisted in-flight
     * indexing-job record (a dead {@code RUNNING}/{@code ACCEPTED} with no live writer) is observed with
     * a FREE writer lock but NO recoverable on-disk manifest — the previously recorded job is no longer
     * running and there is no complete snapshot to serve. Promoted here from the pre-existing inline
     * literal in {@code AsyncIndexingCoordinator}; the value is byte-identical ({@code "index.stale_lock"})
     * because consumers (incl. the benchmark harness) pin the exact string.
     */
    public static final String STALE_LOCK = "index.stale_lock";

    /**
     * Feature 437 — WARN on one live queued async indexing job whose promotion or queue-position write
     * failed, or whose root was held by another writer when this process tried to schedule it. The job keeps
     * its original identity and stays queued; the recovery hint names an explicit same-root
     * {@code manage_project_index action=reindex}. Live-process-only: never persisted, carries no exception
     * text, at most one per job, and cleared when the job is promoted, retired or the coordinator closes.
     */
    public static final String QUEUE_RETRY_REQUIRED = "index.queue_retry_required";

    /**
     * Feature 532 — ERROR: the MCP reindex child JVM could not be started (the java binary is not executable, a
     * class-path entry is missing, or the start itself failed). The reindex did not run, and the server keeps
     * serving the previous generation. Its {@code details} carry the child-death keys of
     * {@link #CHILD_DETAIL_CAUSE}.
     */
    public static final String CHILD_LAUNCH_FAILED = "index.child_launch_failed";

    /** Feature 532 — ERROR: the reindex child outlived its wall-clock budget, was stopped, and left no result. */
    public static final String CHILD_TIMED_OUT = "index.child_timed_out";

    /**
     * Feature 532 — ERROR: the reindex child ran out of heap: its log tail carries the JVM's
     * {@code java.lang.OutOfMemoryError} line, or it exited with status 3 ({@code ExitOnOutOfMemoryError}).
     */
    public static final String CHILD_OUT_OF_MEMORY = "index.child_out_of_memory";

    /** Feature 532 — ERROR: the reindex child died of a signal the server did not send. */
    public static final String CHILD_KILLED = "index.child_killed";

    /** Feature 532 — ERROR: the reindex child exited with a non-zero status and left no result. */
    public static final String CHILD_EXIT_NONZERO = "index.child_exit_nonzero";

    /** Feature 532 — ERROR: the reindex child exited with status 0 but left no readable result. */
    public static final String CHILD_RESULT_UNREADABLE = "index.child_result_unreadable";

    /**
     * Feature 532: the {@code details} keys every {@code index.child_*} diagnostic carries, in this order:
     * {@code cause}, {@code exitStatus}, {@code signal}, {@code elapsedMillis}, {@code timeoutSeconds},
     * {@code childMaxHeap}, {@code childLog} and {@code executionMode}.
     */
    public static final String CHILD_DETAIL_CAUSE = "cause";

    /** Feature 532: the child's exit status; {@code -1} when no process started. */
    public static final String CHILD_DETAIL_EXIT_STATUS = "exitStatus";

    /** Feature 532: the signal the child died of ({@code status - 128}); {@code 0} when none. */
    public static final String CHILD_DETAIL_SIGNAL = "signal";

    /** Feature 532: wall time from the start attempt to the child's reaping, in milliseconds. */
    public static final String CHILD_DETAIL_ELAPSED_MILLIS = "elapsedMillis";

    /** Feature 532: the budget the child ran under, in seconds. */
    public static final String CHILD_DETAIL_TIMEOUT_SECONDS = "timeoutSeconds";

    /** Feature 532: {@code {bytes, origin}}, the heap the launcher gave the child (origin operator or percentage). */
    public static final String CHILD_DETAIL_MAX_HEAP = "childMaxHeap";

    /** Feature 532: the child's log, relative to the project root. */
    public static final String CHILD_DETAIL_LOG = "childLog";

    /** Feature 532: always {@code child} on these diagnostics. */
    public static final String CHILD_DETAIL_EXECUTION_MODE = "executionMode";

    /**
     * Feature 337 (FR-002) — WARN: the served generation's persisted counts satisfy a plugin-declared
     * structural-plausibility rule, i.e. it holds many artifacts of some kind and ZERO links of the type
     * that kind implies. The motivating shape is {@code alfresco-community-repo} at 119,176 links with 0
     * {@code calls}. While present, {@code freshness} is {@code PARTIAL} and negative structural claims
     * are illegal on {@code impact}, {@code traverse}, {@code query_graph} and {@code explain_related}.
     *
     * <p><strong>Its ABSENCE is not a completeness claim.</strong> No rule firing means "no recorded
     * gap" — the predicate cannot see partial edge loss, a wipe below the declared threshold, or a
     * snapshot-only prune. Rendering absence as "the graph is complete" is a defect.
     *
     * <p>{@code details} carries {@link #IMPLAUSIBLE_DETAIL_KIND}, {@link #IMPLAUSIBLE_DETAIL_KIND_COUNT},
     * {@link #IMPLAUSIBLE_DETAIL_LINK_TYPE} and {@link #IMPLAUSIBLE_DETAIL_LINK_COUNT}.
     */
    public static final String IMPLAUSIBLE_HISTOGRAM = "index.implausible_histogram";

    /** Feature 337: {@code details} key naming the artifact kind whose count satisfied the rule. */
    public static final String IMPLAUSIBLE_DETAIL_KIND = "kind";

    /** Feature 337: {@code details} key carrying the OBSERVED kind count, not the rule's threshold. */
    public static final String IMPLAUSIBLE_DETAIL_KIND_COUNT = "observedKindCount";

    /** Feature 337: {@code details} key naming the link type the kind implies. */
    public static final String IMPLAUSIBLE_DETAIL_LINK_TYPE = "requiredLinkType";

    /** Feature 337: {@code details} key carrying the observed link count (always 0 when this fires). */
    public static final String IMPLAUSIBLE_DETAIL_LINK_COUNT = "observedLinkCount";

    /**
     * Feature 337 (FR-004) — ERROR: a non-force run lost artifacts relative to the prior generation and
     * the loss could not be attributed to the sources this run re-extracted. The publish is refused
     * BEFORE the Lucene commit, so the prior generation remains served byte-identical; {@code --force}
     * overrides. Features 332 and 333 each closed a wipe MECHANISM; this is the guard that refuses the
     * RESULT, whatever the mechanism.
     *
     * <p>{@code details} carries {@link #SHRINK_DETAIL_PRIOR_COUNT}, {@link #SHRINK_DETAIL_NEW_COUNT},
     * {@link #SHRINK_DETAIL_UNACCOUNTED} and {@link #SHRINK_DETAIL_PRIOR_GENERATION}.
     */
    public static final String SHRINK_REFUSED = "index.shrink_refused";

    /** A first build published valid survivor facts after a recorded artifact extractor failure. */
    public static final String ARTIFACT_EXTRACTION_INCOMPLETE = "index.artifact_extraction_incomplete";

    /**
     * Feature 337 (FR-006) — WARN: {@code --force} skipped a refusal that WOULD have fired, so the loss
     * was published deliberately. Emitted ONLY in that case: a forced run with no unaccounted loss emits
     * nothing, because a banner that always fires teaches agents to ignore it.
     */
    public static final String SHRINK_OVERRIDE = "index.shrink_override";

    /** Feature 337: {@code details} key carrying the prior generation's artifact count. */
    public static final String SHRINK_DETAIL_PRIOR_COUNT = "priorArtifactCount";

    /** Feature 337: {@code details} key carrying this run's artifact count. */
    public static final String SHRINK_DETAIL_NEW_COUNT = "newArtifactCount";

    /** Feature 337: {@code details} key carrying the portion of the loss nothing could account for. */
    public static final String SHRINK_DETAIL_UNACCOUNTED = "unaccounted";

    /** Feature 337: {@code details} key naming the prior generation that remains served after a refusal. */
    public static final String SHRINK_DETAIL_PRIOR_GENERATION = "priorGenerationId";

    /**
     * Feature 345 (FR-010/FR-014/FR-015) — ERROR: the generation is not a trustworthy answer to
     * "what is in this project". Either an active extractor's persisted {@code runStatus} is
     * {@code FAILED} while its declared type domain matched at least one walked file (FR-014), or the
     * generation published ZERO artifacts while at least one walked file was matched by at least one
     * active extractor's type domain (FR-015). Demotes the aggregate to {@code INVALID}, and is the
     * ONE coverage code registered with feature 337's negative-claim suppression.
     *
     * <p>Emitted ONCE per generation, carrying a row per named extractor in {@code details} rather than
     * one diagnostic per extractor: one diagnostic keeps {@link Diagnostic#duplicateCodes} from
     * reporting a self-inflicted duplicate and keeps a many-extractor tree from spending the whole MCP
     * diagnostics budget on a single violation.
     *
     * <p>{@code details} carries {@link #COVERAGE_DETAIL_VIOLATION_KIND},
     * {@link #COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT}, {@link #COVERAGE_DETAIL_EXTRACTORS},
     * {@link #COVERAGE_DETAIL_NUMERATOR} and {@link #COVERAGE_DETAIL_DENOMINATOR}.
     *
     * <p>{@code index.extractor_failed} deliberately does NOT serve this role: it is emitted at two
     * severities under one string, encodes neither the type-domain match count nor the whole-index
     * zero, and already fires on healthy-enough {@code PARTIAL} runs.
     */
    public static final String COVERAGE_VIOLATION = "index.coverage_violation";

    /**
     * Feature 345 (FR-009) — WARN: one active extractor's type domain matched at least one walked file,
     * it produced zero artifacts, and its run status is not {@code FAILED}. An OBSERVATION, never a
     * verdict: core cannot see an extractor's effective read scope, only its declared file-name globs.
     *
     * <p>It must NOT be registered with 337's suppression. The spec's measured inventory has six of
     * sixteen domain-declaring default extractors hitting this on a HEALTHY tree, so registering it
     * would strip the four constrained read surfaces from nearly every corpus.
     */
    public static final String COVERAGE_EMPTY_EXTRACTOR = "index.coverage_empty_extractor";

    /**
     * Feature 345 (FR-016) — INFO: the generation holds zero artifacts and NO walked file was matched
     * by any active extractor's type domain. A valid, empty index: no demotion, and the aggregate is
     * byte-identical to what the same tree reported before this feature.
     *
     * <p>INFO diagnostics are dropped from every MCP payload, so the honest-zero fact is ALSO carried
     * as a boolean on the census summary — that boolean, not this code, is what an MCP client can
     * observe. Raising the severity instead would make a healthy empty tree look alarming.
     */
    public static final String HONEST_ZERO = "index.honest_zero";

    /**
     * Feature 345 (FR-037) — ERROR: the census-schema marker is present and the census is absent or
     * structurally invalid (its {@code generationId} does not match the manifest's, or a required
     * scalar is missing). Demotes to {@code INVALID} with completeness {@code UNKNOWN}.
     *
     * <p>Distinct from {@link #COVERAGE_VIOLATION} — it says the evidence base is MISSING, not that
     * coverage was measured and found empty — and distinct from the legacy marker-absent path, which
     * emits neither. A torn manifest JSON is not this case: it throws before any census rule runs.
     *
     * <p>NOT registered with 337's suppression: the {@code INVALID} aggregate and the {@code UNKNOWN}
     * completeness already carry the fact, and widening that surface set on a corruption path is an
     * unmeasured change FR-033 forbids.
     */
    public static final String CENSUS_MISSING = "index.census_missing";

    /**
     * Feature 345: {@code details} key on {@link #COVERAGE_VIOLATION} naming which predicate fired.
     * Exactly one of {@link #COVERAGE_KIND_RECORDED_FAILURE}, {@link #COVERAGE_KIND_WHOLE_INDEX_ZERO},
     * {@link #COVERAGE_KIND_RECORDED_FAILURE_AND_WHOLE_INDEX_ZERO} — a single string, never a list, and
     * never absent. The vocabulary is CLOSED at three: a reader may switch on it exhaustively and a
     * fourth value is a defect, not an extension point.
     */
    public static final String COVERAGE_DETAIL_VIOLATION_KIND = "violationKind";

    /** Feature 345: {@code details} key carrying the generation's total artifact count. */
    public static final String COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT = "generationArtifactCount";

    /**
     * Feature 345: {@code details} key carrying one row per named extractor —
     * {@code {pluginId, matchedFileCount, artifactCount, runStatus, samplePaths}}. Membership depends
     * on the kind; {@code runStatus} is each extractor's own persisted status, verbatim, so a row never
     * implies a failure that was not recorded.
     */
    public static final String COVERAGE_DETAIL_EXTRACTORS = "extractors";

    /** Feature 345 (FR-033): {@code details} key carrying the untruncated completeness numerator. */
    public static final String COVERAGE_DETAIL_NUMERATOR = "completenessNumerator";

    /** Feature 345 (FR-033): {@code details} key carrying the untruncated completeness denominator. */
    public static final String COVERAGE_DETAIL_DENOMINATOR = "completenessDenominator";

    /**
     * Feature 345 (FR-014 only): a recorded extractor failure on a generation that still produced
     * artifacts. {@link #COVERAGE_DETAIL_EXTRACTORS} names EXACTLY the extractors with
     * {@code runStatus == FAILED} and a matched file count of at least one — naming every matcher here
     * would turn a report about one throwing extractor into an accusation against the healthy ones.
     */
    public static final String COVERAGE_KIND_RECORDED_FAILURE = "recorded_failure";

    /**
     * Feature 345 (FR-015 only): zero artifacts with no {@code FAILED} extractor.
     * {@link #COVERAGE_DETAIL_EXTRACTORS} names EVERY active extractor whose domain matched at least
     * one walked file, not only the first.
     */
    public static final String COVERAGE_KIND_WHOLE_INDEX_ZERO = "whole_index_zero";

    /**
     * Feature 345 (both predicates): zero artifacts AND at least one matched {@code FAILED} extractor.
     * Its own token rather than a two-element list, so the detail stays assertable by string equality
     * and no consumer has to order a list to compare it. Membership is FR-015's (superset) set;
     * FR-014's subset stays recoverable from the rows as {@code runStatus == FAILED}.
     */
    public static final String COVERAGE_KIND_RECORDED_FAILURE_AND_WHOLE_INDEX_ZERO =
            "recorded_failure_and_whole_index_zero";

    /** Feature 345: {@code details} key naming one extractor, on {@link #COVERAGE_EMPTY_EXTRACTOR}. */
    public static final String COVERAGE_DETAIL_PLUGIN_ID = "pluginId";

    /** Feature 345: {@code details} key carrying that extractor's type-domain match count. */
    public static final String COVERAGE_DETAIL_MATCHED_FILE_COUNT = "matchedFileCount";

    /** Feature 345: {@code details} key carrying that extractor's persisted run status. */
    public static final String COVERAGE_DETAIL_RUN_STATUS = "runStatus";

    /** Feature 345: {@code details} key carrying that extractor's own artifact count. */
    public static final String COVERAGE_DETAIL_ARTIFACT_COUNT = "artifactCount";

    /**
     * Feature 345 (R9, RC-002): {@code details} key carrying at most 25 project-root-relative paths for
     * one named extractor. No line locations — the subject is a file inventory, not a source construct.
     */
    public static final String COVERAGE_DETAIL_SAMPLE_PATHS = "samplePaths";

    /**
     * Feature 533 (FR-008a): the cause listed for a {@code PARTIAL} or {@code INVALID} status that carries none of the
     * known cause codes. A degraded state never has an empty cause list; this names the gap instead.
     */
    public static final String DEGRADED_CAUSE_UNRECORDED = "index.degraded_cause_unrecorded";

    /**
     * Feature 533 (D10): INFO. An incremental run could not carry the prior generation's skip receipts forward (the
     * prior set is missing, predates receipts, or fails its digest), so this generation publishes no receipt set and
     * every receipt query answers "unavailable" until the next full run.
     */
    public static final String RECEIPTS_PRIOR_UNAVAILABLE = "index.receipts_prior_unavailable";

    /** Feature 533 (FR-014a): a receipt lookup named a path outside the project root. */
    public static final String RECEIPT_PATH_OUTSIDE_ROOT = "index.receipt_path_outside_root";

    /** Feature 533 (contracts/receipts.md): a listing cursor that belongs to another receipt set, or is malformed. */
    public static final String RECEIPT_CURSOR_STALE = "index.receipt_cursor_stale";

    /**
     * Feature 533 (contracts/receipts.md): a receipt query whose arguments conflict or are out of bounds: a path with
     * listing arguments, an unknown reason, or a limit outside 1..500.
     */
    public static final String RECEIPT_ARGUMENTS_CONFLICT = "index.receipt_arguments_conflict";

    private IndexDiagnosticCodes() {
    }
}
