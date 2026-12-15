package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 371 — the single aggregated projection of plugin-declared link-type semantics.
 *
 * <p>This is the <b>only</b> {@code ServiceLoader} scan of {@link LinkTypeSemanticContribution} in
 * the reactor (asserted by an audit test). Two independent scans of one SPI is how a type-to-tier map
 * drifts: the conflict rule would apply in one and not the other, so the census and clustering could
 * disagree about {@code has_risk} (four owners) while each looked correct in isolation.
 *
 * <p><b>This class answers "what tier is this link type?" and nothing else.</b> It deliberately does
 * <i>not</i> decide which types a consumer follows — each consumer owns its own followed-set. Merging
 * those two questions is what would have made the clustering projection silently begin weighting
 * every newly declared type the moment the vocabulary was shared.
 *
 * <p>Feature 501 adds the plugins' packet-expansion declarations, resolved by the same ownership and plugin-id
 * rules. The registry still only resolves them; {@code RelatedExpansionPolicy} decides what a packet follows.
 *
 * <p>Contract, including the exact diagnostic strings:
 * {@code specs/371-link-type-semantic-groups/contracts/semantic-contribution-spi.md}.
 */
public final class LinkTypeGroupRegistry {

    public static final String CODE_CONFLICT = "linktype.group.conflict";
    public static final String CODE_UNOWNED = "linktype.group.unowned";
    public static final String CODE_DUPLICATE_PLUGIN_ID = "linktype.group.duplicate_plugin_id";
    /** Feature 501: a packet-expansion declaration for a link type the plugin does not own. */
    public static final String CODE_PACKET_UNOWNED = "linktype.packet.unowned";
    /** Feature 501: two owners declare one (type, intent, direction) at different weights. */
    public static final String CODE_PACKET_CONFLICT = "linktype.packet.conflict";
    /** Feature 501: a declaration for a type the frozen baseline already follows (raised by the packet policy). */
    public static final String CODE_PACKET_BASELINE_COLLISION = "linktype.packet.baseline_collision";
    /** Feature 501: an understand/incoming declaration, which the understand walk never reads (packet policy). */
    public static final String CODE_PACKET_UNSUPPORTED = "linktype.packet.unsupported";
    /** Feature 526: an appendix-follow declaration for a link type the plugin does not own. */
    public static final String CODE_APPENDIX_UNOWNED = "linktype.appendix.unowned";
    /** Feature 526: an appendix-follow declaration for a type the frozen appendix scope already follows. */
    public static final String CODE_APPENDIX_BASELINE_COLLISION = "linktype.appendix.baseline_collision";
    /** Feature 529: a served-field declaration for a link type the plugin does not own (one line per key). */
    public static final String CODE_FIELDS_UNOWNED = "linktype.fields.unowned";
    /** Feature 529: a served-field key core reserves ({@code LinkFacetFields}). */
    public static final String CODE_FIELDS_RESERVED_KEY = "linktype.fields.reserved_key";
    /** Feature 529: a blank served-field key. */
    public static final String CODE_FIELDS_BLANK_KEY = "linktype.fields.blank_key";

    /** Accepted packet declarations: by link type, then intent, then direction. */
    private static final Comparator<PacketExpansionDeclaration> PACKET_KEY_ORDER = Comparator
            .comparing(PacketExpansionDeclaration::linkType)
            .thenComparing(PacketExpansionDeclaration::intent)
            .thenComparing(PacketExpansionDeclaration::direction);

    private final OwnershipOracle ownership;
    private final Map<String, LinkTypeSemanticContribution> uniqueProviders = new LinkedHashMap<>();
    private final Map<String, LinkTypeTier> typeToTier;
    private final Map<String, String> typeToDeclaringPlugin;
    private final Map<LinkTypeTier, Set<String>> tierToTypes;
    private final Set<String> ownedArtifactKinds;
    private final Map<String, String> artifactKindToPlugin;
    private final List<String> diagnostics;
    private final List<AcceptedPacketExpansion> packetExpansions;
    private final Map<String, String> acceptedAppendixFollows;
    private final Map<String, List<String>> acceptedServedLinkFields;

