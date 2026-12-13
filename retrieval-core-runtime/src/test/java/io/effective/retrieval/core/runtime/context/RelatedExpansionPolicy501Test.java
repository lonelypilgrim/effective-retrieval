package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Intent;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy.EdgeRule;
import io.effective.retrieval.core.runtime.schema.AcceptedPacketExpansion;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Feature 501 (FR-001a, FR-002, T005): the direction-aware answer, the baseline as data, and the collision rule. */
class RelatedExpansionPolicy501Test {

    private static final RankingScopeBaseline BASELINE = RankingScopeBaseline.frozen();

    static AcceptedPacketExpansion accepted(String type, Intent intent, Direction direction, int weight) {
        return new AcceptedPacketExpansion(new PacketExpansionDeclaration(type, intent, direction, weight), "java-source");
    }

    static RelatedExpansionPolicy declaredPolicy() {
        return new RelatedExpansionPolicy(List.of(
                accepted("references_type", Intent.MODIFY, Direction.INCOMING, 7000),
                accepted("extends", Intent.MODIFY, Direction.INCOMING, 8000),
                accepted("implements", Intent.MODIFY, Direction.INCOMING, 8000)));
    }

    /** Every (intent, direction, type) the policy answers for, over the baseline keys and the declared types. */
    private static Map<String, EdgeRule> rules(RelatedExpansionPolicy policy) {
        Set<String> types = new LinkedHashSet<>(BASELINE.packetUnderstand().keySet());
        types.addAll(BASELINE.packetModify().keySet());
        types.addAll(List.of("references_type", "extends", "implements", "unknown_type"));
        Map<String, EdgeRule> rules = new LinkedHashMap<>();
        for (RelatedIntent intent : RelatedIntent.values()) {
            for (Direction direction : Direction.values()) {
                for (String type : types) {
                    policy.rule(intent, direction, type)
                            .ifPresent(rule -> rules.put(intent + "|" + direction + "|" + type, rule));
                }
            }
        }
        return rules;
    }

    private static Map<String, EdgeRule> baselineRules() {
        Map<String, EdgeRule> expected = new LinkedHashMap<>();
        BASELINE.packetUnderstand().forEach((type, w) -> expected.put("UNDERSTAND|OUTGOING|" + type, new EdgeRule(w, false)));
        BASELINE.packetModify().forEach((type, w) -> expected.put("MODIFY|OUTGOING|" + type, new EdgeRule(w, false)));
        // The two incoming types the walk hard-coded before 501, at their pre-501 weights.
        expected.put("MODIFY|INCOMING|calls", new EdgeRule(9000, false));
        expected.put("MODIFY|INCOMING|tests", new EdgeRule(8000, false));
        return expected;
    }

    @Test
    void withoutDeclarationsTheAnswerIsTheBaselineAndTheTwoIncomingTypes() {
        assertThat(rules(new RelatedExpansionPolicy())).isEqualTo(baselineRules());
        assertThat(new RelatedExpansionPolicy().declared()).isEmpty();
        assertThat(new RelatedExpansionPolicy().diagnostics()).isEmpty();
        assertThat(RelatedExpansionPolicy.BASELINE_INCOMING_MODIFY).containsExactly("calls", "tests");
    }

    @Test
    void declaredRulesAddOnlyTheirOwnIntentAndDirection() {
        Map<String, EdgeRule> expected = baselineRules();
        expected.put("MODIFY|INCOMING|references_type", new EdgeRule(7000, true));
        expected.put("MODIFY|INCOMING|extends", new EdgeRule(8000, true));
        expected.put("MODIFY|INCOMING|implements", new EdgeRule(8000, true));

        RelatedExpansionPolicy policy = declaredPolicy();
        assertThat(rules(policy)).isEqualTo(expected);
        assertThat(policy.declared()).extracting(a -> a.declaration().linkType())
                .containsExactly("references_type", "extends", "implements");
        assertThat(policy.diagnostics()).isEmpty();
    }

    @Test
    void theLegacyAnswersDoNotSeeDeclarations() {
        RelatedExpansionPolicy none = new RelatedExpansionPolicy();
        RelatedExpansionPolicy declared = declaredPolicy();
        for (RelatedIntent intent : RelatedIntent.values()) {
            assertThat(declared.policy(intent)).containsExactlyEntriesOf(none.policy(intent));
            assertThat(declared.follows(intent, "references_type")).isFalse();
            assertThat(declared.weightBp(intent, "implements")).isZero();
        }
        assertThat(none.policy(RelatedIntent.UNDERSTAND)).containsExactlyEntriesOf(BASELINE.packetUnderstand());
        assertThat(none.policy(RelatedIntent.MODIFY)).containsExactlyEntriesOf(BASELINE.packetModify());
    }

