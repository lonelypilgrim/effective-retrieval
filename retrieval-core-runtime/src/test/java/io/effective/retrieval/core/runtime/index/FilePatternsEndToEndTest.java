package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 100 TQ-007 / SC-001 — end-to-end indexing fixture test:
 *
 * <p>A project with only {@code actions.xml} (Struts-like) + a non-conventional spring-security filename
 * yields ZERO artifacts with no {@code filePatterns}, and expected artifacts after configuring
 * {@code filePatterns}. Also verifies re-index determinism (TQ-008).
 *
 * <p>Uses mock plugins that model real plugin behavior: each uses {@link FilePatternSelector} to select files
 * by name (case-insensitively, D-1) and reads filePatterns from {@code pluginSettings.<id>.filePatterns}.
 * The coordinator loads {@code retrieval-profile.yml} from the project root and threads the profile
 * into each plugin's ExtractionContext.
 */
class FilePatternsEndToEndTest {

    @TempDir
    Path tempDir;

    private static final String STRUTS_KIND = "struts-like.action";
    private static final String SECURITY_KIND = "security-like.rule";
    private static final String STRUTS_PLUGIN_ID = "struts-like";
    private static final String SECURITY_PLUGIN_ID = "security-like";

    private static final List<String> STRUTS_DEFAULT_PATTERNS = List.of("struts.xml", "struts-*.xml");
    private static final List<String> SECURITY_DEFAULT_PATTERNS = List.of("applicationContext-security*.xml");

    private static final String STRUTS_XML_CONTENT = """
            <?xml version="1.0"?>
            <struts-config>
              <action-mappings>
                <action path="/login" type="com.example.LoginAction"/>
              </action-mappings>
            </struts-config>
            """;

    private static final String SECURITY_XML_CONTENT = """
            <?xml version="1.0"?>
            <beans>
              <security:intercept-url pattern="/admin/**" access="ROLE_ADMIN"/>
            </beans>
            """;

