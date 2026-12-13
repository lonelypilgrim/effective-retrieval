package io.effective.retrieval.core.api.model;

import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Feature 401 (ROADMAP #314) — one INTENDED disagreement between two layers that both state a
 * retrieval control's default.
 *
 * <p>A control's default can be stated in four places, and this repository has let them drift twice.
 * {@code graphExpand} is {@code false} in {@link RetrievalControls#defaults()} and {@code true} at
 * every served surface (feature 314); {@code subjectSeed} acquired the identical split in feature
 * 319. Both were recorded only in comments, and every guard that stops a THIRD control acquiring one
 * is hand-scoped to the control its own feature shipped —
 * {@code RetrievalControlsBuilderPreservationTest} says so out loud: the agreement is asserted
 * "deliberately in one place each, because the graphExpand split happened by nobody asserting the
 * agreement at all".
 *
 * <p>This type is that record made machine-readable. It is production code, beside
 * {@link RetrievalControls}, because an intended divergence is a <b>contract</b> — which surfaces
 * deliberately serve a value other than the record's — not a test fixture. {@code SearchPageDefault}
 * is the precedent: a production constant whose only job is to be the single source of a served
 * default.
 *
 * <p><b>It is not a list of expected values.</b> Feature 377 refused exactly that shape for ROADMAP
 * {@code #125} — "refuse comparing against a hand-written map; that already exists and is not the
 * requirement" — and {@code SearchControlsDeclarationTest} is the existing map. This carries
 * divergences and the reasons for them; the values are observed, never asserted from here.
 *
 * @param control the {@link RetrievalControls} record component name
 * @param tool the served MCP tool name, or the CLI command name, that diverges
 * @param kind which rule checks this entry
 * @param fromLayer the layer on the left of the comparison
 * @param fromValue its value
 * @param toLayer the layer on the right — also what says whether this is an MCP or a CLI entry
 * @param toValue its value
 * @param decidingFeature the feature that took the decision; {@code 401} only where no feature ever
 *     did, which is itself the finding
 * @param reason one sentence a reader can check
 * @param resolver for {@link Kind#RESOLVED_EQUIVALENT} only: the single resolution point that maps
 *     {@code toValue} onto {@code fromValue}. Held as a real function, never named in prose, so the
 *     guard APPLIES it rather than waiving the comparison
 */
public record ControlDefaultDivergence(
        String control,
        String tool,
        Kind kind,
        Layer fromLayer,
        Object fromValue,
        Layer toLayer,
        Object toValue,
        String decidingFeature,
        String reason,
        UnaryOperator<Object> resolver) {

    /** The four places a control's default is stated. */
    public enum Layer {
        /** {@link RetrievalControls#defaults()} — one value, repo-wide. */
        RECORD,
        /** A {@code default} declared on the key in a served tool schema. */
        DECLARED_SCHEMA,
        /** The component of the controls an MCP tool hands the service when the key is omitted. */
        MCP_OBSERVED,
        /** The same, for a CLI command invoked with no flags. */
        CLI_OBSERVED;

        public boolean isObserved() {
            return this == MCP_OBSERVED || this == CLI_OBSERVED;
        }
    }

    /**
     * Which rule checks an entry. There is deliberately no kind for a control with no served
     * surface: a control with one layer has nothing to diverge from, so there is nothing to intend
     * and nothing to register. That class is derived and published by the guard instead — an earlier
     * draft made it a fourth kind and immediately misfiled {@code semanticGroupExpand}, which does
     * have a CLI surface.
     */
    public enum Kind {
        /** RECORD and an observed layer deliberately differ — {@code graphExpand}, {@code subjectSeed}. */
        INTENDED_SPLIT,
        /** The surface never took the record's value; it carries its own bound. */
        PER_TOOL_BOUND,
        /** DECLARED_SCHEMA and MCP_OBSERVED differ as literals and agree after one named resolver. */
        RESOLVED_EQUIVALENT
    }

    public ControlDefaultDivergence {
        require(control != null && !control.isBlank(), "control must be named");
        require(tool != null && !tool.isBlank(), "tool or command must be named");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(fromLayer, "fromLayer");
        Objects.requireNonNull(toLayer, "toLayer");
        // An entry without these is a comment with extra syntax. The whole point of moving this out
        // of comments is that a reader can ask WHO decided and WHY and get an answer from the data.
        require(decidingFeature != null && !decidingFeature.isBlank(),
                "decidingFeature must be named: an entry nobody decided is a red being quieted");
        require(reason != null && !reason.isBlank(), "reason must be given");
        require(toLayer.isObserved(), "toLayer must be an observed layer, was " + toLayer);
        require(!Objects.equals(fromValue, toValue),
                "an entry whose two values are EQUAL claims a divergence that does not exist: "
                        + control + " on " + tool);
        switch (kind) {
            case INTENDED_SPLIT, PER_TOOL_BOUND -> {
                require(fromLayer == Layer.RECORD,
                        kind + " compares the RECORD against an observed layer, not " + fromLayer);
                require(resolver == null, kind + " must not carry a resolver");
            }
            case RESOLVED_EQUIVALENT -> {
                require(fromLayer == Layer.DECLARED_SCHEMA,
                        "RESOLVED_EQUIVALENT compares the DECLARED schema default against an "
                                + "observed value, not " + fromLayer);
                // Without the function the entry is a promise that a resolver exists somewhere, and
                // the guard would have to take it on trust. With it, the guard applies the resolver
                // and requires agreement, which is strictly stronger than raw equality.
                require(resolver != null,
                        "RESOLVED_EQUIVALENT must carry the resolver itself, not a promise of one");
            }
        }
    }

    /** {@code true} when this entry claims the divergence observed for that control on that tool. */
    public boolean covers(String control, String tool, Layer toLayer) {
        return this.control.equals(control) && this.tool.equals(tool) && this.toLayer == toLayer;
    }

    /** The identity used to reject duplicate entries and to report one in a failure message. */
    public String id() {
        return toLayer + " " + tool + "." + control;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
