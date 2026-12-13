package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Feature 509 (FR-009, plan R6): withdraws the one id sql-schema 0.1.0 minted in error. Before 509,
 * {@code CREATE TABLE IF NOT EXISTS x} produced a {@code db.table} named {@code IF}. 0.2.0 names {@code x},
 * so the old id disappears from a file that did not change. When {@code x} is also created by another file,
 * that is a net loss the change set cannot explain, and the 337 shrink guard would refuse the upgrade.
 *
 * <p>The withdrawal is exact. It names the legacy id only when the prior serving generation's own artifact
 * for it was a sql-schema {@code db.table} whose DDL evidence is an IF NOT EXISTS statement, and this run
 * no longer emits it. A bare {@code CREATE TABLE IF (...)} still emits that id, so it is never withdrawn,
 * and any other loss is left for the guard to judge.
 */
final class SqlScriptLegacyWithdrawals {

    static final String LEGACY_IF_ID = "db.table:catalog=@missing;schema=@missing;table=u:IF";
    private static final Pattern IF_NOT_EXISTS = Pattern.compile(
            "\\bCREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\b", Pattern.CASE_INSENSITIVE);

    private SqlScriptLegacyWithdrawals() {
    }

    static Set<String> verify(List<Artifact> current, RebindingContext context) {
        if (context.priorGeneration().isEmpty() || !context.priorArtifactIds().contains(LEGACY_IF_ID)
                || current.stream().anyMatch(a -> a.id().equals(LEGACY_IF_ID))) {
            return Set.of();
        }
        boolean legacy = context.priorArtifact(LEGACY_IF_ID)
                .filter(old -> "sql-schema".equals(old.producer()) && "db.table".equals(old.kind()))
                .filter(old -> old.evidence().stream().map(Evidence::snippet)
                        .anyMatch(snippet -> snippet != null && IF_NOT_EXISTS.matcher(snippet).find()))
                .isPresent();
        return legacy ? Set.of(LEGACY_IF_ID) : Set.of();
    }
}
