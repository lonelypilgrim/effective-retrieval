package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 — the END-TO-END glob-matching matrix through the PRODUCTION index path (the
 * {@code attr.<key>} field is indexed by the java plugin, queried via a Lucene {@code WildcardQuery},
 * and matched by Lucene's own glob engine). This pins, on real indexed values, the {@code *}/{@code ?}
 * positional grammar and case-sensitivity that the unit-layer {@code KindGlobs}/compiler tests assert
 * only structurally. Each test asserts the EXACT matched id set on a deterministic three-class corpus.
 */
class StructuralGlobMatchMatrixTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        // Three classes whose simple names share/differ in prefixes/suffixes/length so each glob row
        // selects a DISTINCT subset.
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/acme/PatientService.java",
                "package org.acme;\npublic class PatientService {}\n");
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/acme/PaymentService.java",
                "package org.acme;\npublic class PaymentService {}\n");
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/acme/Patient.java",
                "package org.acme;\npublic class Patient {}\n");
        service = StructuralSearchFixture.indexAndServe(projectRoot);
    }

    private List<String> namesMatching(String nameGlob) {
        return service.structuralSearchOutcome(new StructuralSearchRequest(
                        new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", nameGlob)))))
                .response().data().stream().map(RankedResult::name).sorted().toList();
    }

    @Test
    void suffixStarSelectsBothServiceClassesButNotThePlainPatient() {
        assertThat(namesMatching("Pa*Service")).containsExactly("PatientService", "PaymentService");
    }

    @Test
    void prefixStarSelectsEveryClassEndingInService() {
        assertThat(namesMatching("*Service")).containsExactly("PatientService", "PaymentService");
    }

    @Test
    void literalPrefixWithTrailingStarMatchesTheEmptyRunToo() {
        // "Patient*" matches "Patient" (empty run) AND "PatientService" (run = "Service").
        assertThat(namesMatching("Patient*")).containsExactly("Patient", "PatientService");
    }

    @Test
    void infixStarSelectsBySharedPrefixAndSuffixAcrossDifferentMiddles() {
        // "Pa*t" -> "Patient" (Pa+tien+t). Neither service class ends in 't'.
        assertThat(namesMatching("Pa*t")).containsExactly("Patient");
    }

    @Test
    void questionMarkMatchesExactlyOneCharacter() {
        // "Patien?" = "Patien" + exactly one char -> "Patient" only; "PatientService" is too long.
        assertThat(namesMatching("Patien?")).containsExactly("Patient");
    }

    @Test
    void questionMarkDoesNotMatchZeroCharacters() {
        // "Patient?" requires one trailing char; "Patient" (no trailing char) does NOT match, and
        // "PatientService" has more than one trailing char.
        assertThat(namesMatching("Patient?")).isEmpty();
    }

    @Test
    void aLiteralWithNoMetacharIsAnExactFullNameMatchNotAPrefix() {
        // "Patient" must match ONLY the class literally named Patient, not PatientService.
        assertThat(namesMatching("Patient")).containsExactly("Patient");
    }

    @Test
    void caseSensitiveMismatch_lowercaseGlobDoesNotMatchACapitalizedName() {
        // attr.<key> is a keyword field stored verbatim; a lowercase query never matches a capitalized
        // value (no case folding).
        assertThat(namesMatching("patient*")).isEmpty();
        assertThat(namesMatching("*service")).isEmpty();
    }

    @Test
    void aBareStarOnTheNameMatchesEveryClassInTheKind() {
        assertThat(namesMatching("*")).containsExactly("Patient", "PatientService", "PaymentService");
    }
}
