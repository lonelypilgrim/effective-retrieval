package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class LocOperatorPathContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void distributionJarRunsLocJsonReportFromOperatorPath() throws Exception {
        Path root = syntheticProjectRoot();

        ProcessResult result = invoke("loc", "--json", root.toString());

        assertThat(result.exitCode()).isZero();
        assertThat(JvmAdvisoryStderr.strip(result.stderr())).isEmpty();
        JsonNode report = JSON.readTree(result.stdout());
        assertThat(report.path("productionJavaLoc").intValue()).isEqualTo(3);
        assertThat(report.path("executableTestLoc").intValue()).isEqualTo(3);
        assertThat(report.path("ratio").decimalValue()).isEqualByComparingTo("1.000");
        assertThat(report.path("minimumRatio").decimalValue()).isEqualByComparingTo("2.000");
        assertThat(report.path("passes").booleanValue()).isFalse();
        assertThat(report.path("requiredTestLoc").intValue()).isEqualTo(6);
        assertThat(report.path("testLocGap").intValue()).isEqualTo(3);
        assertThat(report.path("modules").get(0).path("module").textValue()).isEqualTo("sample");
        assertThat(report.path("modules").get(0).path("productionJavaLoc").intValue()).isEqualTo(3);
        assertThat(report.path("modules").get(0).path("executableTestLoc").intValue()).isEqualTo(3);
    }

    @Test
    void distributionJarRunsLocHumanReportFromOperatorPath() throws Exception {
        Path root = syntheticProjectRoot();

        // 126: use --format plain for the human text rendering (default is now strict JSON)
        ProcessResult result = invoke("loc", root.toString(), "--format", "plain");

        assertThat(result.exitCode()).isZero();
        assertThat(JvmAdvisoryStderr.strip(result.stderr())).isEmpty();
        assertThat(result.stdout()).isEqualTo(
                "productionJavaLoc=3, executableTestLoc=3, ratio=1.000, minimumRatio=2.000, passes=false, "
                        + "requiredTestLoc=6, testLocGap=3" + System.lineSeparator()
                        + "module=sample, productionJavaLoc=3, executableTestLoc=3, ratio=1.000, testLocGap=3"
                        + System.lineSeparator());
    }

    @Test
    void distributionJarPreservesInvalidRootUsageFromOperatorPath() throws Exception {
        Path missingRoot = tempDir.resolve("missing-root");

        ProcessResult result = invoke("loc", missingRoot.toString());

        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.stdout()).isEmpty();
        assertThat(JvmAdvisoryStderr.strip(result.stderr()))
                .isEqualTo("Invalid project root: " + missingRoot + System.lineSeparator());
        assertThat(result.stderr()).doesNotContain("no main manifest", "ClassNotFoundException", "NoClassDefFoundError");
    }

    @Test
    void distributionJarMergesRuntimePluginServicesForOperatorPath() throws Exception {
        Path root = syntheticProjectRoot();

        // 126: use --format plain to get the text rendering with validationSummary
        ProcessResult result = invoke("index", root.toString(), "--format", "plain");

        assertThat(result.exitCode()).isZero();
        assertThat(result.stderr())
                .doesNotContain("no main manifest", "ClassNotFoundException", "NoClassDefFoundError",
                        "Command failed:");
        assertThat(result.stdout())
                .contains("validationSummary=", "activePlugins=[")
                .contains("java-source", "jpa-hibernate", "mybatis", "spring-beans", "sql-schema")
                .doesNotContain("activePlugins=[]");
    }


    private Path syntheticProjectRoot() throws IOException {
        Path root = tempDir.resolve("root");
        write(root.resolve("sample/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                </project>
                """);
        write(root.resolve("sample/src/main/java/example/App.java"), """
                package example;

                public class App {
                    void run() {
                        System.out.println("run");
                    }
                }
                """);
        write(root.resolve("sample/src/test/java/example/AppTest.java"), """
                package example;

                class AppTest {
                    void runs() {
                        new App().run();
                    }
                }
                """);
        return root;
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    private static ProcessResult invoke(String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home")).resolve("bin/java").toString());
        command.add("-XX:+PerfDisableSharedMem");
        command.add("-jar");
        command.add(distributionJar().toString());
        command.addAll(List.of(args));

        Process process = new ProcessBuilder(command)
                .directory(repoRoot().toFile())
                .start();
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        return new ProcessResult(process.waitFor(), stdout, stderr);
    }

    private static Path distributionJar() throws IOException {
        Path target = repoRoot().resolve("retrieval-distribution/target");
        try (var jars = Files.list(target)) {
            return jars.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.matches("retrieval-distribution-.+\\.jar")
                                && !name.endsWith("-sources.jar")
                                && !name.endsWith("-javadoc.jar");
                    })
                    .sorted()
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Distribution jar not found in " + target));
        }
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }

    private record ProcessResult(int exitCode, String stdout, String stderr) {
    }
}
