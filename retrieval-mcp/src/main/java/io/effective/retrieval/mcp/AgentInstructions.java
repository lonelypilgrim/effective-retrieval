package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexRemediation;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.ArrayList;
import java.util.List;

/**
 * MCP {@code initialize.instructions}: static doctrine plus a block describing the ACTUAL index
 * state, so an agent learns at connect time that the index is empty, unbound, incompatible or
 * still building — instead of discovering it through a silent empty search and then inventing
 * structure (feature 316 / ROADMAP #93).
 *
 * <p><b>Determinism (FR-010).</b> The same rendered status always produces the same string. Only
 * four inputs reach the text: the bound root, the readiness class, the artifact count when shown,
 * and the freshness string when shown. Timestamps, {@code jobId}, queue positions and generation
 * ids are deliberately never interpolated — they would make two otherwise identical connects
 * differ, which would turn the frame's determinism contract into noise.
 *
 * <p><b>Honesty.</b> A null status renders the doctrine plus an explicit unavailable line, never a
 * fabricated state. Every class is decided by {@link #classify}, a total order over overlapping
 * conditions — see {@link StateClass}.
 */
public final class AgentInstructions {

    /**
     * FR-006: the single Core-reachable remediation, frozen so tests assert one wording.
     *
     * <p>Feature 317 moved the literal to {@code IndexRemediation} in {@code retrieval-core-api} so
     * the query-time surfaces in core-runtime and the CLI can render the identical string — they
     * cannot see this package. This is now an alias, deliberately not a second copy.
     */
    static final String REMEDIATION = IndexRemediation.INDEX;

    /**
     * FR-004a: used wherever an index already exists but is unusable. A plain re-index can no-op
     * when the profile-input hash is unchanged, which would leave the agent repeating a command
     * that changes nothing.
     */
    static final String REMEDIATION_FORCE = IndexRemediation.INDEX_FORCE;

    static final String NOT_READY = "Index state: NOT READY";
    static final String REFUSE = "Do not answer code questions from this server until this is fixed.";
    static final String UNAVAILABLE_LINE = "Index state: unavailable at connect time.";
    static final String LAG_WARNING = "Results may lag the working tree; reindex when correctness matters.";

    /** FR-011b: the qualifier that keeps "unbound" a statement about now, not about forever. */
    static final String RIGHT_NOW = "right now";

    /**
     * The poll form offered while indexing is in progress. It is the CLI command, not a tool name:
     * feature 176 merged {@code index_status} into {@code manage_project_index}, so the old tool
     * name no longer resolves, and {@code manage_project_index} is Advanced-tier — a Core agent
     * could not poll with it. By FR-007's rule, guidance a Core agent cannot execute is
     * indistinguishable from no guidance, so the Core-reachable form leads.
     */
    static final String POLL = "er index status";

    private static final String FRESH = "FRESH";
    private static final String STALE = "STALE";
    private static final String NOT_INDEXED = "NOT_INDEXED";
    private static final String INCOMPATIBLE = "INCOMPATIBLE";
    /** Feature 345 (FR-031): the coverage-violation aggregate. */
    private static final String INVALID = "INVALID";

    private AgentInstructions() {
    }

