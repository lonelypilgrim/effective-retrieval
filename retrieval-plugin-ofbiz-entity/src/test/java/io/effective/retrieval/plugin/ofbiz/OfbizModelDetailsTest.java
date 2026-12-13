package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArtifactIds;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — OfbizModel shape from discovery: lexicographically-sorted files, override-aware entityMap
 * (SalaryStep → SALARY_STEP_NEW), knownViews, entity/view lists, and a non-empty model flag.
 */
class OfbizModelDetailsTest {

    @TempDir
    Path projectRoot;

    @Test
    void discoveryBuildsTheSortedFilesAndOverrideAwareMap() {
        OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "z-late/entitymodel.xml")
                .writeResource("golden-entitymodel-conv-a.xml", "a-early/entitymodel.xml");

        OfbizModel model = OfbizEntityDiscovery.discover(projectRoot,
                OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR, p -> true);

        assertThat(model.isEmpty()).isFalse();
        // Files are lexicographically sorted (a-early before z-late).
        assertThat(model.files()).containsExactly(
                "a-early/entitymodel.xml", "z-late/entitymodel.xml");

        // Override-aware map: SalaryStep → SALARY_STEP_NEW (the explicit table-name).
        assertThat(ArtifactIds.databaseTable(model.entityMap().get("SalaryStep")))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:SALARY_STEP_NEW");
        // Derived map entry: OrderHeader → ORDER_HEADER.
        assertThat(ArtifactIds.databaseTable(model.entityMap().get("OrderHeader")))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER");

        assertThat(model.knownViews()).containsExactly("OrderHeaderAndItems");
        assertThat(model.views()).extracting(OfbizEntityModel::entityName)
                .containsExactly("OrderHeaderAndItems");
        // Party appears in both files but converges to a single map entry (no conflict — same physical).
        assertThat(model.entityMap()).containsKey("Party");
        assertThat(model.conflicts()).isEmpty();
    }

    @Test
    void multipleMalformedFilesEachRecordAParseFailureWithoutAborting() {
        OfbizFixture.at(projectRoot)
                .writeResource("golden-malformed-entitymodel.xml", "bad1/entitymodel.xml")
                .writeResource("golden-malformed-entitymodel.xml", "bad2/entitymodel.xml")
                .writeResource("golden-entitymodel-conv-a.xml", "ok/entitymodel.xml");

        OfbizModel model = OfbizEntityDiscovery.discover(projectRoot,
                OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR, p -> true);

        // The valid file still parses (Party present); both malformed files are recorded as failures.
        assertThat(model.entityMap()).containsKey("Party");
        assertThat(model.parseFailures()).extracting(OfbizModel.ParseFailure::sourcePath)
                .containsExactlyInAnyOrder("bad1/entitymodel.xml", "bad2/entitymodel.xml");
    }
}
