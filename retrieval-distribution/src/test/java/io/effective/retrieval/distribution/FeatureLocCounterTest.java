package io.effective.retrieval.distribution;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureLocCounterTest {
    @TempDir
    Path tempDir;

    @Test
    void distributionWrapperUsesCanonicalRuntimeLocRuleOnSyntheticFixture() throws Exception {
        // setup
        write(tempDir.resolve("sample/src/main/java/example/App.java"), """
                package example;

                public class App {
                    void run() {
                        System.out.println("run");
                    }
                }
                """);
        write(tempDir.resolve("sample/src/test/java/example/AppTest.java"), """
                package example;

                class AppTest {
                    void runs() {
                        new App().run();
                    }
                }
                """);

        // action
        FeatureLocCounter.LocCount count = new FeatureLocCounter().count(tempDir);

        // verification
        assertThat(count.productionJavaLoc()).isEqualTo(3);
        assertThat(count.executableTestLoc()).isEqualTo(3);
        assertThat(count.ratio()).isEqualTo(1.0);
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
