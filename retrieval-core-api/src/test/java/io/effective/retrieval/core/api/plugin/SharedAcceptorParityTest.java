package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 100 (FR-016) — T049: SharedAcceptorParityTest.
 *
 * <p>Explicit parity assertion: {@code context.pathAwareAcceptor(projectRoot)} produces
 * byte-identical accept/reject and {@code unsafe_path} decisions as the inlined lambda:
 * {@code relativePath -> context.accepts(projectRoot, projectRoot.resolve(relativePath))}.
 *
 * <p>This test serves as a guard for T051's migration: any divergence introduced during
 * the 9-lambda replacement would be caught here.
 */
class SharedAcceptorParityTest {

    @TempDir
    Path projectRoot;

    private ExtractionContext context(String pluginId) {
        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        ExtractionContext ctx = new ExtractionContext(profile, query -> null);
        ctx.setPluginId(pluginId);
        return ctx;
    }

    // --- ACCEPT parity for each migrated plugin ---

    @Test
    void freemarkerPlugin_acceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("templates/hello.ftl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<#assign x = 1/>");

        String rel = "templates/hello.ftl";
        ExtractionContext ctx = context("freemarker");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
        assertThat(ctx.diagnostics()).isEmpty();
    }

    @Test
    void javascriptPlugin_acceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("src/app.js");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "function main() {}");

        String rel = "src/app.js";
        ExtractionContext ctx = context("javascript");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
        assertThat(ctx.diagnostics()).isEmpty();
    }

    @Test
    void jpaPlugin_entityAcceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("src/main/java/com/example/User.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "@Entity public class User {}");

        String rel = "src/main/java/com/example/User.java";
        ExtractionContext ctx = context("jpa-hibernate");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
    }

    @Test
    void jpaPlugin_hbmAcceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("src/main/resources/Account.hbm.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<hibernate-mapping/>");

        String rel = "src/main/resources/Account.hbm.xml";
        ExtractionContext ctx = context("jpa-hibernate");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
    }

    @Test
    void liquibasePlugin_acceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("src/main/resources/db/changelog.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<databaseChangeLog/>");

        String rel = "src/main/resources/db/changelog.xml";
        ExtractionContext ctx = context("liquibase");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
    }

    @Test
    void propertiesPlugin_acceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("src/main/resources/application.properties");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "key=value");

        String rel = "src/main/resources/application.properties";
        ExtractionContext ctx = context("properties");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
    }

    @Test
    void springSecurityPlugin_acceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("src/main/webapp/WEB-INF/applicationContext-security.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<beans:beans/>");

        String rel = "src/main/webapp/WEB-INF/applicationContext-security.xml";
        ExtractionContext ctx = context("spring-security");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
    }

    @Test
    void strutsPlugin_acceptDecisionIsIdentical() throws IOException {
        Path file = projectRoot.resolve("src/main/resources/struts.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<struts-config/>");

        String rel = "src/main/resources/struts.xml";
        ExtractionContext ctx = context("struts-xml");

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isTrue();
    }

    // --- REJECT parity (file excluded by selector) ---

    @Test
    void excludedFile_rejectDecisionIsIdenticalForAllPlugins() throws IOException {
        Path file = projectRoot.resolve("generated/struts.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<struts-config/>");

        String rel = "generated/struts.xml";

        for (String pluginId : List.of("struts-xml", "freemarker", "javascript",
                "jpa-hibernate", "liquibase", "properties", "spring-security")) {
            ExtractionContext ctx = context(pluginId);
            ctx.setFileSelector(FileSelector.of(List.of(), List.of("generated/**")));

            boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
            Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
            boolean shared = acceptor.test(rel);

            assertThat(shared).as("reject parity for plugin " + pluginId)
                    .isEqualTo(inlined)
                    .isFalse();
        }
    }

    // --- unsafe_path (symlink escape) parity ---

    @Test
    void symlinkEscapeYieldsIdenticalUnsafePathDiagnosticForAllMigratedPlugins(
            @TempDir Path outsideRoot) throws IOException {
        Path outsideFile = outsideRoot.resolve("secret.properties");
        Files.writeString(outsideFile, "password=secret");

        Path symlink = projectRoot.resolve("linked.properties");
        try {
            Files.createSymbolicLink(symlink, outsideFile);
        } catch (UnsupportedOperationException | IOException ex) {
            return; // platform without symlink support
        }

        for (String pluginId : List.of("struts-xml", "freemarker", "javascript",
                "jpa-hibernate", "liquibase", "properties", "spring-security")) {
            ExtractionContext inlinedCtx = context(pluginId);
            boolean inlinedResult = inlinedCtx.accepts(projectRoot, symlink);

            ExtractionContext sharedCtx = context(pluginId);
            Predicate<String> acceptor = sharedCtx.pathAwareAcceptor(projectRoot);
            boolean sharedResult = acceptor.test("linked.properties");

            assertThat(sharedResult).as("symlink parity for plugin " + pluginId)
                    .isEqualTo(inlinedResult)
                    .isFalse();

            assertThat(inlinedCtx.diagnostics()).as("inlined diagnostics for " + pluginId)
                    .hasSize(1);
            assertThat(inlinedCtx.diagnostics().get(0).code())
                    .as("inlined diagnostic code for " + pluginId)
                    .isEqualTo(pluginId + ".unsafe_path");

            assertThat(sharedCtx.diagnostics()).as("shared diagnostics for " + pluginId)
                    .hasSize(1);
            assertThat(sharedCtx.diagnostics().get(0).code())
                    .as("shared diagnostic code for " + pluginId)
                    .isEqualTo(pluginId + ".unsafe_path");

            // Byte-identical diagnostic details
            assertThat(sharedCtx.diagnostics().get(0).details())
                    .as("diagnostic details parity for " + pluginId)
                    .isEqualTo(inlinedCtx.diagnostics().get(0).details());
        }
    }

    // --- Secret-skip parity ---

    @Test
    void secretSkipDecisionIsIdenticalPreAndPostMigration() throws IOException {
        Path file = projectRoot.resolve("application-secret.properties");
        Files.writeString(file, "k=v");

        String rel = "application-secret.properties";

        ExtractionContext ctx = context("properties");
        ctx.setSecretSkip(path -> path.contains("secret"));

        boolean inlined = ctx.accepts(projectRoot, projectRoot.resolve(rel));
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean shared = acceptor.test(rel);

        assertThat(shared).isEqualTo(inlined).isFalse();
        // Secret skip is not counted toward excludedFileCount
        assertThat(ctx.excludedFileCount()).isZero();
    }

    // --- Count assertions: exact diagnostic counts ---

    @Test
    void acceptedFile_noDiagnosticsEmittedBySharedHelper() throws IOException {
        Path file = projectRoot.resolve("config/app.js");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "var x = 1;");

        ExtractionContext ctx = context("javascript");
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean result = acceptor.test("config/app.js");

        assertThat(result).isTrue();
        assertThat(ctx.diagnostics()).isEmpty();
        assertThat(ctx.diagnostics()).hasSize(0); // exact count assertion
    }

    @Test
    void excludedFile_exactlyZeroUnsafePathDiagnosticsFromSharedHelper() throws IOException {
        Path file = projectRoot.resolve("excluded/struts.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<struts-config/>");

        ExtractionContext ctx = context("struts-xml");
        ctx.setFileSelector(FileSelector.of(List.of(), List.of("excluded/**")));

        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean result = acceptor.test("excluded/struts.xml");

        assertThat(result).isFalse();
        // File selector rejection does NOT emit unsafe_path (only symlink escape does)
        long unsafePathCount = ctx.diagnostics().stream()
                .filter(d -> d.code().contains("unsafe_path"))
                .count();
        assertThat(unsafePathCount).isZero();
        assertThat(ctx.excludedFileCount()).isEqualTo(1L); // exact count
    }
}