    /** Mock plugin whose extractor walks the project and produces one artifact per matching file. */
    private RetrievalPlugin strutsLikePlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(STRUTS_PLUGIN_ID, "0.1.0", List.of(), List.of(),
                        List.of(STRUTS_KIND), List.of(),
                        List.of(STRUTS_PLUGIN_ID + ".malformed_settings"),
                        List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> {
                    FilePatternSelector selector = resolveSelector(
                            STRUTS_PLUGIN_ID, STRUTS_DEFAULT_PATTERNS, context);
                    return extractMatchingFiles(projectRoot, context, selector, STRUTS_KIND, STRUTS_PLUGIN_ID);
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private RetrievalPlugin securityLikePlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(SECURITY_PLUGIN_ID, "0.1.0", List.of(), List.of(),
                        List.of(SECURITY_KIND), List.of(),
                        List.of(SECURITY_PLUGIN_ID + ".malformed_settings"),
                        List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> {
                    FilePatternSelector selector = resolveSelector(
                            SECURITY_PLUGIN_ID, SECURITY_DEFAULT_PATTERNS, context);
                    return extractMatchingFiles(projectRoot, context, selector, SECURITY_KIND, SECURITY_PLUGIN_ID);
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static FilePatternSelector resolveSelector(
            String pluginId, List<String> defaults, ExtractionContext context) {
        FilePatternSelector defaultSelector = FilePatternSelector.defaultOf(defaults);
        if (context.projectProfile() == null) return defaultSelector;
        Map<String, Object> settings = context.projectProfile().pluginSettings();
        if (settings == null) return defaultSelector;
        Object pluginSettings = settings.get(pluginId);
        if (!(pluginSettings instanceof Map<?, ?> m)) return defaultSelector;
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return defaultSelector;
        List<String> patterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (patterns.isEmpty()) return defaultSelector;
        FilePatternSelector override = FilePatternSelector.of(pluginId, patterns, context::emit);
        return override != null ? override : defaultSelector;
    }

    private static List<Artifact> extractMatchingFiles(
            Path projectRoot, ExtractionContext context,
            FilePatternSelector selector, String kind, String pluginId) {
        List<Artifact> artifacts = new ArrayList<>();
        try (var stream = Files.walk(projectRoot)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> selector.matches(p.getFileName().toString()))
                    .filter(p -> context.accepts(projectRoot, p))
                    .forEach(p -> {
                        String rel = projectRoot.relativize(p).toString().replace('\\', '/');
                        Evidence evidence = new Evidence(pluginId, rel, 1, 1, "",
                                kind + " artifact", Confidence.EXACT);
                        artifacts.add(new Artifact(
                                kind + ":" + rel,
                                kind, "root", p.getFileName().toString(), rel,
                                kind + " in " + rel,
                                rel, rel, Map.of(), pluginId, "artifacts-1",
                                List.of(evidence)));
                    });
        } catch (IOException ex) {
            // walk failure — no artifacts
        }
        return artifacts;
    }

    private IndexingCoordinator coordinator() {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(strutsLikePlugin(), securityLikePlugin()));
    }

    // SC-001: non-conventional names yield ZERO artifacts with no filePatterns

    @Test
    void noFilePatterns_nonConventionalStrutsNameYieldsZeroArtifacts() throws IOException {
        Path file = tempDir.resolve("src/main/webapp/WEB-INF/actions.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, STRUTS_XML_CONTENT);

        IndexingManifest manifest = coordinator().index(tempDir);

        assertThat(manifest.kindCounts().getOrDefault(STRUTS_KIND, 0)).isZero();
    }

    @Test
    void noFilePatterns_nonConventionalSecurityNameYieldsZeroArtifacts() throws IOException {
        Path file = tempDir.resolve("src/main/resources/security-context.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, SECURITY_XML_CONTENT);

        IndexingManifest manifest = coordinator().index(tempDir);

        assertThat(manifest.kindCounts().getOrDefault(SECURITY_KIND, 0)).isZero();
    }

    // SC-001: expected artifacts after configuring filePatterns

    @Test
    void withFilePatterns_nonConventionalStrutsNameProducesArtifacts() throws IOException {
        Path file = tempDir.resolve("src/main/webapp/WEB-INF/actions.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, STRUTS_XML_CONTENT);
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  struts-like:
                    filePatterns:
                      - actions*.xml
                """);

        IndexingManifest manifest = coordinator().index(tempDir);

        assertThat(manifest.kindCounts().getOrDefault(STRUTS_KIND, 0)).isGreaterThan(0);
    }

    @Test
    void withFilePatterns_nonConventionalSecurityNameProducesArtifacts() throws IOException {
        Path file = tempDir.resolve("src/main/resources/security-context.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, SECURITY_XML_CONTENT);
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  security-like:
                    filePatterns:
                      - security-context*.xml
                """);

        IndexingManifest manifest = coordinator().index(tempDir);

        assertThat(manifest.kindCounts().getOrDefault(SECURITY_KIND, 0)).isGreaterThan(0);
    }

    // TQ-008: re-index determinism — same profile yields same artifact counts

    @Test
    void reindexDeterminism_sameProfileYieldsSameArtifactCount() throws IOException {
        Path strutsFile = tempDir.resolve("src/main/webapp/WEB-INF/actions.xml");
        Files.createDirectories(strutsFile.getParent());
        Files.writeString(strutsFile, STRUTS_XML_CONTENT);
        Path secFile = tempDir.resolve("src/main/resources/security-context.xml");
        Files.createDirectories(secFile.getParent());
        Files.writeString(secFile, SECURITY_XML_CONTENT);
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  struts-like:
                    filePatterns:
                      - actions*.xml
                  security-like:
                    filePatterns:
                      - security-context*.xml
                """);

        IndexingCoordinator coordinator = coordinator();
        IndexingManifest first = coordinator.index(tempDir);
        IndexingManifest second = coordinator.index(tempDir);

        assertThat(first.artifactCount()).isEqualTo(second.artifactCount());
        assertThat(first.kindCounts()).isEqualTo(second.kindCounts());
    }

    // Default parity: conventional names still produce artifacts without any filePatterns config

    @Test
    void defaultParity_conventionalStrutsNameProducesArtifactsWithoutConfig() throws IOException {
        Path file = tempDir.resolve("src/main/webapp/WEB-INF/struts.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, STRUTS_XML_CONTENT);

        IndexingManifest manifest = coordinator().index(tempDir);

        assertThat(manifest.kindCounts().getOrDefault(STRUTS_KIND, 0)).isGreaterThan(0);
    }
}
