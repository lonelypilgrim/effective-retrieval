package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Link;

/**
 * Feature 343 — the per-edge keep/drop predicate for the two calls-facet axes on the flagship reverse
 * walks ({@code impact} and {@code search_artifacts} graph expansion).
 *
 * <h2>Nullability is the contract, not defensive coding</h2>
 *
 * <p>A {@code null} policy means <em>no facet filtering at all</em>, byte-identically to the pre-feature
 * walk on every input. That is load-bearing: {@code GraphTraversalService.findImpactedScoped} is private
 * and reached by three production callers, only one of which is a flagship walk. {@code
 * ReviewContextAssembler} and {@code GraphSmellService} both arrive via the 3-arg {@code findImpacted},
 * and a seam built from two defaulted booleans — where {@code false} means "filter ON" — would silently
 * narrow {@code assemble_review_context} and {@code detect_smells} with no spec authority and no golden.
 * Those two surfaces pass {@code null} and must stay identical; {@code CallsFacetPolicyIdentityTest} and
 * {@code CallsFacetReviewSmellIdentityTest} are the proof.
 *
 * <h2>Fail open, per axis</h2>
 *
 * <p>The predicate is written as {@code equals} on the <b>drop</b> labels ({@code "method-ref"},
 * {@code "may"}) rather than on the keep labels. Writing it the other way round — {@code
 * "must".equals(band)} as the keep test — reads an ABSENT key as "not must" and drops the hop, which
 * silently zeroes blast radius on any mixed-generation snapshot. Every corpus is in exactly that state
 * between the Lucene schema bump and its next full rebuild, so this is not a hypothetical.
 *
 * <p>The two axes are also independent: a hop labelled only on {@code invocationForm} is NOT thereby
 * labelled on {@code targetResolution}. All six rows of the SC-010 matrix are a test, per walk.
 *
 * <h2>Scope</h2>
 *
 * <p>Only links of type {@code calls} are ever consulted. {@code overrides} — and therefore the
 * {@code PolymorphicCallerUnion} override/super expansion this feature deliberately does not touch
 * (FR-012) — is never filtered by this policy.
 *
 * @param includeMentions when false (the default), drop {@code calls} hops labelled
 *                        {@code invocationForm = method-ref}
 * @param includeMay      when false (the default), drop {@code calls} hops labelled
 *                        {@code targetResolution = may}
 */
public record CallsFacetPolicy(boolean includeMentions, boolean includeMay) {

    /**
     * The {@code calls} link-type string. Duplicated here beside {@link PolymorphicCallerUnion#CALLS}
     * rather than hoisted into core-api: core's default implementations must stay unaware of
     * plugin-specific schema vocabulary (.specify/memory/constitution.md:174-177).
     */
    static final String CALLS = "calls";

    /** The plugin-owned {@code Link.fields} key carrying the invocation form. */
    static final String FIELD_INVOCATION_FORM = "invocationForm";
    /** The plugin-owned {@code Link.fields} key carrying the must/may band. */
    static final String FIELD_TARGET_RESOLUTION = "targetResolution";

    /** The ONE {@code invocationForm} value the form axis drops. Never phrased as "not direct". */
    static final String FORM_METHOD_REF = "method-ref";
    /** The ONE {@code targetResolution} value the must/may axis drops. Never phrased as "not must". */
    static final String RESOLUTION_MAY = "may";

    /** The shipped default posture: both widens off, so the default walk is {@code direct ∧ must}. */
    public static CallsFacetPolicy defaults() {
        return new CallsFacetPolicy(false, false);
    }

    /**
     * Whether {@code link} survives {@code policy}. A {@code null} policy keeps everything; a non-{@code
     * calls} link is never consulted; an unlabelled or partially-labelled {@code calls} link is kept on
     * the axis it is unlabelled on.
     */
    public static boolean keep(CallsFacetPolicy policy, Link link) {
        if (policy == null || link == null) {
            return true;
        }
        if (!CALLS.equals(link.type())) {
            return true;
        }
        return policy.keepCallsLink(link);
    }

    private boolean keepCallsLink(Link link) {
        java.util.Map<String, Object> fields = link.fields();
        if (fields == null || fields.isEmpty()) {
            return true; // wholly unlabelled — fail open on BOTH axes
        }
        if (!includeMentions && FORM_METHOD_REF.equals(fields.get(FIELD_INVOCATION_FORM))) {
            return false;
        }
        return includeMay || !RESOLUTION_MAY.equals(fields.get(FIELD_TARGET_RESOLUTION));
    }
}
