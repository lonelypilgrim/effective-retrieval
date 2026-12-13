package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T010 (US1, FR-002/004/G1/G8) — the shared reactor reader resolves each pom's own GA (incl. the F1 child
 * omitting {@code <groupId>}+{@code <version>}), packaging (default {@code jar}), parentGa, raw
 * {@code /project/dependencies/dependency} deps (NEVER a nested {@code <exclusion>} or a
 * {@code <dependencyManagement>}/{@code <profiles>}/{@code <build>} dep), declared
 * {@code /project/modules/module}, slash-normalized modulePath (root = {@code "root"} sentinel, G5), and the
 * G8 inherited/{@code ${...}} version honesty.
 */
class MavenReactorReaderTest {

    private final MavenReactorReader reader = new MavenReactorReader();

    @Test
    void resolvesEachPomOwnGaPackagingParentAndModulePath(@TempDir Path root) throws IOException {
        writePom(root, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>api</module>
                    <module>web</module>
                  </modules>
                </project>""");
        writeModule(root, "api", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example-api</artifactId>
                  <version>1.0</version>
                </project>""");
        // F1: web OMITS its own groupId + version, inheriting both from <parent>.
        writeModule(root, "web", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <parent>
                    <groupId>org.example</groupId>
                    <artifactId>example</artifactId>
                    <version>1.0</version>
                  </parent>
                  <artifactId>example-web</artifactId>
                  <dependencies>
                    <dependency>
                      <groupId>org.example</groupId>
                      <artifactId>example-api</artifactId>
                      <scope>compile</scope>
                    </dependency>
                  </dependencies>
                </project>""");

        ReactorModel model = reader.read(root);
        Map<String, MavenReactorReader.ParsedPom> byPath = model.poms().stream()
                .collect(Collectors.toMap(MavenReactorReader.ParsedPom::modulePath, p -> p));

        assertThat(byPath.keySet()).containsExactlyInAnyOrder("root", "api", "web");

        MavenReactorReader.ParsedPom rootPom = byPath.get("root");
        assertThat(rootPom.groupId()).isEqualTo("org.example");
        assertThat(rootPom.artifactId()).isEqualTo("example");
        assertThat(rootPom.version()).isEqualTo("1.0");
        assertThat(rootPom.packaging()).isEqualTo("pom");
        assertThat(rootPom.parentGa()).isNull();
        assertThat(rootPom.reactorRoot()).isTrue();
        assertThat(rootPom.declaredModules()).containsExactly("api", "web");

        MavenReactorReader.ParsedPom api = byPath.get("api");
        assertThat(api.groupId()).isEqualTo("org.example");
        assertThat(api.artifactId()).isEqualTo("example-api");
        assertThat(api.packaging()).isEqualTo("jar"); // default when <packaging> absent
        assertThat(api.reactorRoot()).isFalse();
        assertThat(api.dependencies()).isEmpty();

        // F1: web's own GA resolved from <parent> (groupId+version inherited), NEVER null.
        MavenReactorReader.ParsedPom web = byPath.get("web");
        assertThat(web.groupId()).isEqualTo("org.example");
        assertThat(web.artifactId()).isEqualTo("example-web");
        assertThat(web.version()).isEqualTo("1.0"); // inherited from <parent>
        assertThat(web.versionLiteral()).isFalse(); // inherited → not a literal
        assertThat(web.parentGa()).isEqualTo("org.example:example");
        assertThat(web.dependencies()).hasSize(1);
        MavenReactorReader.ParsedDependency dep = web.dependencies().get(0);
        assertThat(dep.groupId()).isEqualTo("org.example");
        assertThat(dep.artifactId()).isEqualTo("example-api");
        assertThat(dep.scope()).isEqualTo("compile");
    }

    @Test
    void literalOwnVersionIsMarkedLiteral(@TempDir Path root) throws IOException {
        writePom(root, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                </project>""");
        ReactorModel model = reader.read(root);
        assertThat(model.poms().get(0).versionLiteral()).isTrue();
    }

