package io.effective.retrieval.tests.incremental;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T031, FR-011, SC-005): one tree, a sequence of single-file edits across two Maven modules, each
 * re-indexed incrementally on the same workspace. After every step the sha of ALL links (every type, so a
 * {@code references_type} change cannot hide behind a {@code calls} one or vice versa) equals the sha of a fresh
 * full index of the same tree, and the {@code references_type} subset moved, so no step is a no-op.
 *
 * <p>Feature 492 (T025): the links are type-level, so a step that adds a member naming an already-named type moves
 * only the link's {@code count} and {@code members}; the sha covers the link fields, so that step is not a no-op.
 */
class ReferencesTypeRelinkOracleTest {

    private static final String CORE = "core/src/main/java/";
    private static final String APP = "app/src/main/java/";

    private static List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin());
    }

    private static void write(Path root, String rel, String body) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body);
    }

    private static String module(String artifactId) {
        return "<project><modelVersion>4.0.0</modelVersion><parent><groupId>m</groupId><artifactId>root</artifactId>"
                + "<version>1</version></parent><artifactId>" + artifactId + "</artifactId></project>\n";
    }

    private static void seed(Path root) throws IOException {
        write(root, "pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>m</groupId><artifactId>root"
                + "</artifactId><version>1</version><packaging>pom</packaging><modules><module>core</module>"
                + "<module>app</module></modules></project>\n");
        write(root, "core/pom.xml", module("core"));
        write(root, "app/pom.xml", module("app"));
        write(root, "retrieval-profile.yml", "pluginSettings:\n  java-source:\n    referencesType: on\n");
        write(root, CORE + "p/Model.java", "package p;\n\npublic class Model {\n}\n");
        write(root, CORE + "p/Base.java", "package p;\n\npublic class Base {\n}\n");
        write(root, CORE + "p/Level.java", "package p;\n\npublic enum Level {\n    LOW\n}\n");
        write(root, APP + "u/Service.java", """
                package u;

                import p.Model;
                import static p.Level.*;

                public class Service extends p.Base {
                    Model model;

                    Object level() {
                        return HIGH;
                    }
                }
                """);
        write(root, APP + "u/Report.java", "package u;\n\npublic class Report {\n}\n");
    }

    /** Sorted link views, one per line, hashed; generation ids are not part of a {@code LinkView}. */
    private static String sha(IndexCapture capture, boolean referencesTypeOnly) throws Exception {
        StringBuilder text = new StringBuilder();
        capture.linksByKey().values().stream()
                .filter(link -> !referencesTypeOnly || link.type().equals("references_type"))
                .map(Object::toString).sorted().forEach(line -> text.append(line).append('\n'));
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private record Step(String name, String file, String body) {
    }

    @Test
    void everyStepOfAnEditSequenceEqualsAFullIndex(@TempDir Path work) throws Exception {
        Path tree = Files.createDirectories(work.resolve("inc"));
        seed(tree);
        IncrementalOracleHarness.index(tree, plugins());
        String previous = sha(IncrementalOracleHarness.capture(tree), true);

        List<Step> steps = List.of(
                new Step("a member type Model added to the supertype in the other module", CORE + "p/Base.java",
                        "package p;\n\npublic class Base {\n    public static class Model {\n    }\n}\n"),
                new Step("an enum constant read through the static on-demand import", CORE + "p/Level.java",
                        "package p;\n\npublic enum Level {\n    LOW, HIGH\n}\n"),
                new Step("a new use of a core type in an unchanged sibling's module", APP + "u/Report.java",
                        "package u;\n\npublic class Report {\n    p.Level level(p.Model model) {\n"
                                + "        return null;\n    }\n}\n"),
                // Feature 492 (T025): the same sites, one more member: only count and members move.
                new Step("a second member of the sibling names the same core type", APP + "u/Report.java",
                        "package u;\n\npublic class Report {\n    p.Level level(p.Model model) {\n"
                                + "        return null;\n    }\n\n    void keep(p.Model other) {\n    }\n}\n"),
                new Step("the member type removed again", CORE + "p/Base.java",
                        "package p;\n\npublic class Base {\n}\n"));
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            write(tree, step.file(), step.body());
            IndexingManifest reindex = IncrementalOracleHarness.index(tree, plugins());
            assertThat(IncrementalOracleHarness.runType(reindex)).as("step %d (%s) is incremental", i, step.name())
                    .isEqualTo(RunType.INCREMENTAL_REINDEX);
            IndexCapture incremental = IncrementalOracleHarness.capture(tree);

            Path fresh = Files.createDirectories(work.resolve("full-" + i));
            IncrementalOracleHarness.copyTreeExcludingWorkspace(tree, fresh);
            IncrementalOracleHarness.index(fresh, plugins());
            IndexCapture full = IncrementalOracleHarness.capture(fresh);

            assertThat(sha(incremental, false)).as("step %d (%s): sha of all links, incremental vs full", i,
                    step.name()).isEqualTo(sha(full, false));
            String current = sha(incremental, true);
            assertThat(current).as("step %d (%s) moved the references_type links", i, step.name())
                    .isNotEqualTo(previous);
            previous = current;
        }
    }
}
