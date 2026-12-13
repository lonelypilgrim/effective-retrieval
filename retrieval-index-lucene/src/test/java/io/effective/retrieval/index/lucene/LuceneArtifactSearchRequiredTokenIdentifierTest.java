package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 132: required/prohibited token matching now consults the camelCase-split
 * {@code nameNormalized}/{@code qualifiedNameNormalized} identifier fields, not only the
 * StandardAnalyzer {@code searchableText} term. Generic {@code com.acme.*} fixture plus one
 * OpenMRS-shaped id for the row-086 regression. The key design point: the method's
 * {@code searchableText} deliberately does NOT contain the dotted type token, so a type-qualified
 * required token can only be satisfied via the identifier fields (the fix).
 */
class LuceneArtifactSearchRequiredTokenIdentifierTest {

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    private static final String PROD = "module/src/main/java/Whatever.java";

    // The row-086 method: searchableText has the member words but NOT the dotted type token.
    private static final Artifact METHOD = artifact(
            "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", "java.method", "api",
            "savePatient", "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
            "save patient persist aggregate", PROD, "java-source");
    // A different patient-package class — its qualifiedName contains "patient" but NOT "patientserviceimpl".
    private static final Artifact DASHBOARD = artifact(
            "java.class:org.openmrs.patient.PatientDashboard", "java.class", "ui",
            "PatientDashboard", "org.openmrs.patient.PatientDashboard",
            "patient dashboard view", PROD, "java-source");

    private LuceneArtifactSearch indexed(Artifact... artifacts) {
        LuceneArtifactSearch s = new LuceneArtifactSearch();
        s.index(List.of(artifacts), "gen-132");
        return s;
    }

    private List<String> ids(LuceneArtifactSearch s, String query, QueryFilters filters) {
        return s.searchCandidates(query, null, null, CONTROLS.withQueryFilters(filters)).stream()
                .map(RankedResult::artifactId).toList();
    }

    private static QueryFilters required(String... tokens) {
        return new QueryFilters(Set.of(), Set.of(), Set.of(tokens), Set.of(), TestScope.ANY, Set.of());
    }

    private static QueryFilters prohibited(String... tokens) {
        return new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(tokens), TestScope.ANY, Set.of());
    }

    // ---- US1: type + member required tokens find the method (SC-001) ----

    @Test
    void typeAndMemberRequiredTokensFindTheMethod() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("PatientServiceImpl", "savePatient")))
                .containsExactly(METHOD.id());
    }

    @Test
    void typeOnlyRequiredTokenFindsTheMethod() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("PatientServiceImpl")))
                .containsExactly(METHOD.id());
    }

    @Test
    void requiredTokenMatchingNothingExcludesEverything() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("NoSuchTypeXyz"))).isEmpty();
    }

    @Test
    void freeTextOnlyRequiredTokenStillMatchesViaSearchableText() {
        // "persist" is only in searchableText (not name/qualifiedName) — clause 1 still satisfies it.
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("persist"))).containsExactly(METHOD.id());
    }

    // ---- US2: parity with plain search ----

    @Test
    void addingSatisfiedRequiredTokensDoesNotShrinkOrReorder() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        List<String> plain = ids(s, "savePatient", QueryFilters.empty());
        List<String> filtered = ids(s, "savePatient", required("PatientServiceImpl", "savePatient"));
        assertThat(plain).contains(METHOD.id());
        // The method is retained and the relative order of the (sub)set is preserved (order invariance).
        assertThat(filtered).containsExactly(METHOD.id());
    }

    // ---- cross-artifact false-inclusion guard ----

    @Test
    void typeTokenDoesNotFalselyIncludeAnotherPatientPackageArtifact() {
        // DASHBOARD's qualifiedName contains "patient" but NOT "patientserviceimpl" — must stay excluded.
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "patient", required("PatientServiceImpl")))
                .containsExactly(METHOD.id())
                .doesNotContain(DASHBOARD.id());
    }

    // ---- multi-field AND: token1 only via name, token2 only via qualifiedName ----

    @Test
    void andComposesAcrossDifferentIdentifierFields() {
        // "savePatient" is satisfiable via nameNormalized; "PatientServiceImpl" only via
        // qualifiedNameNormalized — each is an independent FILTER clause, AND across them.
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("PatientServiceImpl", "savePatient")))
                .containsExactly(METHOD.id());
        // swap so neither token is in searchableText words; still AND-satisfied via the identifier fields.
        assertThat(ids(s, "savePatient", required("savePatient", "PatientServiceImpl")))
                .containsExactly(METHOD.id());
    }

    // ---- prohibited-token symmetry ----

    @Test
    void prohibitedTypeTokenExcludesTheMethodViaQualifiedName() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        List<String> result = ids(s, "patient", prohibited("PatientServiceImpl"));
        assertThat(result).doesNotContain(METHOD.id());
        // an unrelated artifact whose qualifiedName lacks the prohibited substring is NOT excluded.
        assertThat(result).contains(DASHBOARD.id());
    }

    // ---- C-1: analyzer-dropped (punctuation) token is a no-op, not a corpus-wipe ----

    @Test
    void punctuationOnlyRequiredTokenIsANoOp() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        List<String> plain = ids(s, "patient", QueryFilters.empty());
        assertThat(ids(s, "patient", required("!!!"))).isEqualTo(plain);
    }

    // ---- C-2: a multi-word required token keeps AND-within-token semantics ----

    @Test
    void multiWordRequiredTokenRequiresAllWords() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("save patient"))).containsExactly(METHOD.id());
        // "save nonexistent": "save" present but "nonexistent" absent → AND fails → excluded.
        assertThat(ids(s, "savePatient", required("save nonexistent"))).isEmpty();
    }

    // ---- I-1: wildcard metacharacters in a token are literal (escaped) ----

    @Test
    void wildcardMetacharactersAreTreatedLiterally() {
        // "patientservice*impl" must NOT act as a wildcard matching "patientserviceimpl"; escaped → literal.
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("patientservice*impl"))).isEmpty();
    }

    // ---- uppercase token on the identifier path ----

    @Test
    void uppercaseRequiredTokenNormalizesToLowercasedKeywordField() {
        LuceneArtifactSearch s = indexed(METHOD, DASHBOARD);
        assertThat(ids(s, "savePatient", required("PATIENTSERVICEIMPL"))).containsExactly(METHOD.id());
    }

    // ---- determinism across insertion order ----

    @Test
    void resultIsDeterministicAcrossIndexInsertionOrder() {
        List<Artifact> forward = List.of(METHOD, DASHBOARD);
        List<Artifact> reversed = new ArrayList<>(forward);
        Collections.reverse(reversed);
        LuceneArtifactSearch a = new LuceneArtifactSearch();
        a.index(forward, "gen-132");
        LuceneArtifactSearch b = new LuceneArtifactSearch();
        b.index(reversed, "gen-132");
        QueryFilters f = required("PatientServiceImpl");
        assertThat(ids(a, "savePatient", f)).isEqualTo(ids(b, "savePatient", f));
    }
}
