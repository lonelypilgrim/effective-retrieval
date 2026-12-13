package io.effective.retrieval.core.runtime.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.SupportLevel;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ArtifactConflictResolverTest {

    // The plugin supplies these as DATA; core hard-codes none of them.
    private VersionConflictPlan plan() {
        return new VersionConflictPlan("jpa-conflict", Confidence.HEURISTIC, "jpa-hibernate",
                "jakarta-persistence", "persistence-api", "jpa-hibernate.framework_version_conflict");
    }

    private Artifact entity(String relpath, String band) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("versionBand", band);
        fields.put("versionConfidence", "INFERRED");
        fields.put("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:" + relpath);
        return new Artifact("jpa.entity:com.acme.Patient", "jpa.entity", "root", "Patient",
                "com.acme.Patient", "Patient entity", "", relpath, fields, "jpa-hibernate", "gen-1",
                List.of(new Evidence("jpa-hibernate", relpath, null, null, null, "namespace-import", Confidence.INFERRED)));
    }

    @Test
    void differingNonSentinelBandsRewriteSurvivorAndRegisterPathConflict() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        Artifact survivor = entity("moduleB/src/main/java/com/acme/Patient.java", "jpa-jakarta");
        Artifact other = entity("moduleA/src/main/java/com/acme/Patient.java", "jpa-javax");

        Optional<Artifact> rewritten = new ArtifactConflictResolver().resolve(survivor, other, store, plan());
        assertTrue(rewritten.isPresent());
        Artifact result = rewritten.orElseThrow();

        // Survivor band rewritten to the plugin sentinel; confidence sentinel applied.
        assertEquals("jpa-conflict", result.fields().get("versionBand"));
        assertEquals("HEURISTIC", result.fields().get("versionConfidence"));
        // The decision id is the path-scope id keyed at min(relpath) (moduleA < moduleB).
        String expectedId = "jpa-hibernate:jakarta-persistence:persistence-api:path:"
                + "moduleA/src/main/java/com/acme/Patient.java";
        assertEquals(expectedId, result.fields().get("frameworkDecisionId"));
        // The artifact id itself is unchanged (no version suffix).
        assertEquals("jpa.entity:com.acme.Patient", result.id());

        // A path-scope CONFLICT decision is registered with SORTED candidate bands.
        FrameworkSelection registered = store.get(expectedId).orElseThrow();
        assertEquals(ConflictState.CONFLICT, registered.conflictState());
        assertEquals("jpa-conflict", registered.versionBand());
        assertEquals(List.of("jpa-jakarta", "jpa-javax"), registered.candidateBands());
        assertEquals(SupportLevel.UNKNOWN, registered.supportLevel());
    }

    @Test
    void minRelpathTiebreakIsArrivalOrderIndependent() {
        FrameworkSelectionStore storeAb = FrameworkSelectionStore.empty();
        FrameworkSelectionStore storeBa = FrameworkSelectionStore.empty();
        Artifact a = entity("moduleA/src/main/java/com/acme/Patient.java", "jpa-javax");
        Artifact b = entity("moduleB/src/main/java/com/acme/Patient.java", "jpa-jakarta");

        // Survivor differs by arrival; the conflict id must be identical (keyed at min(relpath)).
        Artifact rA = new ArtifactConflictResolver().resolve(a, b, storeAb, plan()).orElseThrow();
        Artifact rB = new ArtifactConflictResolver().resolve(b, a, storeBa, plan()).orElseThrow();
        assertEquals(rA.fields().get("frameworkDecisionId"), rB.fields().get("frameworkDecisionId"));
        assertEquals(storeAb.snapshot().keySet(), storeBa.snapshot().keySet());
    }

    @Test
    void identicalBandsNoRewriteNoConflict() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        Artifact survivor = entity("moduleB/src/main/java/com/acme/Patient.java", "jpa-jakarta");
        Artifact other = entity("moduleA/src/main/java/com/acme/Patient.java", "jpa-jakarta");
        Optional<Artifact> rewritten = new ArtifactConflictResolver().resolve(survivor, other, store, plan());
        assertFalse(rewritten.isPresent());
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void survivorAlreadySentinelNoRewrite() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        Artifact survivor = entity("moduleB/src/main/java/com/acme/Patient.java", "jpa-conflict");
        Artifact other = entity("moduleA/src/main/java/com/acme/Patient.java", "jpa-javax");
        assertFalse(new ArtifactConflictResolver().resolve(survivor, other, store, plan()).isPresent());
    }

    @Test
    void missingBandFieldNoRewrite() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        Map<String, Object> noBand = new LinkedHashMap<>();
        Artifact survivor = new Artifact("java.class:com.acme.Plain", "java.class", "root", "Plain",
                "com.acme.Plain", "Plain", "", "a/Plain.java", noBand, "java", "gen-1",
                List.of(new Evidence("java", "a/Plain.java", null, null, null, "class-decl", Confidence.EXACT)));
        Artifact other = entity("b/Patient.java", "jpa-javax");
        assertFalse(new ArtifactConflictResolver().resolve(survivor, other, store, plan()).isPresent());
    }
}
