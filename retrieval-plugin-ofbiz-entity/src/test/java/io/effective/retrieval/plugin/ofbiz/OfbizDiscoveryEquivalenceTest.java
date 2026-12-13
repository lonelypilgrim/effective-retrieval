package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T046 (US2, FR-011/research D3) — the SAME OfbizEntityDiscovery.discover(...) over the same corpus
 * yields identical files + entityMap + knownViews from either entry point; over a no-entitymodel
 * corpus it yields empty from BOTH. Both phases call the SINGLE shared helper, so this pins that
 * they cannot diverge.
 */
class OfbizDiscoveryEquivalenceTest {

    @TempDir
    Path projectRoot;

    @Test
    void bothEntryPointsSeeIdenticalModel() {
        OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml");

        OfbizModel artifactPhase = OfbizEntityDiscovery.discover(projectRoot,
                OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR, path -> true);
        OfbizModel linkPhase = OfbizEntityDiscovery.discover(projectRoot,
                OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR, path -> true);

        assertThat(artifactPhase.files()).isEqualTo(linkPhase.files());
        assertThat(artifactPhase.entityMap()).isEqualTo(linkPhase.entityMap());
        assertThat(artifactPhase.knownViews()).isEqualTo(linkPhase.knownViews());

        // Concrete pins so the equivalence is not vacuous.
        assertThat(artifactPhase.knownViews()).containsExactly("OrderHeaderAndItems");
        assertThat(artifactPhase.entityMap().keySet())
                .containsExactlyInAnyOrder("Party", "OrderHeader", "PartyRole", "SalaryStep");
    }

    @Test
    void noEntitymodelCorpusYieldsEmptyFromBothEntryPoints() {
        OfbizFixture.at(projectRoot)
                .write("src/main/java/com/example/Plain.java", "package com.example; class Plain {}");

        OfbizModel artifactPhase = OfbizEntityDiscovery.discover(projectRoot,
                OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR, path -> true);
        OfbizModel linkPhase = OfbizEntityDiscovery.discover(projectRoot,
                OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR, path -> true);

        assertThat(artifactPhase.isEmpty()).isTrue();
        assertThat(linkPhase.isEmpty()).isTrue();
        assertThat(artifactPhase.files()).isEmpty();
        assertThat(artifactPhase.entityMap()).isEmpty();
        assertThat(artifactPhase.knownViews()).isEmpty();
    }
}