    /**
     * @param contributions the declarations, in any order — resolution is by plugin id, never by
     *                      arrival, so the caller's ordering cannot change the outcome
     * @param ownsLinkType  the ownership oracle: {@code (pluginId, linkType)} is true when that
     *                      plugin declares the type in its {@code PluginDescriptor.linkTypes()}
     */
    public LinkTypeGroupRegistry(Collection<LinkTypeSemanticContribution> contributions,
                                 OwnershipOracle ownsLinkType) {
        Map<String, LinkTypeTier> tiers = new TreeMap<>();
        Map<String, String> declaredBy = new TreeMap<>();
        Set<String> kinds = new LinkedHashSet<>();
        Map<String, String> kindToPlugin = new LinkedHashMap<>();
        List<String> diags = new ArrayList<>();
        Map<PacketExpansionDeclaration, AcceptedPacketExpansion> packets = new TreeMap<>(PACKET_KEY_ORDER);
        Map<String, String> appendix = new TreeMap<>();
        Map<String, List<String>> servedFields = new TreeMap<>();

        // Sort by plugin id FIRST, so the winner is a property of the declarations rather than of the
        // classpath. The clustering registry this replaces took first-arrival, which varies with
        // ServiceLoader ordering; plugin-id order is strictly stronger.
        List<LinkTypeSemanticContribution> ordered = new ArrayList<>(contributions);
        ordered.sort(Comparator.comparing(LinkTypeSemanticContribution::pluginId,
                Comparator.nullsLast(Comparator.naturalOrder())));

        ownership = ownsLinkType;
        Set<String> seenPluginIds = new LinkedHashSet<>();
        for (LinkTypeSemanticContribution contribution : ordered) {
            String pluginId = contribution.pluginId();
            if (seenPluginIds.add(pluginId)) {
                uniqueProviders.put(pluginId, contribution);
            } else {
                uniqueProviders.remove(pluginId);
                diags.add(CODE_DUPLICATE_PLUGIN_ID + ": plugin id '" + pluginId
                        + "' reported by more than one contribution");
            }
            for (String kind : contribution.ownedArtifactKinds()) {
                kinds.add(kind);
                // First declarer in plugin-id order owns the kind, matching the tier rule. The
                // clustering cross-stack bonus reads this, so a non-deterministic winner here would
                // make clustering weights depend on classpath order.
                kindToPlugin.putIfAbsent(kind, pluginId);
            }

            Map<String, LinkTypeTier> declared = new TreeMap<>(contribution.linkTypeTiers());
            for (Map.Entry<String, LinkTypeTier> entry : declared.entrySet()) {
                String type = entry.getKey();
                LinkTypeTier tier = entry.getValue();

                if (!ownsLinkType.owns(pluginId, type)) {
                    diags.add(CODE_UNOWNED + ": plugin '" + pluginId
                            + "' declared tier for link type '" + type + "' it does not own; ignored");
                    continue;
                }

                LinkTypeTier existing = tiers.get(type);
                if (existing == null) {
                    tiers.put(type, tier);
                    declaredBy.put(type, pluginId);
                } else if (existing != tier) {
                    // Ordered by plugin id, so the incumbent is always the winner. Reported anyway: a
                    // silent disagreement between two plugins about an edge's strength is exactly what
                    // an operator needs to see.
                    diags.add(CODE_CONFLICT + ": link type '" + type + "' declared " + existing
                            + " by '" + declaredBy.get(type) + "' and " + tier + " by '" + pluginId
                            + "'; '" + declaredBy.get(type) + "' wins by plugin-id order");
                }
                // An identical tier from a second owner is agreement, not a conflict: `has_risk` has
                // four owners and `tests` two, and agreement is the expected case, not an anomaly.
            }
            mergePackets(pluginId, contribution.packetExpansions(), ownsLinkType, packets, diags);
            mergeAppendixFollows(pluginId, contribution.appendixFollows(), ownsLinkType, appendix, diags);
            mergeServedLinkFields(pluginId, contribution.servedLinkFields(), ownsLinkType, servedFields, diags);
        }

        Map<LinkTypeTier, Set<String>> byTier = new LinkedHashMap<>();
        for (LinkTypeTier tier : LinkTypeTier.values()) {
            // Every tier is present even when empty: an omitted tier is indistinguishable from an
            // unknown one (FR-019).
            byTier.put(tier, new LinkedHashSet<>());
        }
        tiers.forEach((type, tier) -> byTier.get(tier).add(type));

        this.typeToTier = Map.copyOf(tiers);
        this.typeToDeclaringPlugin = Map.copyOf(declaredBy);
        this.tierToTypes = Map.copyOf(byTier);
        this.ownedArtifactKinds = Set.copyOf(kinds);
        this.artifactKindToPlugin = Map.copyOf(kindToPlugin);
        this.diagnostics = List.copyOf(diags);
        this.packetExpansions = List.copyOf(packets.values());
        this.acceptedAppendixFollows = Collections.unmodifiableMap(appendix);
        this.acceptedServedLinkFields = Collections.unmodifiableMap(servedFields);
    }

