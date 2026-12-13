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
 * Feature 272 (T030, G1, US1, FR-026) — {@code java.constructor} signature search end-to-end:
 * {@code parameterTypes} + at least one other declared attribute ({@code containingType}) returns the
 * exact constructors. Proves {@code java.constructor} carries {@code parameterTypes} (RC-001).
 */
class StructuralSearchConstructorTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/api/Account.java",
                "package org.openmrs.api;\n"
                + "public class Account {\n"
                + "    public Account(String name) {}\n"
                + "    public Account(String name, int balance) {}\n"
                + "    public Account() {}\n"
                + "}\n");
        service = StructuralSearchFixture.indexAndServe(projectRoot);
    }

    @Test
    void constructorSignatureSearchReturnsExactConstructorsByParameterTypeAndContainingType() {
        List<String> ids = service.structuralSearchOutcome(new StructuralSearchRequest(
                new And(List.of(
                        new Leaf("kind", "java.constructor"),
                        new Leaf("containingType", "org.openmrs.api.Account"),
                        new Leaf("parameterTypes", "String"))))).response().data().stream()
                .map(RankedResult::artifactId).toList();
        // Both String-bearing constructors match (any-match on the MULTI parameterTypes); the no-arg
        // constructor does NOT (it has no String parameter).
        assertThat(ids).containsExactly(
                "java.constructor:org.openmrs.api.Account#<init>(String)",
                "java.constructor:org.openmrs.api.Account#<init>(String,int)");
    }

    @Test
    void noArgConstructorIsExcludedByTheParameterTypeConstraint() {
        List<String> ids = service.structuralSearchOutcome(new StructuralSearchRequest(
                new And(List.of(
                        new Leaf("kind", "java.constructor"),
                        new Leaf("parameterTypes", "String"))))).response().data().stream()
                .map(RankedResult::artifactId).toList();
        assertThat(ids).doesNotContain("java.constructor:org.openmrs.api.Account#<init>()");
    }
}