    /**
     * The FR-004 connect-time classes, in evaluation order. {@link #classify} returns the first
     * whose condition holds; the order is the contract, because the conditions genuinely overlap
     * (a {@code RUNNING} job over an {@code INCOMPATIBLE} index satisfies two at once).
     */
    enum StateClass {
        /** Supplier absent, returned null, or threw. */
        UNAVAILABLE,
        /** No project root resolvable at connect. */
        UNBOUND,
        /** An index job is running: polling is the remedy, so no command is offered. */
        IN_PROGRESS,
        /** On-disk index cannot be read. */
        INCOMPATIBLE_INDEX,
        /** No index exists for the bound root. */
        NOT_INDEXED_STATE,
        /**
         * Freshness outside the known vocabulary. Evaluated BEFORE {@link #COUNT_UNKNOWN} so a
         * value this renderer does not understand can never be presented as answerable.
         */
        UNRECOGNIZED,
        /**
         * Feature 345 (FR-027): the generation is bound and readable but reports a coverage violation.
         *
         * <p>Evaluated in the same slot as {@link #UNRECOGNIZED} and BEFORE it, so {@code INVALID}
         * cannot fall through to "this server reports an unrecognized index freshness" — which is
         * false. This server knows exactly what is wrong and how much of the project it covered, and
         * the block says both. It is also above {@link #COUNT_UNKNOWN}, which returns the moment
         * {@code validationSummary} is null — and on a routine poll it always is.
         */
        INVALID_COVERAGE,
        /** Summary absent: the count is not yet known — which is not the same as zero. */
        COUNT_UNKNOWN,
        /** The "0 artifacts SUCCESS" shape this feature exists to stop. */
        ZERO_ARTIFACTS,
        /** Usable, but behind the working tree. */
        STALE_INDEX,
        /** Usable and current. */
        READY
    }

    /** No-status fallback: doctrine plus the explicit unavailable line. */
    public static String text() {
        return text(null);
    }

    public static String text(RetrievalStatus status) {
        return String.join("\n", doctrine()) + "\n\n" + stateText(status);
    }

    /**
     * The state block alone. Exposed package-private so tests can assert what the state text does
     * NOT say without re-parsing the rendered string: the doctrine legitimately mentions
     * {@code search_artifacts}, so a whole-string ban on "artifacts" would fail on correct output,
     * and splitting on a blank line is ambiguous because the doctrine contains blank lines too.
     */
    static String stateText(RetrievalStatus status) {
        return String.join("\n", stateBlock(status));
    }

    /**
     * Total order over the connect-time conditions. Package-private so the precedence matrix can
     * assert the winning class directly rather than inferring it from rendered prose.
     */
    static StateClass classify(RetrievalStatus status) {
        if (status == null) {
            return StateClass.UNAVAILABLE;
        }
        String root = status.projectRoot();
        if (root == null || root.isBlank()) {
            return StateClass.UNBOUND;
        }
        String state = status.state();
        if ("ACCEPTED".equals(state) || "RUNNING".equals(state)) {
            return StateClass.IN_PROGRESS;
        }
        String freshness = status.freshness();
        if (INCOMPATIBLE.equals(freshness)) {
            return StateClass.INCOMPATIBLE_INDEX;
        }
        if (NOT_INDEXED.equals(freshness)) {
            return StateClass.NOT_INDEXED_STATE;
        }
        // Feature 345 (FR-027): checked in the UNRECOGNIZED slot and ahead of it, so the dedicated class
        // wins for the one aggregate this server can actually explain.
        if (INVALID.equals(freshness)) {
            return StateClass.INVALID_COVERAGE;
        }
        if (!FRESH.equals(freshness) && !STALE.equals(freshness)) {
            // Fail closed: an unknown vocabulary value is reported NOT READY rather than falling
            // through to a permissive class. This is what makes the enumeration structural instead
            // of a promise about today's freshness strings.
            return StateClass.UNRECOGNIZED;
        }
        IndexingValidationSummary summary = status.validationSummary();
        if (summary == null) {
            return StateClass.COUNT_UNKNOWN;
        }
        if (summary.artifactCount() == 0) {
            return StateClass.ZERO_ARTIFACTS;
        }
        return STALE.equals(freshness) ? StateClass.STALE_INDEX : StateClass.READY;
    }

