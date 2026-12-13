package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static io.effective.retrieval.plugin.sql.SqlScriptLegacyWithdrawals.LEGACY_IF_ID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 509 (FR-009, plan R6), each guard of the withdrawal on its own (final diff gate, Opus r1): the
 * legacy {@code IF} id is withdrawn only when the prior generation's sql-schema {@code db.table} came from an
 * IF NOT EXISTS statement and this run no longer emits that id.
 */
class SqlScriptLegacyWithdrawalsTest {

    private static final String IF_NOT_EXISTS = "CREATE TABLE IF NOT EXISTS ACME_AUDIT (ID INT);";
    private static final String BARE_IF = "CREATE TABLE IF (ID INT);";

    @Test
    void aPriorIfNotExistsTableNoLongerEmittedIsWithdrawn() {
        assertThat(SqlScriptLegacyWithdrawals.verify(List.of(), context(table("sql-schema", IF_NOT_EXISTS))))
                .containsExactly(LEGACY_IF_ID);
    }

    @Test
    void aTableTheRunStillEmitsAsIfIsNeverWithdrawn() {
        Artifact stillEmitted = table("sql-schema", BARE_IF);

        assertThat(SqlScriptLegacyWithdrawals.verify(List.of(stillEmitted),
                context(table("sql-schema", IF_NOT_EXISTS)))).isEmpty();
    }

    @Test
    void aPriorBareIfTableIsNotTheLegacyDefect() {
        assertThat(SqlScriptLegacyWithdrawals.verify(List.of(), context(table("sql-schema", BARE_IF)))).isEmpty();
    }

    @Test
    void anotherProducersIfArtifactIsNotWithdrawn() {
        assertThat(SqlScriptLegacyWithdrawals.verify(List.of(), context(table("jpa-hibernate", IF_NOT_EXISTS))))
                .isEmpty();
    }

    @Test
    void withoutAPriorGenerationNothingIsWithdrawn() {
        RebindingContext none = new RebindingContext(Set.of(LEGACY_IF_ID), Set.of(), ParseRunState.create(), null);

        assertThat(SqlScriptLegacyWithdrawals.verify(List.of(), none)).isEmpty();
    }

    private static Artifact table(String producer, String snippet) {
        Evidence evidence = new Evidence(producer, "db/schema.sql", 1, 1, snippet, "DDL table declaration",
                Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        return new Artifact(LEGACY_IF_ID, "db.table", "root", "IF", "IF", "Database table IF", snippet,
                "db/schema.sql", Map.of(), producer, "artifacts-1", List.of(evidence));
    }

    private static RebindingContext context(Artifact prior) {
        RebindingContext.PriorFacts facts = new RebindingContext.PriorFacts() {
            @Override
            public String generation() {
                return "prior-generation";
            }

            @Override
            public Optional<Artifact> artifact(String id) {
                return id.equals(prior.id()) ? Optional.of(prior) : Optional.empty();
            }

            @Override
            public Iterable<Link> linksFrom(String id) {
                return List.of();
            }
        };
        return new RebindingContext(Set.of(prior.id()), Set.of(), ParseRunState.create(), facts);
    }
}
