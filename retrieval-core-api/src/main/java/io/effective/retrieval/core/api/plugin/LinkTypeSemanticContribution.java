package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.LinkTypeTier;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the SPI through which a plugin declares what its link types <i>mean</i>, so that
 * generic core consumers can follow them without core naming them.
 *
 * <p>Promoted from {@code retrieval-cluster-api}'s {@code ClusteringLinkContribution}, which was this
 * mechanism confined to clustering. There is exactly <b>one</b> SPI FQN and exactly one
 * {@code ServiceLoader} scan of it in the reactor; the clustering registry was deleted rather than
 * kept as an alias, because {@code ServiceLoader.load(Alias.class)} does not find providers
 * registered under a different name and an alias would have silently zeroed every contribution.
 *
 * <p><b>Why this shape and not an optional field on {@code EdgeTypeDeclaration}.</b> That record has
 * been extended additively twice — {@code reportWhenDropped} (feature 268) and
 * {@code negativeClaimPosture} (feature 321) — each with a back-compat constructor and a safe
 * default. Measured at HEAD when feature 371 was planned: <b>zero</b> plugins set
 * {@code reportWhenDropped} to {@code true} and <b>zero</b> declare {@code CLOSED}. Both mechanisms
 * ship unpopulated. An SPI method is a positive act a plugin author cannot silently skip; an optional
 * record component defaults quietly to nothing. Feature 371 is graded on population for the same
 * reason.
 *
 * <p><b>Ownership.</b> A contribution may only declare link types its own plugin owns, per
 * {@link io.effective.retrieval.core.api.model.PluginDescriptor#linkTypes()}. A declaration for an
 * unowned type is ignored with a coded diagnostic rather than merged — otherwise a stray declaration
 * would be indistinguishable from a real membership.
 */
public interface LinkTypeSemanticContribution {

    /** The declaring plugin's id. Also the stable tie-break key when two plugins declare one type. */
    String pluginId();

    /** Positive confirmation of a recorded type use, beyond generic walk facets. No resolution or I/O. */
    default boolean confirmsTypeUse(io.effective.retrieval.core.api.model.Link link) {
        return false;
    }

    /**
     * Link type name to its semantic tier. Only types this plugin owns; unowned entries are ignored
     * with a diagnostic.
     */
    Map<String, LinkTypeTier> linkTypeTiers();

    /**
     * The artifact kinds this plugin owns.
     *
     * <p>Carried over from the clustering SPI this interface was promoted from, and <b>not</b>
     * incidental: {@code GraphProjection} filters the artifact set by these kinds, so dropping the
     * method during promotion would have silently narrowed clustering's node set. It is about
     * artifact kinds rather than link types and so sits slightly outside this interface's name; that
     * is the honest cost of promoting a real, populated SPI instead of minting a clean new one beside
     * it. A plugin with no clustered kinds returns an empty set.
     */
    Set<String> ownedArtifactKinds();

    /**
     * Feature 501: the link types this plugin asks context-packet expansion to follow beyond the frozen baseline.
     *
     * <p>A default method on this SPI rather than a second SPI, because feature 371 made this the one interface
     * through which a plugin says what its link types mean, read by exactly one {@code ServiceLoader} scan. Only
     * types the plugin owns are accepted ({@code linktype.packet.unowned} otherwise), and a type the frozen
     * baseline already follows is refused ({@code linktype.packet.baseline_collision}). Empty by default: a plugin
     * that declares nothing changes no packet.
     */
    default List<PacketExpansionDeclaration> packetExpansions() {
        return List.of();
    }

    /**
     * Feature 526: the link types this plugin asks the search graph appendix to follow, in reverse, beside the frozen
     * appendix scope.
     *
     * <p>The 501 shape: read in the same {@code ServiceLoader} scan, only types the plugin owns are accepted
     * ({@code linktype.appendix.unowned} otherwise), and a type the frozen scope already follows is refused
     * ({@code linktype.appendix.baseline_collision}), so a declaration can only widen the walk. An accepted type is
     * followed whenever {@code graphExpand} is on, under the walk's existing seeds, quota, cap and placement. Empty by
     * default: a plugin that declares nothing changes no search.
     */
    default Set<String> appendixFollows() {
        return Set.of();
    }

    /**
     * Feature 529: for each link type this plugin owns, the {@code Link.fields} keys that graph responses may serve, in
     * the order they are served.
     *
     * <p>The 526 shape: read in the same {@code ServiceLoader} scan; a type the plugin does not own is refused
     * ({@code linktype.fields.unowned}), and so are a blank key ({@code linktype.fields.blank_key}) and a key core
     * reserves in {@link LinkFacetFields} ({@code linktype.fields.reserved_key}). {@code impact}, {@code traverse} and
     * {@code explain_related} copy the accepted keys present on a crossed link onto the row, path or hop as
     * {@code linkFields}; no other key of {@code Link.fields} is ever served. Empty by default: a plugin that declares
     * nothing changes no response.
     */
    default Map<String, List<String>> servedLinkFields() {
        return Map.of();
    }
}
