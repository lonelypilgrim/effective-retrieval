package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T061 (US3, FR-006) — EntityQuery.use(delegator).from("Party") → one reads edge. */
class OfbizEntityQueryFormTest {

    @TempDir
    Path projectRoot;

    @Test
    void entityQueryFromIsRecognizedAsReads() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("EntityQueryForm");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        assertThat(run.linksOfType("reads")).hasSize(1);
        Link reads = run.linksOfType("reads").getFirst();
        assertThat(reads.sourceId())
                .isEqualTo("java.method:com.example.dao.EntityQueryForm#loadParty()");
        assertThat(reads.targetId())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
        assertThat(run.linksOfType("writes")).isEmpty();
    }
}
