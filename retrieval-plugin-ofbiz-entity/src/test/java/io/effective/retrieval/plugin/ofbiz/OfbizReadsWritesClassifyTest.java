package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T060 (US3, FR-006/SC-002) — findOne→reads, create→writes, correct endpoints, HEURISTIC, no dangling. */
class OfbizReadsWritesClassifyTest {

    @TempDir
    Path projectRoot;

    @Test
    void findOneIsReadsAndCreateIsWritesWithCorrectEndpoints() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("DelegatorReads")
                .writeJava("DelegatorWrites");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Link reads = single(run, "reads");
        assertThat(reads.sourceId())
                .isEqualTo("java.method:com.example.dao.DelegatorReads#loadParty(String)");
        assertThat(reads.targetId())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
        assertThat(reads.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(reads.producer()).isEqualTo("ofbiz-entity");
        assertThat(reads.evidence().getFirst().sourcePath())
                .isEqualTo("src/main/java/com/example/dao/DelegatorReads.java");
        assertThat(reads.evidence().getFirst().lineStart()).isEqualTo(14);

        Link writes = single(run, "writes");
        assertThat(writes.sourceId())
                .isEqualTo("java.method:com.example.dao.DelegatorWrites#createParty(String)");
        assertThat(writes.targetId())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
        assertThat(writes.confidence()).isEqualTo(Confidence.HEURISTIC);

        // No dangling: each edge target id is a minted db.table id.
        for (Link link : run.links) {
            assertThat(run.tables()).extracting(Artifact::id).contains(link.targetId());
        }
    }

    private static Link single(OfbizUs3Support run, String type) {
        return run.linksOfType(type).stream().filter(l -> l.targetId().endsWith("u:PARTY"))
                .findFirst().orElseThrow();
    }
}
