package io.effective.retrieval.core.runtime.quality;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureLocCounterEdgeTest {
    @TempDir
    Path tempDir;

    @Test
    void returnsEmptyReportForMissingRoot() {
        // setup
        Path missingRoot = tempDir.resolve("missing");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(missingRoot);

        // verification
        assertThat(report.productionJavaLoc()).isZero();
        assertThat(report.executableTestLoc()).isZero();
        assertThat(report.ratio()).isInfinite();
        assertThat(report.modules()).isEmpty();
    }

    @Test
    void groupsRootLevelJavaFilesIntoDotModule() throws Exception {
        // setup
        write(tempDir.resolve("Main.java"), """
                class Main {
                    void run() {
                        System.out.println("root");
                    }
                }
                """);
        write(tempDir.resolve("tests/MainTest.java"), """
                class MainTest {
                    void runs() {
                        new Main().run();
                    }
                }
                """);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(report.modules()).extracting(
                FeatureLocCounter.ModuleLocCount::module,
                FeatureLocCounter.ModuleLocCount::productionJavaLoc,
                FeatureLocCounter.ModuleLocCount::executableTestLoc)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(".", 3, 0),
                        org.assertj.core.groups.Tuple.tuple("tests", 0, 3));
    }

    @Test
    void excludesHiddenDirectoryAtAnyDepth() throws Exception {
        // setup
        write(tempDir.resolve("module/src/main/java/example/Visible.java"), """
                class Visible {
                    void counted() {
                        System.out.println("visible");
                    }
                }
                """);
        write(tempDir.resolve("module/.cache/src/main/java/example/Hidden.java"), """
                class Hidden {
                    void ignored() {
                        System.out.println("hidden");
                    }
                }
                """);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.modules()).singleElement()
                .extracting(FeatureLocCounter.ModuleLocCount::module)
                .isEqualTo("module");
    }

    @Test
    void doesNotExcludeFilesBecauseRootHasHiddenAncestor() throws Exception {
        // setup
        Path hiddenRoot = tempDir.resolve(".worktrees").resolve("feature");
        write(hiddenRoot.resolve("module/src/main/java/example/Visible.java"), """
                class Visible {
                    void counted() {
                        System.out.println("visible");
                    }
                }
                """);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(hiddenRoot);

        // verification
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.modules()).singleElement()
                .extracting(FeatureLocCounter.ModuleLocCount::module)
                .isEqualTo("module");
    }

    @Test
    void usesNestedMavenModulePathForModuleRows() throws Exception {
        // setup
        write(tempDir.resolve("samples/one/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                </project>
                """);
        write(tempDir.resolve("samples/one/src/main/java/example/One.java"), """
                class One {
                    void counted() {
                        System.out.println("one");
                    }
                }
                """);
        write(tempDir.resolve("samples/two/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                </project>
                """);
        write(tempDir.resolve("samples/two/src/test/java/example/TwoTest.java"), """
                class TwoTest {
                    void counted() {
                        assert true;
                    }
                }
                """);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(report.modules()).extracting(
                FeatureLocCounter.ModuleLocCount::module,
                FeatureLocCounter.ModuleLocCount::productionJavaLoc,
                FeatureLocCounter.ModuleLocCount::executableTestLoc)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("samples/one", 3, 0),
                        org.assertj.core.groups.Tuple.tuple("samples/two", 0, 3));
    }

    @Test
    void treatsSlashTestsPathAsExecutableTestSourceOutsideMavenLayout() throws Exception {
        // setup
        write(tempDir.resolve("module/src/main/java/example/Service.java"), """
                class Service {
                    int value() {
                        return 1;
                    }
                }
                """);
        write(tempDir.resolve("module/tests/example/ServiceSpec.java"), """
                class ServiceSpec {
                    void readsValue() {
                        int value = new Service().value();
                        assert value == 1;
                    }
                }
                """);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isEqualTo(4);
        assertThat(report.testLocGap(2.0)).isEqualTo(2);
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
