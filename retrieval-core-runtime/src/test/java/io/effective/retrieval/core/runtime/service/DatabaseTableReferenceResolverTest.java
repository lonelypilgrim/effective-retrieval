package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseTableReferenceResolverTest {
    private final DatabaseTableReferenceResolver resolver = new DatabaseTableReferenceResolver();

    @Test
    void passesCanonicalAndNonTableReferencesThroughWithoutDiagnostics() {
        Artifact table = table("SALES", "ORDERS");
        DatabaseTableReferenceResolver.Resolution canonical = resolve(table.id(), List.of(table), 5);
        DatabaseTableReferenceResolver.Resolution javaClass = resolve("java.class:OrderService", List.of(table), 5);

        assertThat(canonical.resolvedId()).isEqualTo(table.id());
        assertThat(canonical.legacy()).isFalse();
        assertThat(canonical.diagnostics()).isEmpty();
        assertThat(javaClass.resolvedId()).isEqualTo("java.class:OrderService");
        assertThat(javaClass.legacy()).isFalse();
    }

    @Test
    void resolvesLegacyTableReferenceWhenExactlyOneCandidateExists() {
        Artifact table = table("SALES", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS", List.of(table), 5);

        assertThat(result.resolvedId()).isEqualTo(table.id());
        assertThat(result.candidates()).containsExactly(table.id());
        assertThat(result.ambiguous()).isFalse();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
        assertThat(result.diagnostics().getFirst().details()).containsEntry("requestedId", "db.table:ORDERS")
                .containsEntry("resolvedId", table.id())
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("canonicalId", table.id());
    }

    @Test
    void preservesUnresolvedLegacyReferenceWhenNoCandidateExists() {
        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS", List.of(), 5);

        assertThat(result.resolvedId()).isEqualTo("db.table:ORDERS");
        assertThat(result.legacy()).isTrue();
        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void returnsSortedBoundedAmbiguityForLegacyReference() {
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");
        Artifact audit = table("AUDIT", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS",
                List.of(sales, archive, audit), 2);

        assertThat(result.ambiguous()).isTrue();
        assertThat(result.resolvedId()).isEqualTo("db.table:ORDERS");
        assertThat(result.candidates()).containsExactly(archive.id(), audit.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
        assertThat(result.diagnostics().getFirst().details()).containsEntry("candidateCount", 3)
                .containsEntry("returnedCandidateCount", 2)
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("candidateIds", result.candidates())
                .containsEntry("maxCandidates", 2);
    }

    @Test
    void detectsAmbiguityBeforeApplyingSingleCandidateBound() {
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS",
                List.of(sales, archive), 1);

        assertThat(result.ambiguous()).isTrue();
        assertThat(result.resolvedId()).isEqualTo("db.table:ORDERS");
        assertThat(result.candidates()).containsExactly(archive.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
        assertThat(result.diagnostics().getFirst().details()).containsEntry("candidateCount", 2)
                .containsEntry("returnedCandidateCount", 1);
    }

    private DatabaseTableReferenceResolver.Resolution resolve(String artifactId, List<Artifact> artifacts,
                                                              int maxCandidates) {
        return resolver.resolve(artifactId,
                id -> artifacts.stream().filter(artifact -> artifact.id().equals(id)).findFirst(),
                legacyId -> artifacts.stream()
                        .filter(artifact -> legacyId.equalsIgnoreCase(String.valueOf(artifact.fields().get("legacyId"))))
                        .toList(),
                maxCandidates,
                "generation-017");
    }

    private Artifact table(String schema, String table) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, schema, table, "test");
        Evidence evidence = new Evidence("resolver-test", "db/schema.sql", 1, 1, table, "fixture",
                Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "orders", table, identity.qualifiedName(),
                "table " + identity.qualifiedName(), "search " + identity.qualifiedName(),
                "db/schema.sql:L1-L1", identity.fields(), "resolver-test", "generation-017",
                List.of(evidence));
    }
}
