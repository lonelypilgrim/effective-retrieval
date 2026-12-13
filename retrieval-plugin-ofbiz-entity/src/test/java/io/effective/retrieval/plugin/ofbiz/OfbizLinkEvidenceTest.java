package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — link evidence + reason + fields shape (data-model §4): a reads edge carries the producer,
 * call-site path/line, a fragment, a stable reason, the table field, and a deterministic id of the
 * form sourceId:linkType:targetId.
 */
class OfbizLinkEvidenceTest {

    @TempDir
    Path projectRoot;

    @Test
    void readsEdgeCarriesEvidenceReasonFieldsAndDeterministicId() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("DelegatorReads");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Link reads = run.linksOfType("reads").getFirst();
        String sourceId = "java.method:com.example.dao.DelegatorReads#loadParty(String)";
        String targetId = "db.table:catalog=@missing;schema=@missing;table=u:PARTY";

        // The id includes the call-site (path:line) so same-(method,type,table) sites stay distinct.
        assertThat(reads.id()).isEqualTo(sourceId + ":reads:" + targetId
                + "@src/main/java/com/example/dao/DelegatorReads.java:14");
        assertThat(reads.reason()).isEqualTo("Delegator reads PARTY");
        assertThat(reads.fields()).containsEntry("table", "PARTY");
        assertThat(reads.producer()).isEqualTo("ofbiz-entity");

        var evidence = reads.evidence().getFirst();
        assertThat(evidence.producer()).isEqualTo("ofbiz-entity");
        assertThat(evidence.sourcePath())
                .isEqualTo("src/main/java/com/example/dao/DelegatorReads.java");
        assertThat(evidence.lineStart()).isEqualTo(14);
        assertThat(evidence.lineEnd()).isEqualTo(14);
        assertThat(evidence.snippet()).contains("findOne(\"Party\"");
    }
}
