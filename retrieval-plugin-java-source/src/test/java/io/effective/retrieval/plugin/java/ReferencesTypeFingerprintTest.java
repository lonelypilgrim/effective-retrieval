package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 492 (research R6): the plugin's index-input fingerprint names the link's source granularity, so an index
 * built by 490 with the setting on (member sources, fingerprint {@code referencesType=on}) no longer matches and is
 * rebuilt. Off stays empty, so an index without the link keeps its exact hash.
 */
class ReferencesTypeFingerprintTest {

    private final JavaSourceRetrievalPlugin plugin = new JavaSourceRetrievalPlugin();

    private static ProjectProfile profile(Object setting) {
        Map<String, Object> javaSource = new LinkedHashMap<>();
        if (setting != null) {
            javaSource.put("referencesType", setting);
        }
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of("java-source", javaSource),
                List.of(), Map.of(), "gen");
    }

    @Test
    void onNamesTheTypeSourcesAndDiffersFromTheMemberSourceFingerprint() {
        assertThat(plugin.indexInputFingerprint(profile("on"))).isEqualTo("referencesType=on;sources=type");
        assertThat(plugin.indexInputFingerprint(profile(true))).isEqualTo("referencesType=on;sources=type");
    }

    @Test
    void offIsEmptyAndTheDefaultIsOn() {
        // Feature 492 flipped the default (T051): an absent key is on, so a pre-492 default index is rebuilt.
        assertThat(plugin.indexInputFingerprint(profile("off"))).isEmpty();
        assertThat(plugin.indexInputFingerprint(profile(null))).isEqualTo("referencesType=on;sources=type");
    }
}
