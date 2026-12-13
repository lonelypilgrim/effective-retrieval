package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T037, SC-008 on the fixture): with the switch off the feature is not there. The same project is
 * indexed with {@code referencesType: off} and with a plugin whose extractor list omits
 * {@link JavaTypeReferenceLinkExtractor} (the pre-490 extractor set), and the snapshot's artifacts and links, the
 * plugin's index fingerprint, and the {@code impact}, {@code traverse} and {@code query_graph} answers for five
 * fixed origins are identical (generation ids masked). Since feature 492 the default is on: no setting answers
 * exactly as {@code referencesType: on}. The index's profile hash still sees an
 * explicit {@code off} as an edited key, as it sees any edited key; only the fingerprint is the feature's own.
 */
class ReferencesTypeSettingOffIdentityTest {

    private static final String SRC = "src/main/java/";

    private static final List<String> ORIGINS = List.of("java.class:p.Target", "java.class:p.Other",
            "java.method:u.User#run(p.Target)", "java.field:u.User#target", "java.class:u.User");

    private static void write(Path root, String rel, String body) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body);
    }

    private static void seed(Path root, String profile) throws IOException {
        write(root, "pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>u</groupId>"
                + "<artifactId>off</artifactId><version>1</version></project>\n");
        if (profile != null) {
            write(root, "retrieval-profile.yml", profile);
        }
        write(root, SRC + "p/Target.java", """
                package p;

                public class Target {
                    public static final int MAX = 1;

                    public static Target of() {
                        return new Target();
                    }

                    public void ping() {
                    }
                }
                """);
        write(root, SRC + "p/Other.java", "package p;\n\npublic class Other {\n}\n");
        write(root, SRC + "u/User.java", """
                package u;

                import java.util.List;
                import p.Other;
                import p.Target;
                import static p.Target.MAX;

                public class User {
                    Target target;

                    List<Target> run(Target in) {
                        Target local = Target.of();
                        local.ping();
                        Object o = in;
                        if (o instanceof Target t) {
                            return List.of((Target) o, t);
                        }
                        return MAX > 0 ? List.of(new Target()) : List.of();
                    }
                }
                """);
    }

    private static List<RetrievalPlugin> plugins(boolean withTypeReferences) {
        if (withTypeReferences) {
            return List.of(new JavaSourceRetrievalPlugin());
        }
        return List.of(new JavaSourceRetrievalPlugin() {
            @Override
            public List<LinkExtractor> linkExtractors() {
                return super.linkExtractors().stream()
                        .filter(extractor -> !(extractor instanceof JavaTypeReferenceLinkExtractor)).toList();
            }
        });
    }

    private static String mask(Object value) {
        return String.valueOf(value).replaceAll("generation-[0-9a-f-]{8,}", "<generation>");
    }

    /** Everything one way of indexing produces, masked: snapshot contents, fingerprint and the walk answers. */
    private static List<String> observe(Path root, String profile, boolean withTypeReferences) throws IOException {
        seed(root, profile);
        List<RetrievalPlugin> plugins = plugins(withTypeReferences);
        IncrementalOracleHarness.index(root, plugins);
        IncrementalOracleHarness.IndexCapture capture = IncrementalOracleHarness.capture(root);

        List<String> out = new ArrayList<>();
        out.add(mask(capture.artifactsById()));
        out.add(mask(capture.linksByKey()));
        ProjectProfile loaded = new ProjectProfile("test", root, List.of(), List.of(),
                new ProjectProfileLoader().loadPluginSettings(root, new ArrayList<>()), List.of(), Map.of(), "gen");
        out.add("fingerprint=" + plugins.getFirst().indexInputFingerprint(loaded));

        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(root));
        RetrievalService service = new RetrievalService(null, search, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), root);
        for (String origin : ORIGINS) {
            out.add(mask(service.impact(new ImpactQuery(origin, RetrievalControls.defaults()
                    .withIncludeImportOnly(true), null)).impacted()));
            out.add(mask(service.traverse(new RetrievalService.TraverseQuery(origin, null, 2, 50, Set.of(),
                    RetrievalService.TraverseDirection.BOTH)).paths()));
            out.add(mask(service.queryGraph(new RetrievalService.GraphQueryRequest(origin, Set.of(),
                    RetrievalService.Direction.BOTH, 2, Map.of(), null, 50, 10_000)).nodes()));
        }
        return out;
    }

    @Test
    void offAndTheExtractorRemovedAreIndistinguishableAndAbsentIsOn(@TempDir Path absent, @TempDir Path off,
            @TempDir Path removed, @TempDir Path on) throws IOException {
        // The pre-490 extractor set, under the same explicit off (the default-on fingerprint cannot know the
        // extractor was removed, and the profile hash sees an edited key either way).
        String offProfile = "pluginSettings:\n  java-source:\n    referencesType: off\n";
        List<String> baseline = observe(removed, offProfile, false);

        assertThat(observe(off, offProfile, true)).isEqualTo(baseline);
        assertThat(baseline.get(2)).isEqualTo("fingerprint=");
        // Anti-vacuous: the same fixture with the switch on does produce the link, so equality above is the
        // switch's doing, not a fixture with nothing to find.
        List<String> switchedOn = observe(on, "pluginSettings:\n  java-source:\n    referencesType: on\n", true);
        assertThat(switchedOn.get(1)).contains("references_type");
        // Feature 492 (T051): the default is on, so no setting answers exactly as an explicit on.
        assertThat(observe(absent, null, true)).isEqualTo(switchedOn);
    }
}
