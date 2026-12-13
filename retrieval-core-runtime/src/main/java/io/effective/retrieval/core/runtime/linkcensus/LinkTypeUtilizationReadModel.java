package io.effective.retrieval.core.runtime.linkcensus;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy;
import io.effective.retrieval.core.runtime.schema.AcceptedPacketExpansion;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 371 — the edge-utilization census: per link type, what was produced, what survived, and which
 * automatic operations follow it.
 *
 * <p><b>The consumed column reads the consumers themselves.</b> {@code followedBy} is computed by asking
 * {@link GraphExpansionReranker#effectiveScope} and {@link RelatedExpansionPolicy} directly, never from a
 * second copy of the group→follow matrix. A census that reimplemented the matrix would survive a change
 * to a consumer's followed set — which is the exact drift this instrument exists to detect, and what its
 * sabotage leg mutates.
 *
 * <p><b>It reuses the counts that already persist.</b> The produced column is
 * {@code IndexingManifest.linkTypeCounts} (feature 107), already written per generation and already read
 * by {@code quality_report} and {@code er index status}. No new counting path, and — deliberately — no
 * new call site for the unbounded whole-graph link scan, whose callers are statically allowlisted by a
 * contract test. (That audit is a text scan and does not skip comments, so naming the method here would
 * fail it — as the first draft of this javadoc did.)
 *
 * <p><b>It is an operator instrument, never evidence about the program.</b> An empty {@code followedBy}
 * is a statement about ER's own configuration. Per feature 321's register-wide finding, nothing it emits
 * may assert an absence in the indexed code.
 */
public final class LinkTypeUtilizationReadModel {

    /** The census output schema id. Bump it when a FIELD'S DEFINITION changes, not when a value does. */
    public static final String SCHEMA = "er.link-type-utilization/1";

    private static final String LEXICAL_PREFIX = "lexical.";

    private final LinkTypeGroupRegistry groups;
    private final RelatedExpansionPolicy packetPolicy;

    public LinkTypeUtilizationReadModel(LinkTypeGroupRegistry groups) {
        this.groups = groups;
        // Constructed EXACTLY as production constructs it. An earlier revision passed the tier
        // registry here and asked a widening overload — so the census reported packet expansion
        // following types production scores 0, because assemble_related_context accepts no controls
        // and could never reach that path (ROADMAP #119). The census must ask the consumer the
        // question the consumer is actually asked. Feature 501: production builds it from the registry's
        // accepted packet declarations (RetrievalRuntimeFactory), so the census does too.
        this.packetPolicy = new RelatedExpansionPolicy(groups.packetExpansions());
    }

    /**
     * @param registryTypes    link types the live {@code EdgeTypeRegistry} declares
     * @param manifestCounts   the bound generation's {@code linkTypeCounts}
     * @param inactiveTypes    types declared by plugins present in the build but inactive in the profile
     * @param snapshotCounts   surviving distinct-edge counts by type; may be empty when no snapshot was read
     * @param snapshotTruncated whether the bounded aggregation hit its budget
     * @param controls         the posture the census is computed under; the report names it
     */
    public LinkTypeUtilizationReport census(Set<String> registryTypes,
                                            Map<String, Integer> manifestCounts,
                                            Set<String> inactiveTypes,
                                            Map<String, Integer> snapshotCounts,
                                            boolean snapshotTruncated,
                                            String generationId,
                                            RetrievalControls controls) {

        // FR-018a: the type universe is the UNION of four sources. A disabled plugin's types are absent
        // from the live registry AND from the snapshot, so three sources alone would drop them entirely.
        Set<String> universe = new TreeSet<>();
        universe.addAll(registryTypes);
        universe.addAll(manifestCounts.keySet());
        universe.addAll(inactiveTypes);
        universe.addAll(snapshotCounts.keySet());

        // Feature 526: the scope production walks, the plugins' accepted follows included.
        Set<String> appendixScope =
                GraphExpansionReranker.effectiveScope(controls, groups.acceptedAppendixFollows().keySet());

        List<LinkTypeUtilizationRow> rows = new ArrayList<>();
        for (String type : universe) {
            Set<LinkTypeUtilizationRow.Source> sources = new LinkedHashSet<>();
            if (registryTypes.contains(type)) {
                sources.add(LinkTypeUtilizationRow.Source.REGISTRY);
            }
            if (manifestCounts.containsKey(type)) {
                sources.add(LinkTypeUtilizationRow.Source.MANIFEST);
            }
            if (inactiveTypes.contains(type)) {
                sources.add(LinkTypeUtilizationRow.Source.INACTIVE_PLUGIN);
            }
            if (snapshotCounts.containsKey(type) && !registryTypes.contains(type)) {
                sources.add(LinkTypeUtilizationRow.Source.SNAPSHOT_ONLY);
            }

            // -1, not 0: a type the manifest never mentions was not measured, which is a different fact
            // from a type it measured at zero. Collapsing them is how a census starts lying quietly.
            int produced = manifestCounts.getOrDefault(type, -1);

            LinkTypeUtilizationRow.SurvivingState survivingState;
            int surviving;
            if (type.startsWith(LEXICAL_PREFIX)) {
                // The unrestricted whole-graph aggregation excludes lexical.* by a shipped rule. Reporting
                // 0 here would be a measurement claim the aggregation never made.
                survivingState = LinkTypeUtilizationRow.SurvivingState.EXCLUDED_BY_RULE;
                surviving = -1;
            } else if (snapshotCounts.isEmpty()) {
                survivingState = LinkTypeUtilizationRow.SurvivingState.NOT_COUNTED;
                surviving = -1;
            } else if (snapshotTruncated) {
                survivingState = LinkTypeUtilizationRow.SurvivingState.TRUNCATED;
                surviving = snapshotCounts.getOrDefault(type, 0);
            } else {
                survivingState = LinkTypeUtilizationRow.SurvivingState.COUNTED;
                surviving = snapshotCounts.getOrDefault(type, 0);
            }

            LinkTypeTier tier = groups.tierOf(type).orElse(null);
            String declaringPlugin = groups.declaringPlugin(type).orElse(null);

            rows.add(new LinkTypeUtilizationRow(type, sources, produced, surviving, survivingState,
                    tier, declaringPlugin, followedBy(type, appendixScope, controls)));
        }

        rows.sort(Comparator.comparing(LinkTypeUtilizationRow::linkType));
        // The report carries WHETHER each derived count was measurable, not just its value. A count
        // that is structurally zero because its input was absent must never be published as a finding.
        return new LinkTypeUtilizationReport(SCHEMA, generationId, controls.semanticGroupExpand(),
                !snapshotCounts.isEmpty(), !inactiveTypes.isEmpty(), rows);
    }

    /**
     * The consumers that follow {@code type}, read from the consumers themselves.
     *
     * <p>Order is fixed rather than derived so two censuses diff cleanly.
     */
    private List<String> followedBy(String type, Set<String> appendixScope, RetrievalControls controls) {
        List<String> followed = new ArrayList<>();
        if (appendixScope.contains(type)) {
            followed.add("graph-appendix");
            // Feature 526: a type in scope only because a plugin declared it names that plugin, as 501's packet
            // declarations do. A refused declaration is not in the accepted map, so it names nobody.
            String declaredBy = groups.acceptedAppendixFollows().get(type);
            if (declaredBy != null) {
                followed.add("graph-appendix:" + declaredBy);
            }
        }
        // 2-arg, frozen-only: the packet consumer has no widening path, so the control cannot move
        // this column. The appendix column above is the only one the control affects, and that is the
        // truth the census must report.
        if (packetPolicy.follows(RelatedIntent.UNDERSTAND, type)) {
            followed.add("packet-understand");
        }
        if (packetPolicy.follows(RelatedIntent.MODIFY, type)) {
            followed.add("packet-modify");
        }
        // Feature 501: each declaration the policy accepted, after the baseline values, naming its plugin.
        for (AcceptedPacketExpansion accepted : packetPolicy.declared()) {
            PacketExpansionDeclaration declaration = accepted.declaration();
            if (declaration.linkType().equals(type)) {
                followed.add("packet-" + declaration.intent().name().toLowerCase(Locale.ROOT) + ":"
                        + declaration.direction().name().toLowerCase(Locale.ROOT) + ":" + accepted.pluginId());
            }
        }
        return List.copyOf(followed);
    }

    /** Groups the registry's declared types by tier, empty tiers included (FR-019). */
    public Map<LinkTypeTier, Set<String>> tierMembership() {
        Map<LinkTypeTier, Set<String>> byTier = new TreeMap<>();
        for (LinkTypeTier tier : LinkTypeTier.values()) {
            byTier.put(tier, groups.typesInTier(tier));
        }
        return byTier;
    }
}
