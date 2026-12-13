package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.LinkTypeTier;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 371 — clustering's own frozen followed-set, replacing {@code ClusteringLinkContributionRegistry}.
 *
 * <p><b>Why clustering does not read the shared registry.</b> Feature 371 promoted the tier vocabulary
 * out of this module so ranking and the census could use it. The moment that projection carries every
 * plugin's declarations, a registry-driven {@code GraphProjection} would start weighting every newly
 * declared link type and filtering nodes by every newly declared artifact kind — silently changing
 * clustering as a side-effect of a vocabulary move. SC-013 forbids that.
 *
 * <p>So the split is: the shared registry answers <i>what tier is this type</i>; each consumer owns
 * <i>which types do I follow</i>. This class is clustering's answer, read from
 * {@code link-scope-baseline-clustering.json}, which records exactly what the seven pre-371
 * contributors declared — <b>13</b> link types and <b>17</b> artifact kinds.
 *
 * <p><b>This file is permanent, and it is a separate file from the ranking baseline for that reason.</b>
 * The ranking baseline dies when the {@code semanticGroupExpand} default flips; this one does not.
 * Keeping them in one file would have let that later feature delete both and silently reopen the
 * regression this class exists to prevent. Changing clustering's inputs is a separate, deliberate
 * decision — delete this class then, do not quietly widen it.
 */
public final class ClusteringLinkScope {

    private static final String RESOURCE = "/link-scope-baseline-clustering.json";

    private final Map<String, LinkTypeTier> linkTypeTiers;
    private final Map<String, String> artifactKindToPlugin;

    /**
     * Public because fixtures legitimately need a scope that is not the frozen production one —
     * {@code LeidenChainFixtureClusteringIT}'s cross-stack spine uses link types and artifact kinds
     * that do not appear in the frozen baseline, and rewriting the fixture onto frozen types would
     * change the topology it exists to exercise.
     */
    public ClusteringLinkScope(Map<String, LinkTypeTier> linkTypeTiers, Map<String, String> artifactKindToPlugin) {
        this.linkTypeTiers = Map.copyOf(linkTypeTiers);
        this.artifactKindToPlugin = Map.copyOf(artifactKindToPlugin);
    }

    /**
     * Loads the frozen clustering scope.
     *
     * <p><b>Fails loudly on an empty or missing file.</b> An empty scope would make
     * {@code GraphProjection} skip every edge and produce an empty projection — a silent, plausible
     * result that no downstream assertion distinguishes from "this corpus has no clusters".
     */
    public static ClusteringLinkScope frozen() {
        return fromJson(readResource(), RESOURCE);
    }

    /**
     * The parse and its refusal, separated from resource loading so both can be tested.
     *
     * <p>The empty-scope branch is the one that matters and it is unreachable through
     * {@link #frozen()}, whose resource is committed and pinned — so without this seam the refusal
     * would be untestable production code asserting the very failure mode this feature exists to
     * oppose. Package-private: callers use {@link #frozen()}.
     */
    static ClusteringLinkScope fromJson(JsonNode root, String source) {
        Map<String, LinkTypeTier> tiers = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : fields(root.path("linkTypeTiers"))) {
            tiers.put(e.getKey(), LinkTypeTier.valueOf(e.getValue().asText()));
        }
        Map<String, String> kinds = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : fields(root.path("artifactKindToPlugin"))) {
            kinds.put(e.getKey(), e.getValue().asText());
        }
        if (tiers.isEmpty() || kinds.isEmpty()) {
            throw new IllegalStateException(source + " has an empty linkTypeTiers or artifactKindToPlugin;"
                    + " refusing to cluster with an empty scope, which would yield an empty projection"
                    + " indistinguishable from a corpus with no clusters");
        }
        return new ClusteringLinkScope(tiers, kinds);
    }

    private static Iterable<Map.Entry<String, JsonNode>> fields(JsonNode node) {
        return () -> {
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            return it;
        };
    }

    /** The tier for {@code linkType}, or empty when clustering does not follow it. */
    public Optional<LinkTypeTier> linkWeightFor(String linkType) {
        return Optional.ofNullable(linkTypeTiers.get(linkType));
    }

    /** The artifact kinds clustering treats as nodes. */
    public Set<String> ownedArtifactKinds() {
        return artifactKindToPlugin.keySet();
    }

    /** Artifact kind to owning plugin, for the cross-stack bonus. */
    public Map<String, String> artifactKindToPlugin() {
        return artifactKindToPlugin;
    }

    /** The frozen tier map, for the parity test that pins it against the live registry. */
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return linkTypeTiers;
    }

    private static JsonNode readResource() {
        try (InputStream in = ClusteringLinkScope.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing classpath resource " + RESOURCE);
            }
            return new ObjectMapper().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