    @Test
    void followedTypesListsTheBaselineKeysThenTheDeclaredTypesOfThatIntent() {
        RelatedExpansionPolicy policy = declaredPolicy();
        List<String> modify = new ArrayList<>(BASELINE.packetModify().keySet());
        modify.addAll(List.of("references_type", "extends", "implements"));

        assertThat(policy.followedTypes(RelatedIntent.MODIFY)).containsExactlyElementsOf(modify);
        assertThat(policy.followedTypes(RelatedIntent.UNDERSTAND))
                .containsExactlyElementsOf(BASELINE.packetUnderstand().keySet());
        assertThat(new RelatedExpansionPolicy().followedTypes(RelatedIntent.MODIFY))
                .containsExactlyElementsOf(BASELINE.packetModify().keySet());
    }

    @Test
    void aDeclarationForABaselineTypeIsRefusedWithItsDiagnostic() {
        RelatedExpansionPolicy policy = new RelatedExpansionPolicy(List.of(
                new AcceptedPacketExpansion(new PacketExpansionDeclaration("declares", Intent.MODIFY,
                        Direction.INCOMING, 9500), "fixture-plugin"),
                accepted("references_type", Intent.MODIFY, Direction.INCOMING, 7000)));

        assertThat(policy.diagnostics()).containsExactly("linktype.packet.baseline_collision: plugin 'fixture-plugin' "
                + "declared packet expansion for link type 'declares', which the frozen baseline already follows; ignored");
        assertThat(policy.rule(RelatedIntent.MODIFY, Direction.INCOMING, "declares")).isEmpty();
        assertThat(policy.rule(RelatedIntent.MODIFY, Direction.OUTGOING, "declares"))
                .contains(new EdgeRule(BASELINE.packetModify().get("declares"), false));
        assertThat(policy.declared()).extracting(a -> a.declaration().linkType()).containsExactly("references_type");
    }

    @Test
    void anUnderstandIncomingDeclarationIsRefusedBecauseTheUnderstandWalkNeverReadsIncomingLinks() {
        // Final diff gate (Opus r1): accepting it would report a type as followed that no packet ever walks.
        RelatedExpansionPolicy policy = new RelatedExpansionPolicy(List.of(
                new AcceptedPacketExpansion(new PacketExpansionDeclaration("implements", Intent.UNDERSTAND,
                        Direction.INCOMING, 5000), "fixture-plugin"),
                new AcceptedPacketExpansion(new PacketExpansionDeclaration("implements", Intent.UNDERSTAND,
                        Direction.OUTGOING, 4000), "fixture-plugin"),
                accepted("references_type", Intent.MODIFY, Direction.INCOMING, 7000)));

        assertThat(policy.diagnostics()).containsExactly("linktype.packet.unsupported: plugin 'fixture-plugin' "
                + "declared packet expansion for link type 'implements' as understand/incoming, which the understand "
                + "walk never reads; ignored");
        assertThat(policy.rule(RelatedIntent.UNDERSTAND, Direction.INCOMING, "implements")).isEmpty();
        assertThat(policy.rule(RelatedIntent.UNDERSTAND, Direction.OUTGOING, "implements"))
                .contains(new EdgeRule(4000, true));
        assertThat(policy.declared()).extracting(a -> a.declaration().intent() + " " + a.declaration().direction()
                + " " + a.declaration().linkType())
                .containsExactly("UNDERSTAND OUTGOING implements", "MODIFY INCOMING references_type");
    }

    @Test
    void aDuplicateKeyKeepsTheFirstAcceptedDeclaration() {
        RelatedExpansionPolicy policy = new RelatedExpansionPolicy(List.of(
                accepted("implements", Intent.MODIFY, Direction.INCOMING, 8000),
                accepted("implements", Intent.MODIFY, Direction.INCOMING, 6000)));

        assertThat(policy.rule(RelatedIntent.MODIFY, Direction.INCOMING, "implements")).contains(new EdgeRule(8000, true));
        assertThat(policy.declared()).hasSize(1);
    }

    @Test
    void validateFailsFastOnADeclaredTypeNoRegistryDeclares() {
        Set<String> names = new LinkedHashSet<>(BASELINE.packetUnderstand().keySet());
        names.addAll(BASELINE.packetModify().keySet());
        EdgeTypeRegistry registry = registry(names);

        declaredPolicyWithout("implements").validate(registry(withAll(names, "references_type", "extends")));
        assertThatThrownBy(() -> declaredPolicy().validate(registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("RelatedExpansionPolicy references edge types not declared by EdgeTypeRegistry: "
                        + "[references_type, extends, implements]");
        new RelatedExpansionPolicy().validate(registry);
    }

    private static RelatedExpansionPolicy declaredPolicyWithout(String type) {
        List<AcceptedPacketExpansion> kept = new ArrayList<>(declaredPolicy().declared());
        kept.removeIf(a -> a.declaration().linkType().equals(type));
        return new RelatedExpansionPolicy(kept);
    }

    private static Set<String> withAll(Set<String> names, String... more) {
        Set<String> all = new LinkedHashSet<>(names);
        all.addAll(List.of(more));
        return all;
    }

    private static EdgeTypeRegistry registry(Set<String> names) {
        List<EdgeTypeDeclaration> declarations = names.stream()
                .map(name -> new EdgeTypeDeclaration(name, "fixture", "EXACT", 1)).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(), List.of(),
                List.copyOf(names), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), declarations)), null);
    }
}