    /** Feature 529: the {@code Link.fields} keys core reads itself, so no plugin may declare them as served fields. */
    private static final Set<String> RESERVED_FIELD_KEYS = Set.of(LinkFacetFields.SITES, LinkFacetFields.MEMBERS,
            LinkFacetFields.DEFAULT_WALK);

    /**
     * Feature 529 (FR-002): one plugin's served-field declarations. A type the plugin does not own is refused whole,
     * one line per declared key; a blank or reserved key is refused alone and the type keeps its other keys; a key is
     * trimmed and a duplicate collapses to its first occurrence. Types are visited sorted, so the lines are in a
     * stable order; the first owner in plugin-id order is recorded. A refusal is a line, never a startup failure.
     */
    private static void mergeServedLinkFields(String pluginId, Map<String, List<String>> declared,
                                              OwnershipOracle ownsLinkType, Map<String, List<String>> accepted,
                                              List<String> diags) {
        for (Map.Entry<String, List<String>> entry : new TreeMap<>(declared == null ? Map.of() : declared)
                .entrySet()) {
            String type = entry.getKey();
            List<String> keys = entry.getValue() == null ? List.of() : entry.getValue();
            if (!ownsLinkType.owns(pluginId, type)) {
                for (String key : keys) {
                    diags.add(CODE_FIELDS_UNOWNED + ": plugin '" + pluginId + "' declared served field '" + key
                            + "' for link type '" + type + "' it does not own; ignored");
                }
                continue;
            }
            java.util.LinkedHashSet<String> kept = new java.util.LinkedHashSet<>();
            for (String raw : keys) {
                String key = raw == null ? "" : raw.trim();
                if (key.isEmpty()) {
                    diags.add(CODE_FIELDS_BLANK_KEY + ": plugin '" + pluginId
                            + "' declared a blank served field for link type '" + type + "'; ignored");
                } else if (RESERVED_FIELD_KEYS.contains(key)) {
                    diags.add(CODE_FIELDS_RESERVED_KEY + ": plugin '" + pluginId + "' declared served field '" + key
                            + "' for link type '" + type + "', which core reserves; ignored");
                } else {
                    kept.add(key);
                }
            }
            if (!kept.isEmpty()) {
                accepted.putIfAbsent(type, List.copyOf(kept));
            }
        }
    }

