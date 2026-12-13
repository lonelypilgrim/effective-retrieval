package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T045 (US2, FR-005/SC-016) — two Party with divergent resolved table names → first-wins
 * (lexicographically-smallest path) map entry; the loser mints its own distinct id; exactly one
 * entity_name_conflict WARN. HARD-PINS the winner = PARTY_V2 (conflict-a sorts before conflict-b).
 */
class OfbizEntityNameConflictTest {

    @TempDir
    Path projectRoot;

    @Test
    void divergentTableNamesResolveFirstWinsWithConflictDiagnostic() {
        ExtractionContext context = OfbizFixture.at(projectRoot)
                // conflict-a.xml (table-name=PARTY_V2) sorts BEFORE conflict-b.xml → PARTY_V2 wins.
                .writeResource("golden-entitymodel-conflict-a.xml", "conflict-a/entitymodel.xml")
                .writeResource("golden-entitymodel-conflict-b.xml", "conflict-b/entitymodel.xml")
                .extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();

        // Both nodes exist (winner PARTY_V2, loser PARTY) — distinct ids.
        assertThat(tables).extracting(Artifact::id).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=@missing;table=u:PARTY_V2",
                "db.table:catalog=@missing;schema=@missing;table=u:PARTY");

        List<Diagnostic> conflicts = context.diagnostics().stream()
                .filter(d -> "ofbiz.entity.entity_name_conflict".equals(d.code()))
                .toList();
        assertThat(conflicts).hasSize(1);
        Diagnostic conflict = conflicts.getFirst();
        assertThat(conflict.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(conflict.details()).containsEntry("entityName", "Party");
        assertThat(conflict.details()).containsEntry("winningTable", "PARTY_V2");
        // Names BOTH locations.
        assertThat(String.valueOf(conflict.details().get("winningPath")))
                .isEqualTo("conflict-a/entitymodel.xml");
        assertThat(String.valueOf(conflict.details().get("losingPath")))
                .isEqualTo("conflict-b/entitymodel.xml");
    }
}
