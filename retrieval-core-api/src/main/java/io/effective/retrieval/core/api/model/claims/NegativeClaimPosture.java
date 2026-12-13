package io.effective.retrieval.core.api.model.claims;

/**
 * Feature 321 (FR-018/FR-019/FR-020): whether absence of a link of some type in the graph licenses a
 * negative conclusion about the program.
 *
 * <p>ER's graph is <strong>closed with respect to itself</strong> — {@code linksFrom(id)} is a
 * complete enumeration of that artifact's outgoing links in this snapshot — but <strong>open with
 * respect to reality</strong>: whether the graph's edge set equals the program's depends entirely on
 * the producer for that link type. The knowledge-graph literature calls this the local-closed-world
 * assumption, and it holds <em>per relation</em>, never globally.
 *
 * <p>So this is declared by the plugin that owns the link type, and it defaults to {@link #OPEN}.
 * A plugin claims {@link #CLOSED} only when it can argue its producer enumerates the relation
 * completely by construction — typically because the relation is read off a declaration in the source
 * being parsed (a type's members, its superclass, its interface list). It is NOT defensible for
 * {@code calls} (reflection and unmodelled dynamic dispatch escape it), and emphatically not for
 * {@code writes}: the measured corpus carries nine {@code writes} links across 42,140 OpenMRS
 * artifacts, every one of them a lexical false positive.
 *
 * <p><strong>Merge rule</strong> (feature 321 T010): when two plugins declare the same link type,
 * the merged posture is {@link #OPEN} if <em>either</em> declares {@link #OPEN}. This is the inverse
 * of 268's {@code reportWhenDropped} OR-merge, and deliberately so — {@link #CLOSED} is the stronger
 * claim, so one owner declining to assert completeness must win.
 */
public enum NegativeClaimPosture {

    /**
     * The producer enumerates this relation completely. Absence in the graph licenses a negative
     * conclusion about the indexed program.
     */
    CLOSED("closed"),

    /**
     * The producer makes no completeness claim. Absence means "no such link was extracted" and
     * nothing more — it must never be read as "this does not happen in the program". The safe
     * default for every type that does not declare otherwise.
     */
    OPEN("open");

    private final String token;

    NegativeClaimPosture(String token) {
        this.token = token;
    }

    public String token() {
        return token;
    }

    /** The safe default for an undeclared link type (FR-019). */
    public static NegativeClaimPosture defaultPosture() {
        return OPEN;
    }

    /** FR-019 merge: OPEN wins, because CLOSED is the stronger claim. */
    public static NegativeClaimPosture merge(NegativeClaimPosture a, NegativeClaimPosture b) {
        return (a == CLOSED && b == CLOSED) ? CLOSED : OPEN;
    }
}
