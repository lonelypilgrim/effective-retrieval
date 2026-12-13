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
 * Feature 272 (T028a, US1, FR-009) — the {@code kind}-glob/satisfiability kind universe is the FULL
 * registered artifact-kind set ({@code SchemaRegistry.artifactKinds()}), NOT only kinds carrying
 * structural-attribute declarations. {@code java.enum_constant} is a registered kind with ZERO
 * structural declarations; a kind-only bounded branch on it returns its artifacts, and {@code java.*}
 * expansion includes it.
 */
class StructuralKindUniverseTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/Color.java",
                "package org.openmrs;\npublic enum Color { RED, GREEN }\n");
        service = StructuralSearchFixture.indexAndServe(projectRoot);
    }

    private List<String> ids(StructuralSearchRequest request) {
        return service.structuralSearchOutcome(request).response().data().stream()
                .map(RankedResult::artifactId).toList();
    }

    @Test
    void kindOnlyBranchOnADeclarationlessRegisteredKindReturnsItsArtifacts() {
        // java.enum_constant has NO structural-attribute declarations, yet a kind-only bounded branch
        // returns its artifacts (the universe is the registered-kind set).
        assertThat(ids(new StructuralSearchRequest(new And(List.of(new Leaf("kind", "java.enum_constant"))))))
                .containsExactly(
                        "java.enum_constant:org.openmrs.Color#GREEN",
                        "java.enum_constant:org.openmrs.Color#RED");
    }

    @Test
    void kindGlobExpansionIncludesADeclarationlessRegisteredKind() {
        // java.* must include java.enum_constant in its disjunction (so its constants appear).
        List<String> ids = ids(new StructuralSearchRequest(new And(List.of(new Leaf("kind", "java.*")))));
        assertThat(ids).contains(
                "java.enum_constant:org.openmrs.Color#RED",
                "java.enum_constant:org.openmrs.Color#GREEN",
                "java.enum:org.openmrs.Color");
    }
}