    /**
     * Feature 526: one plugin's appendix-follow declarations. Owned types only; a type the frozen appendix scope
     * already follows is refused, so a declaration can only widen the walk; the first owner in plugin-id order is
     * recorded, and a second owner of the same type is agreement (a set has no value to disagree on).
     */
    private static void mergeAppendixFollows(String pluginId, Set<String> declared, OwnershipOracle ownsLinkType,
                                             Map<String, String> accepted, List<String> diags) {
        Set<String> frozen = RankingScopeBaseline.frozen().appendixScope();
        for (String type : new TreeSet<>(declared == null ? Set.of() : declared)) {
            if (!ownsLinkType.owns(pluginId, type)) {
                diags.add(CODE_APPENDIX_UNOWNED + ": plugin '" + pluginId
                        + "' declared an appendix follow for link type '" + type + "' it does not own; ignored");
            } else if (frozen.contains(type)) {
                diags.add(CODE_APPENDIX_BASELINE_COLLISION + ": plugin '" + pluginId
                        + "' declared an appendix follow for link type '" + type
                        + "', which the frozen appendix scope already follows; ignored");
            } else {
                accepted.putIfAbsent(type, pluginId);
            }
        }
    }

    /**
     * Feature 501: one plugin's packet-expansion declarations, merged by the tier rules — owned types only, the
     * first plugin in id order wins a key, and an identical declaration from a second owner is agreement.
     */
    private static void mergePackets(String pluginId, List<PacketExpansionDeclaration> declared,
                                     OwnershipOracle ownsLinkType,
                                     Map<PacketExpansionDeclaration, AcceptedPacketExpansion> packets,
                                     List<String> diags) {
        List<PacketExpansionDeclaration> ordered = new ArrayList<>(declared == null ? List.of() : declared);
        ordered.sort(PACKET_KEY_ORDER);
        for (PacketExpansionDeclaration declaration : ordered) {
            String type = declaration.linkType();
            if (!ownsLinkType.owns(pluginId, type)) {
                diags.add(CODE_PACKET_UNOWNED + ": plugin '" + pluginId
                        + "' declared packet expansion for link type '" + type + "' it does not own; ignored");
                continue;
            }
            AcceptedPacketExpansion existing = packets.get(declaration);
            if (existing == null) {
                packets.put(declaration, new AcceptedPacketExpansion(declaration, pluginId));
            } else if (existing.declaration().weightBp() != declaration.weightBp()) {
                diags.add(CODE_PACKET_CONFLICT + ": link type '" + type + "' "
                        + declaration.intent().name().toLowerCase(Locale.ROOT) + "/"
                        + declaration.direction().name().toLowerCase(Locale.ROOT) + " declared weight "
                        + existing.declaration().weightBp() + " by '" + existing.pluginId() + "' and "
                        + declaration.weightBp() + " by '" + pluginId + "'; '" + existing.pluginId()
                        + "' wins by plugin-id order");
            }
        }
    }

    /** The single reactor-wide scan. */
    public static LinkTypeGroupRegistry fromServiceLoader(ClassLoader classLoader,
                                                          OwnershipOracle ownsLinkType) {
        List<LinkTypeSemanticContribution> contributions = new ArrayList<>();
        ServiceLoader.load(LinkTypeSemanticContribution.class, classLoader).forEach(contributions::add);
        return new LinkTypeGroupRegistry(contributions, ownsLinkType);
    }

    /**
     * The production entry point: scans contributions AND builds the ownership oracle from the loaded
     * plugins' own {@code PluginDescriptor.linkTypes()}.
     *
     * <p>Callers previously passed {@link OwnershipOracle#permissive()} here, which meant D9's
     * unowned-declaration rule — a plugin declaring a tier for a link type it does not own is ignored
     * with a coded diagnostic — <b>never fired in production</b>. The rule was implemented, tested, and
     * inert: a stray declaration would have been honoured as a real membership. This overload exists so
     * the oracle is wired by default rather than by remembering to pass it.
     *
     * <p>A plugin that declares no link types owns none; its contributions are therefore all ignored,
     * which is the correct reading of "you may only describe your own vocabulary".
     */
    public static LinkTypeGroupRegistry fromServiceLoader(ClassLoader classLoader) {
        return fromServiceLoader(classLoader, ownership(ServiceLoader.load(RetrievalPlugin.class, classLoader)));
    }

