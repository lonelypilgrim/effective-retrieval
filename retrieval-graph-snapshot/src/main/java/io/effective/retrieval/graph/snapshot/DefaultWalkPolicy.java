package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import java.util.List;

/**
 * Feature 490 (FR-013a, research R3): the ONE predicate that decides whether a link counts as a reference on an
 * unscoped walk or a liveness check. It reads the reserved {@link LinkFacetFields#DEFAULT_WALK} key only, so core
 * stays unaware of which plugin link type carries it (Constitution I).
 *
 * <p>Every call site is enumerated by {@code DefaultWalkPolicyCallSitesTest}: a walker added without a decision
 * fails that test.
 */
public final class DefaultWalkPolicy {

    private DefaultWalkPolicy() {
    }

    /**
     * @param link the link a walk is about to cross, or a liveness check is about to count
     * @param includeDefaultExcluded the surface's widen control ({@code impact}'s {@code includeImportOnly});
     *        {@code false} everywhere else
     * @return false only when the link is marked {@code defaultWalk: "exclude"} and the caller did not widen
     */
    public static boolean counts(Link link, boolean includeDefaultExcluded) {
        if (includeDefaultExcluded || link == null || link.fields() == null) {
            return true;
        }
        return !LinkFacetFields.DEFAULT_WALK_EXCLUDE.equals(link.fields().get(LinkFacetFields.DEFAULT_WALK));
    }

    /**
     * Feature 492 (research R4): whether the link is marked {@code defaultWalk: "leaf"}. The unscoped reverse walk
     * uses this to stop expansion. Feature 541 also requires it as a positive qualifier for a one-hop
     * test reference, alongside use sites and producer confirmation.
     */
    public static boolean leaf(Link link) {
        return link != null && link.fields() != null
                && LinkFacetFields.DEFAULT_WALK_LEAF.equals(link.fields().get(LinkFacetFields.DEFAULT_WALK));
    }

    /**
     * Feature 492 (research R5): the link's {@link LinkFacetFields#MEMBERS} as an immutable list of strings, or
     * {@code null} when absent, empty or not a list.
     */
    public static List<String> membersOf(Link link) {
        return stringsOf(link, LinkFacetFields.MEMBERS);
    }

    /**
     * The link's {@link LinkFacetFields#SITES} as an immutable list of strings, or {@code null} when the link
     * carries none (so rows that did not cross such a link stay byte-identical).
     */
    public static List<String> sitesOf(Link link) {
        return stringsOf(link, LinkFacetFields.SITES);
    }

    /**
     * Feature 493 (research R12): whether the link carries a non-empty {@link LinkFacetFields#SITES} list. That is
     * how a consumer recognises a type-reference link without naming any plugin link type. It does not allocate,
     * unlike {@link #sitesOf}.
     */
    public static boolean hasSites(Link link) {
        return link != null && link.fields() != null
                && link.fields().get(LinkFacetFields.SITES) instanceof List<?> sites && !sites.isEmpty();
    }

    private static List<String> stringsOf(Link link, String key) {
        if (link == null || link.fields() == null) {
            return null;
        }
        Object raw = link.fields().get(key);
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        return list.stream().map(String::valueOf).toList();
    }
}