    private static List<String> doctrine() {
        return List.of(
                "Effective Retrieval is a local-first, evidence-backed Java code graph "
                        + "(artifacts + typed links).",
                "Facts are deterministic: cite artifact ids, source paths and line ranges — "
                        + "never invent structure.",
                "",
                "Default loop:",
                "  1) search_artifacts (or resolve_symbol) to find candidates",
                "  2) get_code_fragment on the chosen artifactId (contextLines 3–10) to read source",
                "  3) Answer from the retrieved fragments; cite path + lineStart..lineEnd",
                "Ranked hit lists and snippets are leads, not answers — do not stop at them.",
                "",
                "Prefer Core tools first: search_artifacts, get_code_fragment, "
                        + "assemble_related_context,",
                "assemble_fix_context, impact, recommend_tests, get_architecture, traverse, "
                        + "search_source.",
                // `routing` is PER-TOOL: get_tool_docs rejects it without a toolName. Only `catalog`
                // and `workflows` are tool-independent, so the two forms must be written differently
                // or the sentence hands the agent an invalid_parameters error.
                "Call get_tool_docs section=workflows for recipes, or "
                        + "get_tool_docs section=routing toolName=<tool> for near-peer tools.",
                ToolDocsService.ROW_DEFAULTS_GUIDANCE,
                "",
                "Indexing: manage_project_index is Advanced-tier; the CLI index command is always "
                        + "available.",
                "",
                "Out of scope for this server: general markdown, wiki or notes search. "
                        + "No embeddings on the fact path.");
    }

    /**
     * The qmd {@code buildInstructions} borrow: report the state, and when the state blocks real
     * work say so and give the exact remediation the reader can actually run.
     */
    private static List<String> stateBlock(RetrievalStatus status) {
        StateClass stateClass = classify(status);
        return switch (stateClass) {
            case UNAVAILABLE -> List.of(
                    UNAVAILABLE_LINE,
                    "Index state could not be read, so nothing is claimed about it here.",
                    "Call manage_project_index action=inspect (Advanced tier) or the CLI index "
                            + "command before relying on search results.");
            case UNBOUND -> List.of(
                    NOT_READY + " — no project is bound to this server " + RIGHT_NOW + ".",
                    "A later read may still bind one automatically; this is the state at connect, "
                            + "not a permanent condition.",
                    "Bind or index a project: " + REMEDIATION,
                    REFUSE);
            case IN_PROGRESS -> inProgressLines(status);
            case INCOMPATIBLE_INDEX -> List.of(
                    NOT_READY + " — the on-disk index at " + status.projectRoot()
                            + " is INCOMPATIBLE and cannot be read.",
                    "Rebuild it: " + REMEDIATION_FORCE,
                    REFUSE);
            case NOT_INDEXED_STATE -> List.of(
                    NOT_READY + " — " + status.projectRoot() + " is NOT_INDEXED.",
                    "Index it: " + REMEDIATION,
                    REFUSE);
            case UNRECOGNIZED -> List.of(
                    NOT_READY + " — " + status.projectRoot() + " reports an unrecognized index "
                            + "freshness, so this server cannot vouch for it.",
                    "Rebuild it: " + REMEDIATION_FORCE,
                    REFUSE);
            case INVALID_COVERAGE -> invalidCoverageLines(status);
            case COUNT_UNKNOWN -> countUnknownLines(status);
            case ZERO_ARTIFACTS -> List.of(
                    NOT_READY + " — " + status.projectRoot() + " is indexed but holds 0 artifacts.",
                    "An empty index answers every question with silence. Rebuild it: "
                            + REMEDIATION_FORCE,
                    REFUSE);
            case STALE_INDEX -> List.of(
                    "Index state: " + status.projectRoot() + " — " + artifactCount(status)
                            + " artifacts, freshness STALE.",
                    LAG_WARNING);
            case READY -> List.of(
                    "Index state: " + status.projectRoot() + " — " + artifactCount(status)
                            + " artifacts, freshness FRESH.");
        };
    }

    private static List<String> inProgressLines(RetrievalStatus status) {
        List<String> lines = new ArrayList<>();
        lines.add("Index state: indexing is in progress for " + status.projectRoot() + ".");
        IndexingValidationSummary summary = status.validationSummary();
        if (summary == null) {
            // Never render 0 here: a running job carries a null summary, so the count is not yet
            // known rather than known to be zero.
            lines.add("The artifact count is not known until the run completes.");
        } else {
            lines.add("The last completed generation holds " + summary.artifactCount()
                    + " artifacts; results reflect it until the run completes.");
        }
        lines.add("Poll with " + POLL + " (or manage_project_index action=inspect on the Advanced "
                + "tier) until it reports a terminal state; do not start another index run.");
        return lines;
    }

