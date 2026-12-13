package io.effective.retrieval.core.api.plugin;

/**
 * Feature 490 (research R3): reserved {@code Link.fields} keys that core reads without knowing which plugin
 * produced the link or what its type means. Core learns a field convention only, in the same spirit as
 * {@link LexicalLinkTypes#NAMESPACE} for link types: no plugin link type is named here or in any core reader.
 *
 * <ul>
 *   <li>{@link #DEFAULT_WALK} = {@link #DEFAULT_WALK_EXCLUDE}: an unscoped walk does not cross the link, and a
 *       liveness check does not count it. A request that names the link's type in an explicit link scope, or
 *       sets the surface's widen control (for {@code impact}: {@code includeImportOnly}), admits it.</li>
 *   <li>{@link #SITES}: a sorted list of site-kind strings the link aggregates. Walkers copy it onto the row
 *       that crossed the link as {@code linkSites}, so an agent can tell what kind of reference it is.</li>
 *   <li>{@link #DEFAULT_WALK} = {@link #DEFAULT_WALK_LEAF} (feature 492): the link counts, but the unscoped reverse
 *       walk reports its source as a row without expanding from it. Expansion is computed over the other links
 *       only, so adding leaf links never removes or moves a row the walk had without them, unless the node budget
 *       is exhausted (a leaf source takes a budget slot).</li>
 *   <li>{@link #MEMBERS} (feature 492): a sorted list of the source's member artifact ids that hold the link's
 *       sites. Walkers copy it onto the row as {@code linkMembers}.</li>
 * </ul>
 *
 * <p>Any plugin may set these keys. Today the Java source plugin sets both on its type-reference
 * links (an import-only link carries {@code defaultWalk: "exclude"}).
 *
 * <p><b>Consumer contract (feature 493, research R12).</b> A link carrying a non-empty {@link #SITES} list is a
 * <em>type-reference link</em>: its source names its target in source code. {@code validate_refactoring}'s
 * {@code java.type-reference} domain and the {@code depends-only-on} claim read every such link, whatever its type or
 * producer. With {@link #DEFAULT_WALK} = {@link #DEFAULT_WALK_EXCLUDE} it is an import-only reference: not a
 * dependent, and the evidence that a single-type import is unused. A plugin that sets {@link #SITES} on a link opts
 * that link into both consumers.
 */
public final class LinkFacetFields {

    /** The key whose value {@link #DEFAULT_WALK_EXCLUDE} marks a link as excluded from default walks. */
    public static final String DEFAULT_WALK = "defaultWalk";

    /**
     * The only value of {@link #DEFAULT_WALK} that excludes. Any other value, or no key, counts. On a link that also
     * carries {@link #SITES} it means more than "skip on walks": it marks an import-only reference, and
     * {@code depends-only-on} reads it as evidence that a single-type import naming the target is unused (feature 493).
     */
    public static final String DEFAULT_WALK_EXCLUDE = "exclude";

    /** The value of {@link #DEFAULT_WALK} that marks a link as a leaf on the unscoped reverse walk (492). */
    public static final String DEFAULT_WALK_LEAF = "leaf";

    /** The key holding the sorted list of site kinds a link aggregates. */
    public static final String SITES = "sites";

    /** The key holding the sorted list of the source's member ids that hold the link's sites (492). */
    public static final String MEMBERS = "members";

    private LinkFacetFields() {
    }
}
