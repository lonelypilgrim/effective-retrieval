package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T044 (US2, FR-005/SC-009) — two Party (no override) in two files → ONE PARTY id, merged evidence. */
class OfbizDuplicateConvergenceTest {

    @TempDir
    Path projectRoot;

    @Test
    void twoPartyDeclarationsConvergeToOneTableWithMergedEvidence() {
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel-conv-a.xml", "a/entitymodel.xml")
                .writeResource("golden-entitymodel-conv-b.xml", "b/entitymodel.xml")
                .extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();

        assertThat(tables).hasSize(1);
        Artifact party = tables.getFirst();
        assertThat(party.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
        // Merged evidence carries BOTH locations; the lexicographically-smallest path (a/) is primary.
        assertThat(party.evidence()).extracting(e -> e.sourcePath())
                .containsExactly("a/entitymodel.xml", "b/entitymodel.xml");
    }
}
