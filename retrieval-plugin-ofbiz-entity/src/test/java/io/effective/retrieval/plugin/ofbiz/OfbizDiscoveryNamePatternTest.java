package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — the default pattern matches the OFBiz family of split entitymodel files
 * ({@code entitymodel.xml}, {@code entitymodel_party.xml}, {@code entitymodelview.xml}) but NOT an
 * unrelated XML, and matching is case-insensitive on the bare filename.
 */
class OfbizDiscoveryNamePatternTest {

    @TempDir
    Path projectRoot;

    @Test
    void matchesTheEntitymodelFamilyCaseInsensitivelyButNotUnrelatedXml() {
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel-conv-a.xml", "a/entitymodel.xml")
                .writeResource("golden-entitymodel-conv-b.xml", "b/entitymodel_party.xml")
                .write("c/EntityModelView.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="OrderHeader"/>
                        </entitymodel>
                        """)
                .write("d/unrelated.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <other><entity entity-name="Ignored"/></other>
                        """)
                .extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind())).toList();

        // entitymodel.xml + entitymodel_party.xml (both Party) converge to PARTY; EntityModelView.xml
        // (case-insensitive match) mints ORDER_HEADER. unrelated.xml is not matched.
        assertThat(tables).extracting(Artifact::id).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=@missing;table=u:PARTY",
                "db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER");
    }
}
