package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.runtime.schema.AcceptedPacketExpansion;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 180 (FR-017/FR-018) — the intent → followed-edge-type policy, expressed as DATA keyed by 178
 * {@code EdgeTypeRegistry} edge-type names (so an 178 rename is a one-line data edit + a failing check, not
 * scattered string edits). Each followed edge type carries a deterministic per-edge-type weight in basis
 * points. {@code maxDepth=2} (bounded ≤2-hop). 180 OWNS the registry validation (FR-017) — 178 ships NO
 * production runtime diagnostic — via {@link #validate(EdgeTypeRegistry)}, which fails fast on any policy
 * key the registry does not declare.
 *
 * <p>Insertion-ordered {@link LinkedHashMap} tables (NO {@code Map.of}/{@code Map.copyOf} — the 173
 * hash-seed lesson; iteration order must be canonical across JVMs).
 *
 * <p><b>Feature 371.</b> The two tables moved out of this class into
 * {@code link-scope-baseline-ranking.json}: fourteen of their twenty-nine keys are namespaced
 * plugin-defined link types, which Principle II forbids core from enumerating. The tables' CONTENT is
 * unchanged, so packet expansion is byte-identical to the pre-371 build.
 *
 * <p><b>Feature 371 deliberately does NOT add tier-driven widening here, and the reason is
 * structural.</b> An earlier revision did: a three-argument {@code weightBp(intent, type,
 * semanticGroupExpand)} that fell back to a plugin-declared tier. The final diff review established
 * that no production caller could ever pass {@code true} — {@code assemble_related_context} accepts
 * <b>no retrieval controls at all</b> (no {@code graphExpand}, no {@code semanticGroupExpand}), which
 * is open ROADMAP row <b>#119</b>. Shipping an API nothing can reach would have been exactly the
 * vacuity this feature was built to oppose, and worse, the census was reading that unreachable path
 * and would have reported packet expansion following types production scores {@code 0}. The API was
 * removed rather than left as decoration; packet widening is filed as its own row behind #119.
 *
 * <p><b>Feature 501: plugin-declared expansion, on the shipped default.</b> A plugin may declare, for a link type
 * it owns, that packet expansion follows it under one intent and direction
 * ({@link io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution#packetExpansions()}). This is not
 * the widening 371 removed: no request control reaches it, and {@link #rule} takes none. The runtime factory
 * builds this policy once from the registry and injects it into the production path, and the census asks the same
 * policy. The frozen tables are not edited. A declaration for a type they already name is refused with
 * {@link #CODE_BASELINE_COLLISION}, so no existing weight or direction can move, and a policy with no declaration
 * answers exactly as before. A declared rule is followed from the seeds only (hop 1).
 */
public final class RelatedExpansionPolicy {

    public static final int MAX_DEPTH = 2;

    /** Feature 501: a declaration for a type the frozen baseline already follows is refused. */
    // The codes live in the registry beside the other linktype.packet.* codes. This file is a 371 scope consumer, and
    // its source must hold no dotted literal (ScopeConsumerNamespacedLinkTypeAuditTest).
    public static final String CODE_BASELINE_COLLISION = LinkTypeGroupRegistry.CODE_PACKET_BASELINE_COLLISION;
    /** Feature 501: an {@code understand}/{@code incoming} declaration, which the understand walk never reads. */
    public static final String CODE_UNSUPPORTED = LinkTypeGroupRegistry.CODE_PACKET_UNSUPPORTED;

    /**
     * Feature 501 (FR-001a): the link types {@code modify} also follows INCOMING, frozen with the tables. These two
     * names were hard-coded in {@code RelatedContextGraph.scan} before 501; they moved here unchanged, so the walk
     * names no link type and this pre-501 behaviour is data beside the tables it qualifies.
     */
    public static final List<String> BASELINE_INCOMING_MODIFY = List.of("calls", "tests");

    /** A coarse per-kind candidate cap so a high fan-out hub (e.g. 433 callers) cannot flood the packet. */
    private static final int DEFAULT_PER_KIND_CAP = 12;
    private static final Map<String, Integer> PER_KIND_CAP = perKindCaps();

    private final Map<String, Integer> understandPolicy;
    private final Map<String, Integer> modifyPolicy;
    private final Map<RelatedIntent, Map<Direction, Map<String, EdgeRule>>> rules = new EnumMap<>(RelatedIntent.class);
    private final List<AcceptedPacketExpansion> declared;
    private final List<String> diagnostics;

    /** Feature 501: how one link type is followed under one intent and direction. */
    public record EdgeRule(int weightBp, boolean declared) {
    }

    /** The frozen baseline alone: every answer is byte-identical to the pre-501 policy. */
    public RelatedExpansionPolicy() {
        this(List.of());
    }

    /** Feature 501: the frozen baseline plus the registry's accepted declarations, in their order. */
    public RelatedExpansionPolicy(List<AcceptedPacketExpansion> accepted) {
        RankingScopeBaseline baseline = RankingScopeBaseline.frozen();
        this.understandPolicy = baseline.packetUnderstand();
        this.modifyPolicy = baseline.packetModify();
        for (RelatedIntent intent : RelatedIntent.values()) {
            Map<Direction, Map<String, EdgeRule>> byDirection = new EnumMap<>(Direction.class);
            Map<String, EdgeRule> outgoing = new LinkedHashMap<>();
            policy(intent).forEach((type, weight) -> outgoing.put(type, new EdgeRule(weight, false)));
            Map<String, EdgeRule> incoming = new LinkedHashMap<>();
            if (intent == RelatedIntent.MODIFY) {
                for (String type : BASELINE_INCOMING_MODIFY) {
                    incoming.put(type, outgoing.get(type));
                }
            }
            byDirection.put(Direction.OUTGOING, outgoing);
            byDirection.put(Direction.INCOMING, incoming);
            rules.put(intent, byDirection);
        }
        List<AcceptedPacketExpansion> kept = new ArrayList<>();
        List<String> diags = new ArrayList<>();
        for (AcceptedPacketExpansion expansion : accepted) {
            PacketExpansionDeclaration declaration = expansion.declaration();
            String type = declaration.linkType();
            if (understandPolicy.containsKey(type) || modifyPolicy.containsKey(type)) {
                diags.add(CODE_BASELINE_COLLISION + ": plugin '" + expansion.pluginId()
                        + "' declared packet expansion for link type '" + type
                        + "', which the frozen baseline already follows; ignored");
                continue;
            }
            // The understand walk scans outgoing links only, so such a rule would be reported as followed, inert.
            if (intentOf(declaration.intent()) == RelatedIntent.UNDERSTAND
                    && declaration.direction() == Direction.INCOMING) {
                diags.add(CODE_UNSUPPORTED + ": plugin '" + expansion.pluginId()
                        + "' declared packet expansion for link type '" + type
                        + "' as understand/incoming, which the understand walk never reads; ignored");
                continue;
            }
            Map<String, EdgeRule> table = rules.get(intentOf(declaration.intent())).get(declaration.direction());
            if (table.putIfAbsent(type, new EdgeRule(declaration.weightBp(), true)) == null) {
                kept.add(expansion);
            }
        }
        this.declared = List.copyOf(kept);
        this.diagnostics = List.copyOf(diags);
    }

    private static RelatedIntent intentOf(PacketExpansionDeclaration.Intent intent) {
        return intent == PacketExpansionDeclaration.Intent.MODIFY ? RelatedIntent.MODIFY : RelatedIntent.UNDERSTAND;
    }

    /** The followed edge-type → weightBp table for {@code intent} (insertion-ordered). */
    public Map<String, Integer> policy(RelatedIntent intent) {
        return intent == RelatedIntent.MODIFY ? modifyPolicy : understandPolicy;
    }

    /** The per-edge-type weight in bp, or 0 if the edge type is not followed for this intent. */
    public int weightBp(RelatedIntent intent, String edgeType) {
        return policy(intent).getOrDefault(edgeType, 0);
    }

    public boolean follows(RelatedIntent intent, String edgeType) {
        return policy(intent).containsKey(edgeType);
    }

    /**
     * Feature 501 (FR-001a): how {@code linkType} is followed under {@code intent} in {@code direction}, or empty
     * when it is not. A {@linkplain EdgeRule#declared() declared} rule is followed from the seeds only. Takes no
     * request control: it is the shipped policy, and 371's banned {@code follows/3} stays absent.
     */
    public Optional<EdgeRule> rule(RelatedIntent intent, Direction direction, String linkType) {
        return Optional.ofNullable(rules.get(intent).get(direction).get(linkType));
    }

    /**
     * Feature 501: every link type {@code intent} can traverse, the baseline table's keys first, then the declared
     * types in acceptance order. The negative-claim posture folds over this scope.
     */
    public Set<String> followedTypes(RelatedIntent intent) {
        Set<String> types = new LinkedHashSet<>(policy(intent).keySet());
        for (AcceptedPacketExpansion expansion : declared) {
            if (intentOf(expansion.declaration().intent()) == intent) {
                types.add(expansion.declaration().linkType());
            }
        }
        return types;
    }

    /** Feature 501: the declarations in force, in acceptance order; the census reports these and nothing else. */
    public List<AcceptedPacketExpansion> declared() {
        return declared;
    }

    /** Feature 501: the {@link #CODE_BASELINE_COLLISION} and {@link #CODE_UNSUPPORTED} lines, in declaration order. */
    public List<String> diagnostics() {
        return diagnostics;
    }

    public int maxPerKind(String kind, RelatedIntent intent) {
        return PER_KIND_CAP.getOrDefault(kind, DEFAULT_PER_KIND_CAP);
    }

    /**
     * Feature 180 (FR-017) — 180's OWN registry validation. Iterates every policy edge-type name through
     * {@link EdgeTypeRegistry#isKnownType(String)} and fails fast (IllegalStateException) on an undeclared
     * name. Covered by a dedicated test (T007).
     */
    public void validate(EdgeTypeRegistry registry) {
        List<String> unknown = new java.util.ArrayList<>();
        for (Map<String, Integer> table : List.of(understandPolicy, modifyPolicy)) {
            for (String edgeType : table.keySet()) {
                if (!registry.isKnownType(edgeType)) {
                    unknown.add(edgeType);
                }
            }
        }
        for (AcceptedPacketExpansion expansion : declared) {
            String edgeType = expansion.declaration().linkType();
            if (!registry.isKnownType(edgeType) && !unknown.contains(edgeType)) {
                unknown.add(edgeType);
            }
        }
        if (!unknown.isEmpty()) {
            throw new IllegalStateException(
                    "RelatedExpansionPolicy references edge types not declared by EdgeTypeRegistry: " + unknown);
        }
    }

    private static Map<String, Integer> perKindCaps() {
        Map<String, Integer> caps = new LinkedHashMap<>();
        caps.put("java.method", 12);
        caps.put("java.class", 8);
        caps.put("db.table", 6);
        caps.put("test.method", 8);
        return caps;
    }
}
