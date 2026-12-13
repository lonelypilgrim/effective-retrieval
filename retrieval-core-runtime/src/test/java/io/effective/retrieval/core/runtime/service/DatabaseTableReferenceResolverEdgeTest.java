package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseTableReferenceResolverEdgeTest {
    private final DatabaseTableReferenceResolver resolver = new DatabaseTableReferenceResolver();

    @Test
    void exactCanonicalTableIdWinsBeforeLegacyCompatibilityLookup() {
        Artifact canonical = table("SALES", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolver.resolve(canonical.id(),
                id -> Optional.of(canonical).filter(artifact -> artifact.id().equals(id)),
                legacyId -> {
                    throw new AssertionError("legacy lookup should not run for canonical IDs");
                },
                2,
                "generation-017");

        assertThat(result.requestedId()).isEqualTo(canonical.id());
        assertThat(result.resolvedId()).isEqualTo(canonical.id());
        assertThat(result.legacy()).isFalse();
        assertThat(result.ambiguous()).isFalse();
        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void legacyShapedExactArtifactIdPassesThroughWithoutCreatingDuplicateIdentity() {
        Artifact legacyArtifact = legacyTableArtifact("db.table:ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolver.resolve("db.table:ORDERS",
                id -> Optional.of(legacyArtifact).filter(artifact -> artifact.id().equals(id)),
                legacyId -> List.of(table("SALES", "ORDERS"), table("ARCHIVE", "ORDERS")),
                2,
                "generation-017");

        assertThat(result.resolvedId()).isEqualTo("db.table:ORDERS");
        assertThat(result.legacy()).isFalse();
        assertThat(result.ambiguous()).isFalse();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void nullBlankAndNonTableInputsArePassthroughReferences() {
        assertPassthrough(null, "");
        assertPassthrough("   ", "");
        assertPassthrough("java.class:OrderService", "java.class:OrderService");
        assertPassthrough("spring.bean:orderService", "spring.bean:orderService");
        assertPassthrough("db.view:ORDERS", "db.view:ORDERS");
    }

    @Test
    void legacyResolutionMatchesLegacyIdCaseInsensitivelyButReturnsCanonicalCase() {
        Artifact sales = table("SALES", "Orders");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:orders", List.of(sales), 5);

        assertThat(result.resolvedId()).isEqualTo(sales.id());
        assertThat(result.candidates()).containsExactly(sales.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
        assertThat(result.diagnostics().getFirst().details())
                .containsEntry("legacyId", "db.table:orders")
                .containsEntry("canonicalId", sales.id());
    }

    @Test
    void schemaQualifiedLegacyReferenceResolvesMatchingCanonicalTable() {
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:SALES.ORDERS",
                List.of(archive, sales), 5);

        assertThat(result.ambiguous()).isFalse();
        assertThat(result.resolvedId()).isEqualTo(sales.id());
        assertThat(result.candidates()).containsExactly(sales.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void catalogSchemaQualifiedLegacyReferenceResolvesMatchingCanonicalTable() {
        Artifact erpSales = table("ERP", "SALES", "ORDERS");
        Artifact crmSales = table("CRM", "SALES", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ERP.SALES.ORDERS",
                List.of(crmSales, erpSales), 5);

        assertThat(result.ambiguous()).isFalse();
        assertThat(result.resolvedId()).isEqualTo(erpSales.id());
        assertThat(result.candidates()).containsExactly(erpSales.id());
    }

    @Test
    void malformedQualifiedLegacyReferencesRemainSafelyUnresolved() {
        List<Artifact> artifacts = List.of(table("ERP", "SALES", "ORDERS"));

        DatabaseTableReferenceResolver.Resolution tooManyParts = resolve("db.table:ERP.SALES.ORDERS.EXTRA",
                artifacts, 5);
        DatabaseTableReferenceResolver.Resolution emptyPart = resolve("db.table:SALES.", artifacts, 5);

        assertThat(tooManyParts.resolvedId()).isEqualTo("db.table:ERP.SALES.ORDERS.EXTRA");
        assertThat(tooManyParts.candidates()).isEmpty();
        assertThat(tooManyParts.diagnostics()).isEmpty();
        assertThat(emptyPart.resolvedId()).isEqualTo("db.table:SALES.");
        assertThat(emptyPart.candidates()).isEmpty();
        assertThat(emptyPart.diagnostics()).isEmpty();
    }

    @Test
    void ambiguityIgnoresNonTableArtifactsWithMatchingLegacyField() {
        Artifact table = table("SALES", "ORDERS");
        Artifact entity = new Artifact("jpa.entity:Order", "jpa.entity", "orders", "Order",
                "com.example.Order", "JPA entity", "Order entity", "src/Order.java:L1-L8",
                table.fields(), "jpa", "generation-017", table.evidence());

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS", List.of(table, entity), 5);

        assertThat(result.ambiguous()).isFalse();
        assertThat(result.resolvedId()).isEqualTo(table.id());
        assertThat(result.candidates()).containsExactly(table.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void ambiguousCandidatesAreSortedByCanonicalIdBeforeBounding() {
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");
        Artifact audit = table("AUDIT", "ORDERS");
        Artifact zed = table("ZED", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS",
                List.of(zed, sales, audit, archive), 3);

        assertThat(result.ambiguous()).isTrue();
        assertThat(result.candidates()).containsExactly(archive.id(), audit.id(), sales.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
        assertThat(result.diagnostics().getFirst().details())
                .containsEntry("candidateCount", 4)
                .containsEntry("returnedCandidateCount", 3)
                .containsEntry("maxCandidates", 3)
                .containsEntry("candidateIds", result.candidates());
    }

    @Test
    void negativeAndZeroBoundsStillReturnOneCandidateButNeverResolveAmbiguity() {
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");

        DatabaseTableReferenceResolver.Resolution zero = resolve("db.table:ORDERS",
                List.of(sales, archive), 0);
        DatabaseTableReferenceResolver.Resolution negative = resolve("db.table:ORDERS",
                List.of(sales, archive), -9);

        assertThat(zero.ambiguous()).isTrue();
        assertThat(zero.candidates()).containsExactly(archive.id());
        assertThat(zero.diagnostics().getFirst().details())
                .containsEntry("candidateCount", 2)
                .containsEntry("returnedCandidateCount", 1);
        assertThat(negative.ambiguous()).isTrue();
        assertThat(negative.candidates()).containsExactly(archive.id());
        assertThat(negative.diagnostics().getFirst().details())
                .containsEntry("candidateCount", 2)
                .containsEntry("returnedCandidateCount", 1);
    }

    @Test
    void oneCandidateStillResolvesWhenRequestedBoundIsZero() {
        Artifact table = table("SALES", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS", List.of(table), 0);

        assertThat(result.ambiguous()).isFalse();
        assertThat(result.resolvedId()).isEqualTo(table.id());
        assertThat(result.candidates()).containsExactly(table.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void unresolvedLegacyReferenceKeepsOriginalInputAndDoesNotInventDiagnostics() {
        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:INVOICE",
                List.of(table("SALES", "ORDERS")), 5);

        assertThat(result.requestedId()).isEqualTo("db.table:INVOICE");
        assertThat(result.resolvedId()).isEqualTo("db.table:INVOICE");
        assertThat(result.legacy()).isTrue();
        assertThat(result.ambiguous()).isFalse();
        assertThat(result.candidates()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void ambiguousDiagnosticCarriesStableRecoveryMetadata() {
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");

        DatabaseTableReferenceResolver.Resolution result = resolve("db.table:ORDERS",
                List.of(sales, archive), 2);
        Diagnostic diagnostic = result.diagnostics().getFirst();

        assertThat(diagnostic.code()).isEqualTo(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
        assertThat(diagnostic.severity().name()).isEqualTo("WARN");
        assertThat(diagnostic.message()).isEqualTo("Legacy database table ID matches multiple qualified table artifacts.");
        assertThat(diagnostic.recommendedAction()).isEqualTo("Use the canonical qualified database table artifact ID.");
        assertThat(diagnostic.generationId()).isEqualTo("generation-017");
        assertThat(diagnostic.producer()).isEqualTo("core-runtime");
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(archive.id(), sales.id());
    }

    private void assertPassthrough(String input, String expected) {
        DatabaseTableReferenceResolver.Resolution result = resolver.resolve(input,
                id -> Optional.empty(),
                legacyId -> {
                    throw new AssertionError("legacy lookup should not run for passthrough inputs");
                },
                2,
                "generation-017");

        assertThat(result.requestedId()).isEqualTo(expected);
        assertThat(result.resolvedId()).isEqualTo(expected);
        assertThat(result.legacy()).isFalse();
        assertThat(result.ambiguous()).isFalse();
        assertThat(result.diagnostics()).isEmpty();
    }

    private DatabaseTableReferenceResolver.Resolution resolve(String artifactId, List<Artifact> artifacts,
                                                              int maxCandidates) {
        return resolver.resolve(artifactId,
                id -> artifacts.stream().filter(artifact -> artifact.id().equals(id)).findFirst(),
                legacyId -> artifacts,
                maxCandidates,
                "generation-017");
    }

    private Artifact table(String schema, String table) {
        return table(null, schema, table);
    }

    private Artifact table(String catalog, String schema, String table) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(catalog, schema, table, "edge-test");
        Evidence evidence = new Evidence("resolver-edge-test", "db/schema.sql", 1, 1, table, "fixture",
                Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "orders", table, identity.qualifiedName(),
                "table " + identity.qualifiedName(), "search " + identity.qualifiedName(),
                "db/schema.sql:L1-L1", identity.fields(), "resolver-edge-test", "generation-017",
                List.of(evidence));
    }

    private Artifact legacyTableArtifact(String id) {
        Evidence evidence = new Evidence("resolver-edge-test", "db/schema.sql", 1, 1, id, "legacy fixture",
                Confidence.INFERRED);
        return new Artifact(id, "db.table", "orders", "ORDERS", "ORDERS", "legacy table",
                "legacy table", "db/schema.sql:L1-L1", java.util.Map.of(), "resolver-edge-test",
                "generation-017", List.of(evidence));
    }
}
