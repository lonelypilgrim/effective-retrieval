package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GenerationFreshnessTest {
    @Test
    void coversNoIndexCurrentRebuildingAndFailedStates() {
        RetrievalService service = new RetrievalService();

        assertThat(service.status().freshness()).isEqualTo("NOT_INDEXED");
        service.indexProject(Path.of("samples/sample-enterprise-app"));
        assertThat(service.status().freshness()).isEqualTo("CURRENT");
        assertThat(service.withFreshness("REBUILDING").status().freshness()).isEqualTo("REBUILDING");
        assertThat(service.withFreshness("FAILED").status().freshness()).isEqualTo("FAILED");
    }

    @Test
    void fingerprintsAreDeterministicAndChangeWithProfileHash() {
        GenerationFreshnessService service = new GenerationFreshnessService();

        assertThat(service.fingerprint("profile-a", List.of("b:1:1", "a:1:1")))
                .isEqualTo(service.fingerprint("profile-a", List.of("a:1:1", "b:1:1")));
        assertThat(service.fingerprint("profile-a", List.of("a:1:1")))
                .isNotEqualTo(service.fingerprint("profile-b", List.of("a:1:1")));
    }
}
