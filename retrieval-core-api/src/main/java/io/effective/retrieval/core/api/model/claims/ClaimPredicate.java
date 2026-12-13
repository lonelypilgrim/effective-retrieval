package io.effective.retrieval.core.api.model.claims;

import java.util.Locale;
import java.util.Optional;

/**
 * Feature 321 (FR-010): the closed, versioned claim vocabulary. Seven predicates in v1.
 *
 * <p>Closed means an unrecognized token is REJECTED naming this set, never evaluated as a near
 * match. Versioned means adding a predicate bumps {@link #VOCABULARY_VERSION}, so a caller observes
 * the change rather than inferring it from a response that silently answers more than it used to.
 *
 * <p>A test-coverage predicate is deliberately absent from v1: it scored 0 of 3 decisive in the
 * measured gate, on an open posture, over exactly the naming-versus-call-evidence conflation that a
 * separate coverage fix addresses. Shipping it first would manufacture the "tests exist" mirage that
 * fix exists to remove.
 */
public enum ClaimPredicate {

    /** "C is (not) a db.table" — the artifact set is closed, so this never yields NOT_IN_GRAPH. */
    HAS_KIND("has-kind", true, false),

    /** "A writes to B" — exactly ONE relation, so the edge-type argument is singular. */
    LINKS("links", true, true),

    /** "something tests M" — a typed link INTO the subject from any source. */
    LINKS_INBOUND("links-inbound", false, true),

    /** "X connects to Y" — a bounded path, so its edge-type filter is a SET, not one relation. */
    REACHES("reaches", true, false),

    /** Inherited from feature 215: every dependency token lands inside an allowed package. */
    DEPENDS_ONLY_ON("depends-only-on", false, false),

    /** Inherited from feature 215: the subject's module is not in a dependency cycle. */
    NO_CYCLE("no-cycle", false, false),

    /** Inherited from feature 215: layer membership via module / architectural-role signal. */
    LIVES_IN_LAYER("lives-in-layer", false, false),

    /**
     * Feature 496 (FR-004): does the subject resolve to an indexed artifact? Subject only. CONFIRMED when it
     * resolves, SUBJECT_NOT_FOUND (with the nearest real candidates) when it does not; never REFUTED, because
     * absence from the index is not absence from the program. A signature-form ref ({@code Owner#name(params)})
     * asks the has-signature question (feature 456). Appended last so every earlier token keeps its place.
     */
    EXISTS("exists", false, false);

    /**
     * Bumped whenever the set above changes (FR-010). Echoed on every batch response. Feature 496 (FR-005): 2, since
     * {@link #EXISTS} was added.
     */
    public static final int VOCABULARY_VERSION = 2;

    private final String token;
    private final boolean takesObject;
    private final boolean takesSingleEdgeType;

    ClaimPredicate(String token, boolean takesObject, boolean takesSingleEdgeType) {
        this.token = token;
        this.takesObject = takesObject;
        this.takesSingleEdgeType = takesSingleEdgeType;
    }

    public String token() {
        return token;
    }

    /** True iff the predicate needs a second reference. */
    public boolean takesObject() {
        return takesObject;
    }

    /** True iff the predicate takes exactly one edge type ({@code edgeType}, singular). */
    public boolean takesSingleEdgeType() {
        return takesSingleEdgeType;
    }

    /**
     * True iff the predicate takes a SET of edge types ({@code edgeTypes}, plural). Only
     * {@link #REACHES} filters a path; passing the plural form to any other predicate, or the
     * singular form to this one, is a malformed claim rather than a silent coercion.
     */
    public boolean takesEdgeTypeSet() {
        return this == REACHES;
    }

    /** True iff the predicate was inherited from feature 215 and must keep its exact semantics. */
    public boolean isInherited() {
        return this == DEPENDS_ONLY_ON || this == NO_CYCLE || this == LIVES_IN_LAYER;
    }

    public static Optional<ClaimPredicate> fromToken(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.trim().toLowerCase(Locale.ROOT);
        for (ClaimPredicate p : values()) {
            if (p.token.equals(normalized)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    /** The accepted set, for the diagnostic that rejects an unknown predicate (FR-010). */
    public static String acceptedTokens() {
        StringBuilder sb = new StringBuilder();
        for (ClaimPredicate p : values()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(p.token);
        }
        return sb.toString();
    }
}
