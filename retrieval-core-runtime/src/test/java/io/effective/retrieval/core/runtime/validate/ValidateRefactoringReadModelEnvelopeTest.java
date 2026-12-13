package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 — envelope-level behaviors NOT covered by the per-domain/per-cell tests: includeInferred=false
 * drops calls + class-level tests; summary byDomain/bySeverity counts; missingEvidence population; empty
 * snapshot / null change type envelopes; enforceResponseSize byte-trim under a pathological payload.
 */
class ValidateRefactoringReadModelEnvelopeTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    @Test
    void includeInferredFalseDropsCallsAndClassLevelTestsButKeepsExactWeb() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Svc", "java.class", "Svc", "Svc.java")
                .add("web.servlet:web.xml#s", "web.servlet", "s", "web.xml")
                .add("java.method:org.x.C#m()", "java.method", "m", "C.java")
                .add("test.junit.method:org.x.T#t", "test.junit.method", "t", "T.java")
                .link("web.servlet:web.xml#s", "java.class:org.x.Svc", "web.handled_by", Confidence.EXACT)
                .link("java.method:org.x.C#m()", "java.class:org.x.Svc", "calls", Confidence.INFERRED)
                .link("test.junit.method:org.x.T#t", "java.class:org.x.Svc", "tests", Confidence.HEURISTIC)
                .build();

        ValidationResult withInferred = readModel.validate(g, "java.class:org.x.Svc", ChangeType.DELETE,
                null, null, null, true);
        assertThat(withInferred.findings()).extracting(Finding::domain)
                .contains(Domains.WEB_SERVLET, Domains.JAVA_CALLER, Domains.JUNIT_CALLER);

        ValidationResult withoutInferred = readModel.validate(g, "java.class:org.x.Svc", ChangeType.DELETE,
                null, null, null, false);
        assertThat(withoutInferred.findings()).extracting(Finding::domain)
                .contains(Domains.WEB_SERVLET)
                .doesNotContain(Domains.JAVA_CALLER, Domains.JUNIT_CALLER);
    }

    @Test
    void summaryByDomainAndBySeverityCountFindings() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("db.table:T", "db.table", "T", "schema.xml")
                .add("liquibase.changeset:c1", "liquibase.changeset", "c1", "log.xml")
                .add("liquibase.changeset:c2", "liquibase.changeset", "c2", "log.xml")
                .add("jpa.entity:org.x.E", "jpa.entity", "E", "E.java")
                .link("liquibase.changeset:c1", "db.table:T", "changeset.creates_table", Confidence.EXACT)
                .link("liquibase.changeset:c2", "db.table:T", "changeset.creates_table", Confidence.EXACT)
                .link("jpa.entity:org.x.E", "db.table:T", "maps_to", Confidence.EXACT)
                .build();
        ValidationResult result = readModel.validate(g, "db.table:T", ChangeType.DELETE, null, null, null, true);

        assertThat(result.byDomain()).containsEntry("liquibase", 2).containsEntry("jpa.mapping", 1);
        assertThat(result.bySeverity()).containsEntry("BREAKING", 3);
    }

    @Test
    void missingEvidenceRecordsDependentsReachedWithoutEvidence() {
        // Build a link with EMPTY evidence directly, then assert the dependent is recorded.
        Artifact table = new Artifact("db.table:T", "db.table", "root", "T", "T", "T", "T", "schema.xml",
                Map.of(), "test", "g", List.of(new Evidence("t", "schema.xml", 1, 1, "s", "r", Confidence.EXACT)));
        Artifact changeset = new Artifact("liquibase.changeset:c1", "liquibase.changeset", "root", "c1", "c1",
                "c1", "c1", "log.xml", Map.of(), "test", "g",
                List.of(new Evidence("t", "log.xml", 1, 1, "s", "r", Confidence.EXACT)));
        Link noEvidence = new Link("changeset.creates_table:c1->T", "liquibase.changeset:c1", "db.table:T",
                "changeset.creates_table", Confidence.EXACT, "r", Map.of(), "test", "g",
                List.of(new Evidence("t", "  ", null, null, "s", "r", Confidence.EXACT)));
        GraphSnapshot g = new GraphSnapshotStore().build("g", "g", List.of(table, changeset),
                List.of(noEvidence));

        ValidationResult result = readModel.validate(g, "db.table:T", ChangeType.DELETE, null, null, null, true);
        assertThat(result.missingEvidence()).contains("liquibase.changeset:c1");
        assertThat(result.findings()).singleElement()
                .satisfies(f -> assertThat(f.evidence()).isNull());
    }

    @Test
    void emptySnapshotIsSubjectNotFound() {
        // Feature 235 (FR-003b) re-baseline: a loaded-but-empty index (snapshot != null, artifactCount() == 0)
        // is an honest present index (191 I-A), not not_indexed. The subject cannot resolve in an empty graph,
        // so the honest verdict is subject_not_found — NOT the old not_indexed re-index loop trap.
        GraphSnapshot empty = new GraphSnapshotStore().build("g", "g", List.of(), List.of());
        ValidationResult result = readModel.validate(empty, "java.class:org.x.Foo", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);
    }

    @Test
    void nullChangeTypeWithResolvedSubjectIsUnsupportedChangeType() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Foo", "java.class", "Foo", "Foo.java").build();
        ValidationResult result = readModel.validate(g, "java.class:org.x.Foo", null, null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
        assertThat(result.safe()).isFalse();
    }

    @Test
    void movePackageChangeDetectionHandlesDottedFqnAndFilePath() {
        // same FQN (file path form) → false
        assertThat(ValidateRefactoringReadModel.movePackageChangesFqn("java.class:org.x.Foo", "org/x/Foo.java"))
                .isFalse();
        // dotted FQN, same → false
        assertThat(ValidateRefactoringReadModel.movePackageChangesFqn("java.class:org.x.Foo", "org.x.Foo"))
                .isFalse();
        // package change → true
        assertThat(ValidateRefactoringReadModel.movePackageChangesFqn("java.class:org.x.Foo", "org.y.Foo"))
                .isTrue();
        // absent newPath → null (undetermined)
        assertThat(ValidateRefactoringReadModel.movePackageChangesFqn("java.class:org.x.Foo", null)).isNull();
    }
}
