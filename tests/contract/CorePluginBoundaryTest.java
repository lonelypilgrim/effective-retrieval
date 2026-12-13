package contract;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CorePluginBoundaryTest {
    @Test
    void coreModulesDoNotDependOnPluginModules() throws Exception {
        for (String module : new String[]{"retrieval-core-api", "retrieval-core-runtime", "retrieval-index-lucene", "retrieval-graph-snapshot"}) {
            String pom = Files.readString(root().resolve(module).resolve("pom.xml"));
            assertThat(pom).doesNotContain("retrieval-plugin-");
        }
    }

    @Test
    void workflowRuntimeDoesNotImportConcretePluginPackages() throws Exception {
        Path workflowDir = root().resolve("retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/workflow");

        try (var files = Files.walk(workflowDir)) {
            assertThat(files.filter(Files::isRegularFile)
                    .map(path -> {
                        try {
                            return Files.readString(path);
                        } catch (Exception ex) {
                            throw new IllegalStateException(ex);
                        }
                    })
                    .toList())
                    .allSatisfy(source -> assertThat(source).doesNotContain("retrieval.plugin", "plugin.java", "plugin.spring"));
        }
    }

    @Test
    void javaSourcePluginDoesNotImportFrameworkSearchMcpOrBytecodeImplementations() throws Exception {
        Path javaPluginDir = root().resolve("retrieval-plugin-java-source/src/main/java");

        try (var files = Files.walk(javaPluginDir)) {
            assertThat(files.filter(Files::isRegularFile)
                    .map(path -> {
                        try {
                            return Files.readString(path);
                        } catch (Exception ex) {
                            throw new IllegalStateException(ex);
                        }
                    })
                    .toList())
                    .allSatisfy(source -> assertThat(source)
                            .doesNotContain("org.apache.lucene", "org.springframework", "jakarta.persistence",
                                    "javax.persistence", "lombok.", "org.objectweb.asm", "retrieval.mcp",
                                    "plugin.spring", "plugin.jpa"));
        }
    }

    @Test
    void pluginModulesDoNotImportLuceneSearchImplementationPackages() throws Exception {
        try (var modules = Files.list(root())) {
            List<Path> pluginSourceRoots = modules
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith("retrieval-plugin-"))
                    .map(path -> path.resolve("src/main/java"))
                    .filter(Files::isDirectory)
                    .toList();

            assertThat(pluginSourceRoots).isNotEmpty();
            for (Path sourceRoot : pluginSourceRoots) {
                try (var files = Files.walk(sourceRoot)) {
                    assertThat(files.filter(Files::isRegularFile)
                            .map(path -> {
                                try {
                                    return Files.readString(path);
                                } catch (Exception ex) {
                                    throw new IllegalStateException(ex);
                                }
                            })
                            .toList())
                            .allSatisfy(source -> assertThat(source).doesNotContain("org.apache.lucene"));
                }
            }
        }
    }

    private Path root() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }
}
