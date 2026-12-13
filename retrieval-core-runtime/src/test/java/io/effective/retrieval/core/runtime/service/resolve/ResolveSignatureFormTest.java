package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 456 (FR-005/FR-006/FR-007, US3; audit SVC-02): a {@code Type#name(params)} member form matches the
 * candidates whose stored {@code qualifiedName} ends with that exact spelling, whitespace aside. Before 456 the
 * whole {@code name(params)} text was looked up as the simple name, so even a method's own stored
 * {@code qualifiedName}, the text resolve returns, came back {@code resolve.no_match} with no near misses.
 *
 * <p>A spelling that matches no stored signature stays {@code no_match}. It never falls back to choosing an
 * overload by name: that fallback is how a signature-stripping resolver returns the wrong overload as UNIQUE.
 */
class ResolveSignatureFormTest {

    private static final String P = "demo.PatientService";
    private static final String BY_ID = "java.method:demo.PatientService#getPatient(Integer)";
    private static final String BY_UUID = "java.method:demo.PatientService#getPatient(String)";
    private static final String OTHER = "java.method:demo.LegacyService#getPatient(Integer)";
    private static final String GENERIC = "java.method:demo.PatientService#merge(Map<String, Integer>,int)";
    private static final String NAMES = "java.method:demo.PatientService#names()";
    private static final String NAMES_ARG = "java.method:demo.PatientService#names(int)";

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() {
        service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:" + P, "PatientService", P),
                ResolveSymbolTestFixtures.javaClass("java.class:demo.LegacyService", "LegacyService",
                        "demo.LegacyService"),
                method(BY_ID, "getPatient", P),
                method(BY_UUID, "getPatient", P),
                method(OTHER, "getPatient", "demo.LegacyService"),
                method(GENERIC, "merge", P),
                method(NAMES, "names", P),
                method(NAMES_ARG, "names", P)));
    }

    private static io.effective.retrieval.core.api.model.Artifact method(String id, String name, String type) {
        return ResolveSymbolTestFixtures.javaMethod(id, name, id.substring("java.method:".length()), type);
    }

    private ResolveSymbolOutcome resolve(String name) {
        return service.resolveSymbol(new ResolveSymbolRequest(name, null, null));
    }

    private void assertUnique(String name, String expectedId) {
        ResolveSymbolOutcome outcome = resolve(name);
        assertThat(outcome.variant()).as("variant for %s", name).isEqualTo(Variant.UNIQUE);
        assertThat(outcome.unique().artifactId()).as("unique for %s", name).isEqualTo(expectedId);
    }

    @Test
    void aSignatureSelectsOneOverload() {
        assertUnique("PatientService#getPatient(Integer)", BY_ID);
        assertUnique("PatientService#getPatient(String)", BY_UUID);
    }

    @Test
    void theStoredQualifiedNameRoundTrips() {
        assertUnique("demo.PatientService#getPatient(Integer)", BY_ID);
        assertUnique("demo.PatientService#merge(Map<String, Integer>,int)", GENERIC);
    }

    @Test
    void whitespaceInsideTheParameterListIsNotSignificant() {
        assertUnique("PatientService#getPatient( Integer )", BY_ID);
        assertUnique("PatientService#merge(Map<String,Integer>, int)", GENERIC);
        assertUnique("PatientService#merge( Map < String , Integer > , int )", GENERIC);
    }

    @Test
    void anEmptyParameterListMatchesOnlyTheZeroArgumentOverload() {
        assertUnique("PatientService#names()", NAMES);
        assertUnique("PatientService#names(int)", NAMES_ARG);
    }

    @Test
    void withoutATypeTheSignatureMatchesEveryTypeThatDeclaresIt() {
        ResolveSymbolOutcome outcome = resolve("#getPatient(Integer)");
        assertThat(outcome.variant()).isEqualTo(Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(ResolvedRef::artifactId)
                .containsExactlyInAnyOrder(BY_ID, OTHER);
    }

    @Test
    void anUnstoredSpellingIsNoMatchAndNeverAnOverloadChosenByName() {
        for (String spelling : List.of("PatientService#getPatient(java.lang.Integer)",
                "PatientService#getPatient(int)", "PatientService#getPatient(Integer,String)",
                "PatientService#getPatient(Integer id)", "PatientService#names(Integer)")) {
            ResolveSymbolOutcome outcome = resolve(spelling);
            assertThat(outcome.variant()).as("variant for %s", spelling).isEqualTo(Variant.NONE);
            assertThat(outcome.unique()).as("unique for %s", spelling).isNull();
            assertThat(outcome.candidates()).as("candidates for %s", spelling).isEmpty();
            assertThat(outcome.diagnostics()).extracting(Diagnostic::code).as("codes for %s", spelling)
                    .containsExactly(ResolveDiagnosticCodes.NO_MATCH);
        }
    }

    @Test
    void aSignatureMissOffersTheSameNameOverloadsAsNearMisses() {
        ResolveSymbolOutcome outcome = resolve("PatientService#getPatient(java.lang.Integer)");
        assertThat(outcome.nearMisses()).extracting(NearMissCandidate::artifactId)
                .contains(BY_ID, BY_UUID);
        assertThat(outcome.nearMisses()).filteredOn(n -> n.artifactId().equals(BY_ID))
                .extracting(NearMissCandidate::distance).containsExactly(0);
    }

    @Test
    void aMemberFormWithoutAParameterListIsUnchanged() {
        ResolveSymbolOutcome outcome = resolve("PatientService#getPatient");
        assertThat(outcome.variant()).isEqualTo(Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(ResolvedRef::artifactId)
                .containsExactlyInAnyOrder(BY_ID, BY_UUID);
    }

    @Test
    void theContainmentFilterStillAppliesToASignatureForm() {
        assertUnique("LegacyService#getPatient(Integer)", OTHER);
        assertThat(resolve("LegacyService#getPatient(String)").variant()).isEqualTo(Variant.NONE);
    }
}
