package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimInput;
import io.effective.retrieval.core.api.model.review.ClaimType;
import io.effective.retrieval.core.api.model.review.ClaimVerdict;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 215 (RC2b): the deterministic claim fact-checker — each family × {confirm, refute, unverifiable}. */
class ClaimCheckerTest {

    // Feature 321 T013: repointed to the adapter over the LIFTED engine. Assertions are
    // UNCHANGED — a test rewritten to keep passing would prove nothing about the move.
    private final LegacyClaimCheckAdapter checker = new LegacyClaimCheckAdapter();

    // ===== depends-only-on (reads calls-edge FQNs + superclass/interfaces/imports FIELDS) =====

    private GraphSnapshot depsGraph(String superclass, List<String> interfaces, List<String> imports,
                                    boolean addOutsideCall) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("superclass", superclass);
        fields.put("interfaces", interfaces);
        fields.put("imports", Map.of("normal", imports));
        Artifact svc = new Artifact("java.class:svc", "java.class", "root", "Svc", "app.Svc", "Svc", "Svc",
                "Svc.java:1", fields, "test", "g", List.of(ev()));
        java.util.List<Artifact> arts = new java.util.ArrayList<>(List.of(svc));
        java.util.List<Link> links = new java.util.ArrayList<>();
        if (addOutsideCall) {
            arts.add(new Artifact("java.class:dep", "java.class", "root", "Dep", "other.Dep", "Dep", "Dep",
                    "Dep.java:1", Map.of(), "test", "g", List.of(ev())));
            links.add(call("java.class:svc", "java.class:dep"));
        }
        return new GraphSnapshotStore().build("g", "g", arts, links);
    }

    @Test
    void dependsOnlyOnConfirmedWhenAllDepsWithinAllowedPackage() {
        GraphSnapshot g = depsGraph("api.Base", List.of("api.Iface"), List.of("api.Helper"), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void dependsOnlyOnRefutedByAnInheritedTypeNeverCalled() {
        // C1 regression: the class EXTENDS a forbidden base it never calls → must be REFUTED, not confirmed.
        GraphSnapshot g = depsGraph("forbidden.Base", List.of("api.Iface"), List.of("api.Helper"), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.evidence()).containsExactly("forbidden.Base");
    }

    @Test
    void dependsOnlyOnRefutedByACallEdgeOutsideAllowed() {
        GraphSnapshot g = depsGraph("api.Base", List.of(), List.of(), true); // calls other.Dep
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.evidence()).containsExactly("other.Dep");
    }

    @Test
    void dependsOnlyOnUnverifiableWhenSubjectUnresolved() {
        GraphSnapshot g = depsGraph("api.Base", List.of(), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                null, "java.class:missing", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.UNVERIFIABLE);
    }

    @Test
    void dependsOnlyOnConfirmedVacuouslyWhenNoDependencies() {
        GraphSnapshot g = depsGraph("", List.of(), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).isEmpty();
    }

    @Test
    void dependsOnlyOnExactIdentifierMatchConfirms() {
        GraphSnapshot g = depsGraph("api.Base", List.of(), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api.Base"); // exact equality, not just prefix
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void dependsOnlyOnReportsTheLexicographicallyFirstOffender() {
        // Two outside deps (zebra.Z via superclass, alpha.A via interface) → the SORTED first (alpha.A) is
        // reported, deterministically.
        GraphSnapshot g = depsGraph("zebra.Z", List.of("alpha.A"), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.evidence()).containsExactly("alpha.A");
    }

    @Test
    void dependsOnlyOnConfirmedEvidenceListsTheSortedDependencySet() {
        GraphSnapshot g = depsGraph("api.Base", List.of("api.Iface"), List.of("api.Helper"), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.evidence()).containsExactly("api.Base", "api.Helper", "api.Iface"); // sorted
    }

    @Test
    void dependsOnlyOnFlattensStaticAndWildcardImportLists() {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("imports", Map.of("normal", List.of("api.A"), "static", List.of("api.B"),
                "wildcard", List.of("other.C")));
        Artifact svc = new Artifact("java.class:svc", "java.class", "root", "Svc", "app.Svc", "Svc", "Svc",
                "Svc.java:1", fields, "test", "g", List.of(ev()));
        GraphSnapshot g = new GraphSnapshotStore().build("g", "g", List.of(svc), List.of());
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED); // other.C from the wildcard list
        assertThat(c.evidence()).containsExactly("other.C");
    }

    @Test
    void dependsOnlyOnHandlesSubjectWithNoTypeFields() {
        Artifact svc = new Artifact("java.class:svc", "java.class", "root", "Svc", "app.Svc", "Svc", "Svc",
                "Svc.java:1", Map.of(), "test", "g", List.of(ev()));
        GraphSnapshot g = new GraphSnapshotStore().build("g", "g", List.of(svc), List.of());
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED); // no deps → vacuously true
    }

    @Test
    void dependsOnlyOnBlankAllowedRefutesAnyDependency() {
        GraphSnapshot g = depsGraph("api.Base", List.of(), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED); // nothing matches a blank allow-list
    }

    @Test
    void livesInLayerConfirmsViaRoleWhenModuleIsRoot() {
        GraphSnapshot g = roleGraph("root", "role.service"); // module not representable, role is
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "service");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).containsExactly("role.service");
    }

    // ===== no-cycle (reuses ArchitectureFactsIndex) =====

    @Test
    void noCycleRefutedForCyclicModuleConfirmedForClean() {
        GraphSnapshot g = ReviewFixtures.architectureGraph();
        ArchitectureFactsIndex idx = ArchitectureFactsIndex.of(g);
        ClaimCheck cyclic = checker.evaluate(g, idx, ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A,
                ReviewFixtures.CLASS_IN_A, "");
        assertThat(cyclic.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(cyclic.evidence()).containsExactly("modA", "modB", "modA");
        ClaimCheck clean = checker.evaluate(g, idx, ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_C,
                ReviewFixtures.CLASS_IN_C, "");
        assertThat(clean.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void noCycleUnverifiableWhenModuleUnknown() {
        GraphSnapshot g = ReviewFixtures.architectureGraph();
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.NO_CYCLE,
                ReviewFixtures.CLASS_NO_MODULE, ReviewFixtures.CLASS_NO_MODULE, ""); // module "root", no node
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.UNVERIFIABLE);
    }

    // ===== lives-in-layer (module primary, role suffix) =====

    private GraphSnapshot roleGraph(String module, String role) {
        Map<String, Object> fields = role == null ? Map.of() : Map.of("architecturalRole", role);
        Artifact a = new Artifact("java.class:c", "java.class", module, "C", "app.C", "C", "C", "C.java:1",
                fields, "test", "g", List.of(ev()));
        return new GraphSnapshotStore().build("g", "g", List.of(a), List.of());
    }

    @Test
    void livesInLayerConfirmedOnModuleMatch() {
        GraphSnapshot g = roleGraph("service", null);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "service");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).containsExactly("service");
    }

    @Test
    void livesInLayerConfirmedOnRoleSuffixMatch() {
        GraphSnapshot g = roleGraph("modX", "role.service");
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "service"); // bare suffix matches role.service
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).containsExactly("role.service");
    }

    @Test
    void livesInLayerRefutedWhenKnownButMismatched() {
        GraphSnapshot g = roleGraph("modX", "role.repository");
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "service");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
    }

    @Test
    void livesInLayerUnverifiableWhenNoModuleOrRoleSignal() {
        GraphSnapshot g = roleGraph("root", null); // root module + no role → not representable
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "service");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.UNVERIFIABLE);
    }

    @Test
    void livesInLayerModuleTakesPrecedenceOverRole() {
        // module=service (matches Y) while role=role.repository (would NOT match) → confirmed via MODULE.
        GraphSnapshot g = roleGraph("service", "role.repository");
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "service");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).containsExactly("service"); // module dimension, not role
    }

    @Test
    void livesInLayerConfirmedOnFullRoleTokenMatch() {
        GraphSnapshot g = roleGraph("modX", "role.controller");
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "role.controller"); // full token form also matches
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void noCycleConfirmedEvidenceIsTheModuleAndReasonExplains() {
        GraphSnapshot g = ReviewFixtures.architectureGraph();
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.NO_CYCLE,
                ReviewFixtures.CLASS_IN_C, ReviewFixtures.CLASS_IN_C, "");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).containsExactly("modC");
        assertThat(c.reason()).contains("not in a dependency cycle");
    }

    @Test
    void livesInLayerRefutedEvidenceListsModuleAndRole() {
        GraphSnapshot g = roleGraph("modX", "role.repository");
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.LIVES_IN_LAYER,
                "java.class:c", "java.class:c", "service");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.evidence()).containsExactly("modX", "role.repository");
        assertThat(c.reason()).contains("modX").contains("role.repository").contains("service");
    }

    @Test
    void dependsOnlyOnConfirmedReasonReportsTheDependencyCount() {
        GraphSnapshot g = depsGraph("api.Base", List.of("api.Iface"), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.reason()).contains("2 dependencies").contains("api");
    }

    @Test
    void dependsOnlyOnDeduplicatesADependencySeenViaBothCallAndField() {
        // 'app.Dep' appears both as a calls-target qualifiedName and as an import → counted once.
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("imports", Map.of("normal", List.of("app.Dep")));
        Artifact svc = new Artifact("java.class:svc", "java.class", "root", "Svc", "x.Svc", "Svc", "Svc",
                "Svc.java:1", fields, "test", "g", List.of(ev()));
        Artifact dep = new Artifact("java.class:dep", "java.class", "root", "Dep", "app.Dep", "Dep", "Dep",
                "Dep.java:1", Map.of(), "test", "g", List.of(ev()));
        GraphSnapshot g = new GraphSnapshotStore().build("g", "g", List.of(svc, dep),
                List.of(call("java.class:svc", "java.class:dep")));
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "app");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).containsExactly("app.Dep"); // deduplicated (TreeSet)
    }

    @Test
    void dependsOnlyOnRefutedGoldenFullRecord() {
        GraphSnapshot g = depsGraph("forbidden.Base", List.of(), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.type()).isEqualTo("depends-only-on");
        assertThat(c.subject()).isEqualTo("java.class:svc");
        assertThat(c.value()).isEqualTo("api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.evidence()).containsExactly("forbidden.Base");
        assertThat(c.reason()).isEqualTo(
                "depends on 'forbidden.Base' which is outside the allowed 'api'");
    }

    @Test
    void noCycleRefutedGoldenFullRecord() {
        GraphSnapshot g = ReviewFixtures.architectureGraph();
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.NO_CYCLE,
                ReviewFixtures.CLASS_IN_A, ReviewFixtures.CLASS_IN_A, "");
        assertThat(c.type()).isEqualTo("no-cycle");
        assertThat(c.subject()).isEqualTo(ReviewFixtures.CLASS_IN_A);
        assertThat(c.value()).isEmpty();
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.evidence()).containsExactly("modA", "modB", "modA");
        assertThat(c.reason()).isEqualTo("module 'modA' is in a dependency cycle");
    }

    @Test
    void dependsOnlyOnNoLongerRefutesAnUnresolvableSimpleNameSupertype() {
        // SUPERSEDED BY FEATURE 321 (FR-021), deliberately and with measurement.
        //
        // Feature 215 pinned the opposite here and called it a contract: the java indexer stores
        // `superclass`/`interfaces` as the SOURCE-WRITTEN name (often a bare "Base") while imports are
        // FQNs, so a package-qualified allow-value did not match and the answer was REFUTED. The note
        // read "the fact-checker over-refutes (safe) rather than false-confirming."
        //
        // That reasoning is wrong about which direction is safe. REFUTED is not a cautious non-answer;
        // it is a positive assertion that the claim is FALSE, and it is the verdict a caller acts on.
        // 321's measured gate found this firing on real corpus shape (HibernateVisitDAO/VisitDAO) and
        // made the fix the blocking precondition for the whole check_facts surface. The cautious answer
        // is the one that says it cannot tell: "Base" resolves to no project artifact, so its package
        // is unknown and neither verdict is supported by evidence.
        GraphSnapshot g = depsGraph("Base", List.of(), List.of(), false); // simple-name superclass
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict())
                .describedAs("an unknown package supports no verdict; UNVERIFIABLE is the legacy wire's "
                        + "spelling of NOT_REPRESENTABLE")
                .isEqualTo(ClaimVerdict.UNVERIFIABLE);
        assertThat(c.evidence())
                .describedAs("the undecidable token is still named, so the caller can resolve it")
                .containsExactly("Base");
        assertThat(c.reason()).contains("does not resolve to a project artifact");
    }

    @Test
    void dependsOnlyOnInterfacesListWithOneOutsideIsRefuted() {
        GraphSnapshot g = depsGraph("api.Base", List.of("api.IfaceA", "other.IfaceB"), List.of(), false);
        ClaimCheck c = checker.evaluate(g, ArchitectureFactsIndex.of(g), ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "api");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.evidence()).containsExactly("other.IfaceB");
    }

    // ===== minimal designDoc parser =====

    @Test
    void parsesRecognizedDesignDocTemplatesAndIgnoresProse() {
        List<ReviewFragment> fragments = List.of(
                new ReviewFragment("f1", "designDoc", "java.class:svc", null, null, null,
                        "Svc depends only on api and introduces no cycle; it lives in layer service."),
                new ReviewFragment("f2", "designDoc", "java.class:svc", null, null, null,
                        "This module is well tested and clean."), // no recognized template
                new ReviewFragment("f3", "source", "java.class:svc", null, null, null,
                        "depends only on api")); // not a designDoc → ignored
        List<ClaimInput> claims = LegacyClaimCheckAdapter.parseFragments(fragments);
        assertThat(claims).extracting(ClaimInput::type).containsExactly(
                ClaimType.DEPENDS_ONLY_ON, ClaimType.NO_CYCLE, ClaimType.LIVES_IN_LAYER);
        assertThat(claims.get(0).value()).isEqualTo("api");
        assertThat(claims.get(2).value()).isEqualTo("service");
    }

    @Test
    void designDocCapturesDottedValuesAndHasNoCycleVariant() {
        List<ClaimInput> claims = LegacyClaimCheckAdapter.parseFragments(List.of(
                new ReviewFragment("f", "designDoc", "java.class:svc", null, null, null,
                        "Svc depends only on com.example.api and has no cycle.")));
        assertThat(claims).extracting(ClaimInput::type)
                .containsExactly(ClaimType.DEPENDS_ONLY_ON, ClaimType.NO_CYCLE);
        assertThat(claims.get(0).value()).isEqualTo("com.example.api"); // dotted, no trailing dot
    }

    @Test
    void designDocClaimsAcrossMultipleFragmentsPreserveFragmentOrder() {
        List<ClaimInput> claims = LegacyClaimCheckAdapter.parseFragments(List.of(
                new ReviewFragment("f1", "designDoc", "java.class:a", null, null, null, "in layer alpha"),
                new ReviewFragment("f2", "designDoc", "java.class:b", null, null, null, "depends only on b")));
        assertThat(claims).hasSize(2);
        assertThat(claims.get(0).subject().ref()).isEqualTo("java.class:a");
        assertThat(claims.get(1).subject().ref()).isEqualTo("java.class:b");
    }

    @Test
    void designDocClaimWithoutMapsToIsSkipped() {
        List<ClaimInput> claims = LegacyClaimCheckAdapter.parseFragments(List.of(
                new ReviewFragment("f", "designDoc", null, null, null, null, "depends only on api")));
        assertThat(claims).isEmpty();
    }

    private static Evidence ev() {
        return new Evidence("test", "C.java", 1, 1, "s", "fixture", Confidence.EXACT);
    }

    private static Link call(String from, String to) {
        return new Link("calls:" + from + "->" + to, from, to, "calls", Confidence.EXACT, "fixture", Map.of(),
                "test", "g", List.of(ev()));
    }
}
