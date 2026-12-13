package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (FR-015/FR-016, adjudications IMP-3 + plan-critique I-1, T3) — the clean-negative
 * honesty matrix. The trigger for {@code no_test} keys on the TEST-SPECIFIC producers
 * ({@code tests}/{@code same_method_as} → tests-junit) ONLY: a java-source-active/junit-absent corpus
 * MUST fire the vacuous signal even though {@code calls} stays in the displayed provenance — the
 * exact trap FR-016 exists to prevent.
 */
class FindUnreferencedCleanNegativeTest {

    private final FindUnreferencedReadModel model = new FindUnreferencedReadModel();

    private static final String METHOD = "java.method:com.example.Plain#m()";
    private static final String OTHER = "java.method:com.example.Other#o()";

    private static GraphSnapshot fixture() {
        return UnreferencedFixtures.builder()
                .add(METHOD, "java.method", "m")
                .add(OTHER, "java.method", "o")
                .link(OTHER, METHOD, "calls")
                .buildNoUnboundedScan();
    }

    private FindUnreferencedResult noTest(List<String> activePlugins) {
        return model.find(fixture(), new FindUnreferencedRequest("no_test", null, null, null, null,
                null, null, null), UnreferencedFixtures.registry(), activePlugins, "FRESH",
                EntrypointKindRegistry.empty());
    }

    @Test
    void javaSourceActiveButJunitAbsentFiresTheCleanNegativeSignal() {
        // THE I-1 trap case: `calls` (java-source) is active, but no TEST-evidence producer is. With
        // the union-keyed predicate this would silently report everything "untested".
        FindUnreferencedResult result = noTest(List.of("java-source", "spring-beans"));

        assertThat(result.cleanNegative()).isTrue();
        assertThat(result.diagnostics())
                .extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .containsExactly(FindUnreferencedReadModel.NO_EVIDENCE_PRODUCERS);
        assertThat(result.caveat())
                .isEqualTo(FindUnreferencedReadModel.CAVEAT
                        + FindUnreferencedReadModel.VACUOUS_CAVEAT_SUFFIX);
        // The displayed provenance still names calls (the oracle consults it) but only the ACTIVE
        // producers appear in activePlugins: java-source yes, tests-junit no.
        assertThat(result.provenance().evidenceLinkTypes())
                .containsExactly("calls", "same_method_as", "tests");
        assertThat(result.provenance().activePlugins()).containsExactly("java-source");
    }

    @Test
    void junitActiveWithZeroMatchesDoesNotFireTheSignal() {
        // The inverse guard: an active producer + genuinely-covered corpus is a legitimate negative.
        FindUnreferencedResult result = noTest(List.of("java-source", "tests-junit"));

        assertThat(result.cleanNegative()).isFalse();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.caveat()).isEqualTo(FindUnreferencedReadModel.CAVEAT);
        assertThat(result.provenance().activePlugins())
                .containsExactly("java-source", "tests-junit");
    }

    @Test
    void registryDeclaredButManifestInactiveProducerCountsAsAbsent() {
        // IMP-3: the registry still DECLARES tests-junit as the owner; honesty keys on the manifest's
        // active set for the CURRENT index — an empty active list must fire for every mode's trigger.
        FindUnreferencedResult result = noTest(List.of());

        assertThat(result.cleanNegative()).isTrue();
        assertThat(result.provenance().activePlugins()).isEmpty();
    }

    @Test
    void noIncomingCleanNegativeKeysOnAllLinkProducers() {
        // For no_incoming/orphan the trigger set equals the displayed set ("any" → all owners). With
        // zero active plugins the manual.* synthetic core owner keeps provenance honest but the
        // project-supplied manual channel alone is still a producer — the signal does NOT fire.
        FindUnreferencedResult result = model.find(fixture(),
                new FindUnreferencedRequest("no_incoming", null, null, null, null, null, null, null),
                UnreferencedFixtures.registry(), List.of(), "FRESH", EntrypointKindRegistry.empty());

        assertThat(result.provenance().activePlugins()).containsExactly("core");
        assertThat(result.cleanNegative()).isFalse();
    }

    @Test
    void noIncomingWithSpecificTypeFiresWhenItsOwnerIsInactive() {
        // linkType=injects owned by spring-beans; with spring-beans absent from the manifest the
        // filtered-absence verdict is vacuous and says so.
        FindUnreferencedResult result = model.find(fixture(),
                new FindUnreferencedRequest("no_incoming", "injects", null, null, null, null, null, null),
                UnreferencedFixtures.registry(), List.of("java-source"), "FRESH",
                EntrypointKindRegistry.empty());

        assertThat(result.cleanNegative()).isTrue();
        assertThat(result.provenance().evidenceLinkTypes()).containsExactly("injects");
        assertThat(result.provenance().activePlugins()).isEmpty();
        assertThat(result.diagnostics())
                .extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .containsExactly(FindUnreferencedReadModel.NO_EVIDENCE_PRODUCERS);
    }
}