    static OwnershipOracle ownership(Iterable<RetrievalPlugin> plugins) {
        Map<String, Set<String>> owned = new LinkedHashMap<>();
        Set<String> ambiguous = new LinkedHashSet<>();
        for (var plugin : plugins) {
            var descriptor = plugin.descriptor();
            if (descriptor == null || descriptor.linkTypes() == null) continue;
            owned.merge(descriptor.id(), Set.copyOf(descriptor.linkTypes()), (a, b) -> {
                ambiguous.add(descriptor.id());
                Set<String> union = new LinkedHashSet<>(a);
                union.addAll(b);
                return union;
            });
        }
        return new OwnershipOracle() {
            public boolean owns(String producer, String type) {
                return owned.getOrDefault(producer, Set.of()).contains(type);
            }
            public boolean unique(String producer) {
                return !ambiguous.contains(producer);
            }
        };
    }

    public boolean confirmsTypeUse(Link link) {
        var contributor = uniqueProviders.get(link.producer());
        return contributor != null && ownership.unique(link.producer())
                && ownership.owns(link.producer(), link.type()) && contributor.confirmsTypeUse(link);
    }

    /** The tier declared for {@code linkType}, or empty when no plugin declared one. */
    public Optional<LinkTypeTier> tierOf(String linkType) {
        return Optional.ofNullable(typeToTier.get(linkType));
    }

    /**
     * Every link type declared into {@code tier}, empty set when none — never absent (FR-019).
     */
    public Set<String> typesInTier(LinkTypeTier tier) {
        return tierToTypes.getOrDefault(tier, Set.of());
    }

    /** Every link type carrying a declaration, in sorted order. */
    public Set<String> declaredTypes() {
        return new LinkedHashSet<>(new TreeMap<>(typeToTier).keySet());
    }

    /** Which plugin's declaration is in force for {@code linkType}. */
    public Optional<String> declaringPlugin(String linkType) {
        return Optional.ofNullable(typeToDeclaringPlugin.get(linkType));
    }

    /** Artifact kinds owned by contributing plugins — clustering's node filter. */
    public Set<String> ownedArtifactKinds() {
        return ownedArtifactKinds;
    }

    /**
     * Artifact kind to the plugin that owns it — clustering's cross-stack bonus reads this.
     *
     * <p>Resolved by plugin-id order like the tiers, so a kind claimed by two plugins does not make
     * clustering weights depend on classpath ordering.
     */
    public Map<String, String> artifactKindToPlugin() {
        return artifactKindToPlugin;
    }

    /**
     * Feature 501: the accepted packet-expansion declarations, by link type, then intent, then direction. Which of
     * them a packet follows is {@code RelatedExpansionPolicy}'s decision, not this registry's.
     */
    public List<AcceptedPacketExpansion> packetExpansions() {
        return packetExpansions;
    }

    /**
     * Feature 526: the accepted appendix-follow declarations, link type to the plugin recorded for it, in link-type
     * order. The search appendix walks these in reverse beside the frozen scope whenever {@code graphExpand} is on.
     */
    public Map<String, String> acceptedAppendixFollows() {
        return acceptedAppendixFollows;
    }

    /** Feature 529: accepted served-field declarations, link type → served keys in order (types sorted). */
    public Map<String, List<String>> acceptedServedLinkFields() {
        return acceptedServedLinkFields;
    }

    /** Coded diagnostics raised while merging, in emission order. */
    public List<String> diagnostics() {
        return diagnostics;
    }

    /** {@code (pluginId, linkType)} to owns. */
    @FunctionalInterface
    public interface OwnershipOracle {
        boolean owns(String pluginId, String linkType);

        default boolean unique(String pluginId) { return true; }

        /** An oracle that accepts everything — for fixtures that carry no descriptors. */
        static OwnershipOracle permissive() {
            return (pluginId, linkType) -> true;
        }

        /** Builds an oracle from a {@code pluginId -> declared link types} map. */
        static OwnershipOracle of(Map<String, Set<String>> declaredByPlugin) {
            return (pluginId, linkType) ->
                    declaredByPlugin.getOrDefault(pluginId, Set.of()).contains(linkType);
        }
    }
}