    /**
     * Feature 345 (FR-027): the dedicated {@code INVALID} block.
     *
     * <p>The figure comes from the census summary and the completeness group, NEVER from
     * {@code validationSummary} — which is null on the routine poll this block is rendered from, so a
     * reading of it would publish an instruction block with no number in it at all.
     *
     * <p><b>Two causes, two blocks (diff-gate Important 1).</b> {@code INVALID} is published for two
     * different reasons and they do not share a sentence. The measured FR-014/FR-015 verdict has a real
     * numerator and denominator and names them. FR-037's — a run under this feature whose census went
     * missing — has NO measurement at all: {@code Completeness.unknown()} publishes both scalars as
     * {@code 0} because they are absent information, so formatting them unconditionally rendered
     * <i>"produced artifacts from 0 of 0 file(s)"</i>, a measurement that was never taken, and blamed a
     * coverage violation that never fired. The block was correctly NOT READY / REFUSE in both shapes
     * (SC-001 held); the figure and the cause were the lie.
     *
     * <p>The branch is taken on whether the completeness group carries a MEASURED value, not on the
     * diagnostic — a generation with no ratio has nothing to print whatever produced it — and the
     * {@code index.census_missing} code is named only when the status actually carries it, so this block
     * never asserts a cause it cannot see.
     */
    private static List<String> invalidCoverageLines(RetrievalStatus status) {
        List<String> lines = new ArrayList<>();
        Completeness completeness = status.completeness();
        boolean measured = completeness != null && !Completeness.UNKNOWN.equals(completeness.value());
        if (measured) {
            lines.add(NOT_READY + " — " + status.projectRoot() + " is indexed but the generation reports "
                    + "a COVERAGE VIOLATION: it produced artifacts from " + completeness.numerator()
                    + " of " + completeness.denominator()
                    + " file(s) an active extractor's declared file types matched.");
        } else if (hasCode(status, IndexDiagnosticCodes.CENSUS_MISSING)) {
            lines.add(NOT_READY + " — " + status.projectRoot() + " is indexed but its coverage census is "
                    + "MISSING (" + IndexDiagnosticCodes.CENSUS_MISSING + "): this generation was "
                    + "required to carry one, so how much of the project it covered is "
                    + Completeness.UNKNOWN + " and no coverage figure exists for it.");
        } else {
            lines.add(NOT_READY + " — " + status.projectRoot() + " is indexed but the generation is "
                    + "INVALID and how much of the project it covered is " + Completeness.UNKNOWN
                    + ": no coverage measurement is available for it.");
        }
        lines.add("The index is readable, and it is not a trustworthy answer to what is in this "
                + "project — an absent result may mean the code is absent or may mean it was never "
                + "indexed.");
        lines.add(measured
                ? "Rebuild it: " + REMEDIATION_FORCE
                        + ". If the count stays low, check that the retrieval-profile.yml source roots "
                        + "point at the files the coverage diagnostic names."
                // No count to watch: the remedy is to rebuild the generation AND its census, and the
                // profile-roots advice would send the reader looking for a figure that does not exist.
                : "Rebuild it: " + REMEDIATION_FORCE
                        + " — that rebuilds the generation and the census it must carry.");
        lines.add(REFUSE);
        return lines;
    }

    private static boolean hasCode(RetrievalStatus status, String code) {
        return status.diagnostics().stream().anyMatch(d -> d != null && code.equals(d.code()));
    }

    private static List<String> countUnknownLines(RetrievalStatus status) {
        List<String> lines = new ArrayList<>();
        lines.add("Index state: " + status.projectRoot() + " — artifact count unknown "
                + "(this index reports no validation summary), freshness " + status.freshness() + ".");
        if (STALE.equals(status.freshness())) {
            lines.add(LAG_WARNING);
        }
        return lines;
    }

    private static int artifactCount(RetrievalStatus status) {
        IndexingValidationSummary summary = status.validationSummary();
        return summary == null ? 0 : summary.artifactCount();
    }
}
