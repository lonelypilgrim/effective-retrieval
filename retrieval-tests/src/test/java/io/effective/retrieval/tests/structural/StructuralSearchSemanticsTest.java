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
 * Feature 272 (T028a/T029a/T029b, US1) — kind-universe + intersection + EXACT-match-style semantics
 * over a real indexed corpus.
 */
class StructuralSearchSemanticsTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        // PatientService: a public class + a public method + a non-public (package-private) class.
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                + "public class PatientService {\n"
                + "    public void save() {}\n"
                + "}\n");
        // A package-private (NOT public) class whose name also ends with the visibility token's prefix.
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/api/InternalHelper.java",
                "package org.openmrs.api;\nclass InternalHelper {}\n");
        service = StructuralSearchFixture.indexAndServe(projectRoot);
    }

    private List<String> ids(StructuralSearchRequest request) {
        return service.structuralSearchOutcome(request).response().data().stream()
                .map(RankedResult::artifactId).toList();
    }

    @Test
    void satisfiableIntersectionMatchesSameSetAsTheNarrowKind() {
        // T029a: AND(kind=java.method, kind=java.*) == AND(kind=java.method).
        List<String> intersection = ids(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "java.method"), new Leaf("kind", "java.*")))));
        List<String> narrow = ids(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "java.method")))));
        assertThat(intersection).isEqualTo(narrow);
        assertThat(intersection).containsExactly("java.method:org.openmrs.api.PatientService#save()");
    }

    @Test
    void exactAttributeMatchesOnlyTheLiteralStoredValue() {
        // T029b: visibility is EXACT; "public" matches the public class, NOT the package-private one.
        List<String> ids = ids(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("visibility", "public")))));
        assertThat(ids).containsExactly("java.class:org.openmrs.api.PatientService");
    }

    @Test
    void exactAttributeDoesNotSubstringMatch() {
        // "publi" must NOT match the stored "public" (EXACT term, not a prefix).
        assertThat(ids(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("visibility", "publi")))))).isEmpty();
    }
}