    @Test
    void propertyVersionIsStoredRawAndNotLiteral(@TempDir Path root) throws IOException {
        writePom(root, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>${revision}</version>
                </project>""");
        ReactorModel model = reader.read(root);
        MavenReactorReader.ParsedPom pom = model.poms().get(0);
        assertThat(pom.version()).isEqualTo("${revision}"); // raw, never resolved
        assertThat(pom.versionLiteral()).isFalse();
    }

    @Test
    void doesNotReadDependencyManagementProfileOrBuildPluginDependencies(@TempDir Path root) throws IOException {
        writePom(root, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>org.managed</groupId>
                        <artifactId>managed-lib</artifactId>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                  <dependencies>
                    <dependency>
                      <groupId>org.real</groupId>
                      <artifactId>real-lib</artifactId>
                      <exclusions>
                        <exclusion>
                          <groupId>org.excluded</groupId>
                          <artifactId>excluded-lib</artifactId>
                        </exclusion>
                      </exclusions>
                    </dependency>
                  </dependencies>
                  <profiles>
                    <profile>
                      <id>p</id>
                      <dependencies>
                        <dependency>
                          <groupId>org.profile</groupId>
                          <artifactId>profile-lib</artifactId>
                        </dependency>
                      </dependencies>
                    </profile>
                  </profiles>
                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.plugin</groupId>
                        <artifactId>plugin-lib</artifactId>
                        <dependencies>
                          <dependency>
                            <groupId>org.buildplugin</groupId>
                            <artifactId>buildplugin-lib</artifactId>
                          </dependency>
                        </dependencies>
                      </plugin>
                    </plugins>
                  </build>
                </project>""");
        ReactorModel model = reader.read(root);
        List<MavenReactorReader.ParsedDependency> deps = model.poms().get(0).dependencies();
        // ONLY the /project/dependencies/dependency GA, with its OWN groupId/artifactId — NEVER the nested
        // <exclusion> GA, NEVER the depMgmt/profile/build-plugin GAs (G1 element-path scoping).
        assertThat(deps).hasSize(1);
        assertThat(deps.get(0).groupId()).isEqualTo("org.real");
        assertThat(deps.get(0).artifactId()).isEqualTo("real-lib");
    }

    @Test
    void pomPackagingLeafWithNoModulesIsReadAsASingleRootModule(@TempDir Path root) throws IOException {
        // Gate-3 finding H — a packaging=pom leaf with NO <modules> (a BOM-style aggregator-less pom): the
        // reader returns exactly one ParsedPom (root), packaging "pom", declaredModules empty. No phantom
        // child is walked, the root is not skipped for being pom-packaged.
        writePom(root, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example-bom</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                </project>""");
        ReactorModel model = reader.read(root);
        assertThat(model.poms()).hasSize(1);
        MavenReactorReader.ParsedPom only = model.poms().get(0);
        assertThat(only.modulePath()).isEqualTo("root");
        assertThat(only.packaging()).isEqualTo("pom");
        assertThat(only.reactorRoot()).isTrue();
        assertThat(only.declaredModules()).isEmpty();
        assertThat(only.dependencies()).isEmpty();
    }

    @Test
    void dependencyWithOmittedScopeDefaultsToCompileInIsolation(@TempDir Path root) throws IOException {
        // Gate-3 finding H — a /project/dependencies/dependency with NO <scope> defaults to "compile" (G3),
        // pinned in isolation (not only as a merge contributor).
        writePom(root, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <dependencies>
                    <dependency>
                      <groupId>org.other</groupId>
                      <artifactId>other-lib</artifactId>
                    </dependency>
                  </dependencies>
                </project>""");
        ReactorModel model = reader.read(root);
        List<MavenReactorReader.ParsedDependency> deps = model.poms().get(0).dependencies();
        assertThat(deps).hasSize(1);
        assertThat(deps.get(0).scope()).isEqualTo("compile");
        assertThat(deps.get(0).optional()).isFalse();
    }

    @Test
    void nestedTwoLevelModulePathIsSlashNormalized(@TempDir Path root) throws IOException {
        // Gate-3 finding C — a 2-level nested reactor (root -> a -> a/b) exercises the relativize +
        // slash() normalization code path: the deepest module's modulePath MUST be "a/b" (forward-slash
        // joined), proving the OS-separator normalization (Path.relativize uses File.separatorChar; slash()
        // converts '\' -> '/'), not a raw OS path or a flattened "b".
        writePom(root, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>a</module>
                  </modules>
                </project>""");
        Path aDir = Files.createDirectories(root.resolve("a"));
        Files.writeString(aDir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example-a</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>b</module>
                  </modules>
                </project>""");
        Path bDir = Files.createDirectories(aDir.resolve("b"));
        Files.writeString(bDir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example-b</artifactId>
                  <version>1.0</version>
                </project>""");

        ReactorModel model = reader.read(root);
        List<String> modulePaths = model.poms().stream()
                .map(MavenReactorReader.ParsedPom::modulePath).sorted().toList();
        assertThat(modulePaths).containsExactly("a", "a/b", "root");
        assertThat(modulePaths).doesNotContain("a\\b");
    }

    private static void writePom(Path dir, String xml) throws IOException {
        Files.writeString(dir.resolve("pom.xml"), xml);
    }

    private static void writeModule(Path root, String module, String xml) throws IOException {
        Path dir = Files.createDirectories(root.resolve(module));
        Files.writeString(dir.resolve("pom.xml"), xml);
    }
}
