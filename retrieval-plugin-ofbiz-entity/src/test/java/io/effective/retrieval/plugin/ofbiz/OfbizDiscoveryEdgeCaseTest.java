package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 edge cases — discovery gating: pattern non-match, root-element sniff rejection, /target/
 * exclusion, the accept predicate, and the configurable filePatterns override.
 */
class OfbizDiscoveryEdgeCaseTest {

    @TempDir
    Path projectRoot;

    @Test
    void fileNotMatchingThePatternIsNotDiscovered() {
        // "model.xml" does not match the default entitymodel*.xml pattern.
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/model.xml")
                .extractionContext();
        List<Artifact> tables = tables(context);
        assertThat(tables).isEmpty();
    }

    @Test
    void patternMatchButWrongRootElementIsNotDiscovered() {
        // Matches entitymodel*.xml by name, but the root element is not <entitymodel> → sniff rejects.
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel-extra.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <not-entitymodel>
                            <entity entity-name="Party"/>
                        </not-entitymodel>
                        """)
                .extractionContext();
        assertThat(tables(context)).isEmpty();
    }

    @Test
    void entitymodelUnderTargetIsExcluded() {
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel-conv-a.xml", "target/classes/entitymodel.xml")
                .extractionContext();
        assertThat(tables(context)).isEmpty();
    }

    @Test
    void acceptPredicateRejectionExcludesTheFile() {
        OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel-conv-a.xml", "excluded/entitymodel.xml");
        // The accept predicate (wired from context::accepts at runtime) rejects the path → not discovered.
        OfbizModel model = OfbizEntityDiscovery.discover(projectRoot,
                OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR,
                relative -> !relative.startsWith("excluded/"));
        assertThat(model.isEmpty()).isTrue();
    }

    @Test
    void customFilePatternOverrideChangesDiscovery() {
        // Override the pattern to "entities*.xml"; a default-named file no longer matches, but the
        // overridden name does.
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel-conv-a.xml", "def/entities-custom.xml");
        ProjectProfile profile = fixture.profileWithSettings(
                Map.of("ofbiz-entity", Map.of("filePatterns", List.of("entities*.xml"))));
        ExtractionContext context = fixture.extractionContext(profile);

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind())).toList();
        assertThat(tables).extracting(Artifact::id)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
    }

    private List<Artifact> tables(ExtractionContext context) {
        return new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind())).toList();
    }
}
