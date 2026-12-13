package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.version.SupportLevel;
import io.effective.retrieval.core.runtime.index.FrameworkSupportLoader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 122 T036 [US1]: frameworkSupport descriptor validation (FR-013/014).
 *
 * <p>The REAL plugin {@code retrieval-plugin.yml} {@code frameworkSupport} block loads to bands
 * {@code jpa-jakarta}(CURRENT)/{@code jpa-javax}(MAINTENANCE) with ranges + dialect ids. A
 * deliberately invalid range + duplicate band id fixture is rejected per-band (the rest survives).
 */
class JpaFrameworkSupportYamlTest {

    private final FrameworkSupportLoader loader = new FrameworkSupportLoader();

    @Test
    void realPluginYamlLoadsJakartaAndJavaxBands() throws IOException {
        String yaml = readResource("/META-INF/retrieval-plugin.yml");
        List<Diagnostic> diagnostics = new ArrayList<>();

        FrameworkSupportLoader.FrameworkSupport support = loader.load(yaml, "jpa-hibernate", diagnostics::add);

        assertThat(diagnostics).isEmpty();
        assertThat(support.frameworks()).singleElement().satisfies(framework -> {
            assertThat(framework.frameworkId()).isEqualTo("jakarta-persistence");
            assertThat(framework.axis()).isEqualTo("persistence-api");
            assertThat(framework.bands()).extracting(FrameworkSupportLoader.BandDescriptor::id)
                    .containsExactly("jpa-jakarta", "jpa-javax");
            FrameworkSupportLoader.BandDescriptor jakarta = framework.bands().getFirst();
            assertThat(jakarta.supportLevel()).isEqualTo(SupportLevel.CURRENT);
            assertThat(jakarta.dialectId()).isEqualTo("jakarta-persistence-3");
            FrameworkSupportLoader.BandDescriptor javax = framework.bands().get(1);
            assertThat(javax.supportLevel()).isEqualTo(SupportLevel.MAINTENANCE);
            assertThat(javax.dialectId()).isEqualTo("javax-persistence-2");
        });
    }

    @Test
    void invalidRangeAndDuplicateBandIdAreRejectedPerBand() {
        String yaml = """
                frameworkSupport:
                  - frameworkId: jakarta-persistence
                    axis: persistence-api
                    bands:
                      - id: jpa-jakarta
                        range: "[jakarta.persistence,)"
                        supportLevel: CURRENT
                        dialectId: jakarta-persistence-3
                      - id: jpa-broken
                        range: "not-a-range"
                        supportLevel: CURRENT
                      - id: jpa-jakarta
                        range: "[jakarta.persistence,)"
                        supportLevel: CURRENT
                """;
        List<Diagnostic> diagnostics = new ArrayList<>();

        FrameworkSupportLoader.FrameworkSupport support = loader.load(yaml, "jpa-hibernate", diagnostics::add);

        // The valid band survives; the invalid-range band and the duplicate are both dropped.
        assertThat(support.frameworks().getFirst().bands())
                .extracting(FrameworkSupportLoader.BandDescriptor::id)
                .containsExactly("jpa-jakarta");
        assertThat(diagnostics).extracting(Diagnostic::code)
                .containsOnly("jpa-hibernate.framework_support_invalid");
        assertThat(diagnostics).hasSize(2);
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = JpaFrameworkSupportYamlTest.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("resource not found: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
