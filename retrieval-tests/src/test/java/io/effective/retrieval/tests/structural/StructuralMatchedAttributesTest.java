package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T032a, FR-024/FR-005, TQ-003) — exact {@code matchedAttributes} disclosure on a MULTI
 * leaf ({@code annotations}): the exact leaf key, the concrete matched value(s), and {@code anyMatch=true}.
 */
class StructuralMatchedAttributesTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/api/TxService.java",
                "package org.openmrs.api;\n"
                + "@Service\n"
                + "@Transactional\n"
                + "public class TxService {}\n");
        service = StructuralSearchFixture.indexAndServe(projectRoot);
    }

    @Test
    void multiAnnotationsLeafDisclosesExactMatchedValueAndAnyMatchTrue() {
        StructuralSearchOutcome outcome = service.structuralSearchOutcome(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("annotations", "Transactional")))));
        List<MatchedAttribute> matched =
                outcome.matchedAttributes().get("java.class:org.openmrs.api.TxService");
        // annotations is MULTI -> anyMatch=true; only the matched value "Transactional" is disclosed
        // (NOT the also-present "Service" annotation, which did not match this leaf's glob).
        assertThat(matched).containsExactly(
                new MatchedAttribute("annotations", List.of("Transactional"), true));
    }
}
