package io.effective.retrieval.core.runtime.quality;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureLocCounterTest {
    @TempDir
    Path tempDir;

    @Test
    void countsExecutableProductionAndTestLocByModuleWithCanonicalFilters() throws Exception {
        // setup
        writeSyntheticProject(tempDir);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(report.productionJavaLoc()).isEqualTo(7);
        assertThat(report.executableTestLoc()).isEqualTo(8);
        assertThat(report.ratio()).isCloseTo(1.142857, org.assertj.core.data.Offset.offset(0.000001));
        assertThat(report.requiredTestLoc(2.0)).isEqualTo(14);
        assertThat(report.testLocGap(2.0)).isEqualTo(6);
        assertThat(report.passes(2.0)).isFalse();
        assertThat(report.modules()).extracting(
                FeatureLocCounter.ModuleLocCount::module,
                FeatureLocCounter.ModuleLocCount::productionJavaLoc,
                FeatureLocCounter.ModuleLocCount::executableTestLoc)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("module-a", 4, 4),
                        org.assertj.core.groups.Tuple.tuple("module-b", 3, 4));
    }

    @Test
    void moduleMeetsMinimumComparesRatioNumericallyAgainstThreshold() {
        // setup + action + verification: ratio 1.000 < 2.0, ratio 3.000 >= 2.0, Infinity >= 2.0
        assertThat(new FeatureLocCounter.ModuleLocCount("m", 4, 4).meetsMinimum(2.0)).isFalse();
        assertThat(new FeatureLocCounter.ModuleLocCount("m", 1, 3).meetsMinimum(2.0)).isTrue();
        assertThat(new FeatureLocCounter.ModuleLocCount("m", 0, 5).meetsMinimum(2.0)).isTrue();
    }

    @Test
    void ignoresGeneratedBuildDocumentationAndPackageInfoJavaFiles() throws Exception {
        // setup
        writeSyntheticProject(tempDir);
        write(tempDir.resolve("module-a/target/generated-sources/Excluded.java"), """
                class Excluded {
                    void ignored() {
                        throw new IllegalStateException();
                    }
                }
                """);
        write(tempDir.resolve("module-a/build/classes/ExcludedBuild.java"), """
                class ExcludedBuild {
                    void ignored() {
                        throw new IllegalStateException();
                    }
                }
                """);
        write(tempDir.resolve("module-b/docs/Example.java"), """
                class DocumentationExample {
                    void ignored() {
                        throw new IllegalStateException();
                    }
                }
                """);
        write(tempDir.resolve("module-b/src/main/java/example/package-info.java"), """
                package example;
                """);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(report.productionJavaLoc()).isEqualTo(7);
        assertThat(report.executableTestLoc()).isEqualTo(8);
        assertThat(report.modules()).hasSize(2);
    }

    @Test
    void ignoresHiddenWorkspaceMetadataDirectories() throws Exception {
        // setup
        writeSyntheticProject(tempDir);
        write(tempDir.resolve(".agent/worktrees/copy/src/main/java/example/Copied.java"), """
                package example;

                class Copied {
                    void ignored() {
                        throw new IllegalStateException();
                    }
                }
                """);

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(report.productionJavaLoc()).isEqualTo(7);
        assertThat(report.executableTestLoc()).isEqualTo(8);
        assertThat(report.modules()).extracting(FeatureLocCounter.ModuleLocCount::module)
                .containsExactly("module-a", "module-b");
    }

    static void writeSyntheticProject(Path root) throws Exception {
        write(root.resolve("module-a/src/main/java/example/App.java"), """
                package example;

                import java.util.List;

                // ignored comment
                @Deprecated
                public class App {
                    public void run() {
                        if (true) {
                            call();
                        }
                    }
                }
                """);
        write(root.resolve("module-a/src/test/java/example/AppTest.java"), """
                package example;

                import org.junit.jupiter.api.Test;

                class AppTest {
                    @Test
                    void runs() {
                        new App().run();
                        assert true;
                    }
                }
                """);
        write(root.resolve("module-b/src/main/java/example/B.java"), """
                package example;

                public class B {
                    int value() {
                        return 1;
                    }
                }
                """);
        write(root.resolve("module-b/tests/example/BSpec.java"), """
                package example;

                class BSpec {
                    void value() {
                        int value = new B().value();
                        assert value == 1;
                    }
                }
                """);
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
