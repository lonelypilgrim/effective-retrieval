package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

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
 * Feature 100 — ExtractionContext.pathAwareAcceptor(Path projectRoot) parity with
 * the inlined {@code accepts(projectRoot, projectRoot.resolve(rel))} lambda.
 *
 * <p>FR-016: the shared helper must produce byte-identical accept/reject/unsafe_path
 * decisions as the 9 inlined lambdas it replaces.
 */
class ExtractionContextPathAwareAcceptorTest {

    @TempDir
    Path projectRoot;

    private ExtractionContext context() {
        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        return new ExtractionContext(profile, query -> null);
    }

    // --- Parity: accept decision is identical ---

    @Test
    void acceptedFileMatchesBothInlinedAndSharedHelper() throws IOException {
        Path file = projectRoot.resolve("src/main/resources/struts.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<struts-config/>");

        ExtractionContext ctx = context();
        ctx.setPluginId("struts-xml");

        String rel = "src/main/resources/struts.xml";

        // Inlined form (the 9 copy-pasted lambdas use this exact expression)
        boolean inlinedResult = ctx.accepts(projectRoot, projectRoot.resolve(rel));

        // Shared helper form
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean helperResult = acceptor.test(rel);

        assertThat(helperResult).isEqualTo(inlinedResult).isTrue();
        assertThat(ctx.diagnostics()).isEmpty();
    }

    @Test
    void rejectedFileByFileSelectorMatchesBothForms() throws IOException {
        Path file = projectRoot.resolve("generated/struts.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<struts-config/>");

        ExtractionContext ctx = context();
        ctx.setPluginId("struts-xml");
        // Exclude paths matching "generated/**" (matches "generated/struts.xml")
        ctx.setFileSelector(FileSelector.of(List.of(), List.of("generated/**")));

        String rel = "generated/struts.xml";

        boolean inlinedResult = ctx.accepts(projectRoot, projectRoot.resolve(rel));

        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean helperResult = acceptor.test(rel);

        assertThat(helperResult).isEqualTo(inlinedResult).isFalse();
    }

    // --- Parity: unsafe_path (symlink escape) decision is identical ---

    @Test
    void symlinkEscapeRejectedWithUnsafePathDiagnosticByBothForms(@TempDir Path outsideRoot)
            throws IOException {
        // Create a file outside the project root
        Path outsideFile = outsideRoot.resolve("secret.xml");
        Files.writeString(outsideFile, "secret");

        // Create a symlink inside the project root pointing outside
        Path symlink = projectRoot.resolve("linked.xml");
        try {
            Files.createSymbolicLink(symlink, outsideFile);
        } catch (UnsupportedOperationException | IOException ex) {
            return; // platform without symlink support: nothing to verify
        }

        // Inlined form
        ExtractionContext inlinedCtx = context();
        inlinedCtx.setPluginId("struts-xml");
        boolean inlinedResult = inlinedCtx.accepts(projectRoot, symlink);

        // Shared helper form
        ExtractionContext helperCtx = context();
        helperCtx.setPluginId("struts-xml");
        Predicate<String> acceptor = helperCtx.pathAwareAcceptor(projectRoot);
        boolean helperResult = acceptor.test("linked.xml");

        assertThat(helperResult).isEqualTo(inlinedResult).isFalse();

        // Both must emit unsafe_path diagnostic
        assertThat(inlinedCtx.diagnostics()).hasSize(1);
        assertThat(inlinedCtx.diagnostics().get(0).code()).isEqualTo("struts-xml.unsafe_path");

        assertThat(helperCtx.diagnostics()).hasSize(1);
        assertThat(helperCtx.diagnostics().get(0).code()).isEqualTo("struts-xml.unsafe_path");

        // Same details
        assertThat(helperCtx.diagnostics().get(0).details())
                .isEqualTo(inlinedCtx.diagnostics().get(0).details());
    }

    // --- pathAwareAcceptor caches realpath (perf: same as inlined behavior) ---

    @Test
    void pathAwareAcceptorCanBeCalledRepeatedlyWithSameResult() throws IOException {
        Path file1 = projectRoot.resolve("struts.xml");
        Path file2 = projectRoot.resolve("struts-admin.xml");
        Files.writeString(file1, "<struts-config/>");
        Files.writeString(file2, "<struts-config/>");

        ExtractionContext ctx = context();
        ctx.setPluginId("struts-xml");
        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);

        assertThat(acceptor.test("struts.xml")).isTrue();
        assertThat(acceptor.test("struts-admin.xml")).isTrue();
        assertThat(acceptor.test("struts.xml")).isTrue();
        assertThat(ctx.diagnostics()).isEmpty();
    }

    // --- pathAwareAcceptor with plugin file selector ---

    @Test
    void rejectedByPluginSelectorIsFalseByBothForms() throws IOException {
        Path file = projectRoot.resolve("src/noisy/struts.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<struts-config/>");

        ExtractionContext ctx = context();
        ctx.setPluginId("struts-xml");
        ctx.setPluginFileSelector(FileSelector.of(List.of(), List.of("src/noisy/**")));

        String rel = "src/noisy/struts.xml";

        boolean inlinedResult = ctx.accepts(projectRoot, projectRoot.resolve(rel));

        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean helperResult = acceptor.test(rel);

        assertThat(helperResult).isEqualTo(inlinedResult).isFalse();
    }

    // --- Broken symlink (unresolvable file): both forms reject with diagnostic ---

    @Test
    void brokenSymlinkRejectedWithDiagnosticByBothForms() throws IOException {
        Path brokenLink = projectRoot.resolve("broken.xml");
        try {
            Files.createSymbolicLink(brokenLink, projectRoot.resolve("nonexistent.xml"));
        } catch (UnsupportedOperationException | IOException ex) {
            return; // platform without symlink support: nothing to verify
        }

        ExtractionContext inlinedCtx = context();
        inlinedCtx.setPluginId("struts-xml");
        boolean inlinedResult = inlinedCtx.accepts(projectRoot, brokenLink);

        ExtractionContext helperCtx = context();
        helperCtx.setPluginId("struts-xml");
        Predicate<String> acceptor = helperCtx.pathAwareAcceptor(projectRoot);
        boolean helperResult = acceptor.test("broken.xml");

        assertThat(helperResult).isEqualTo(inlinedResult).isFalse();
        assertThat(inlinedCtx.diagnostics()).hasSize(1);
        assertThat(helperCtx.diagnostics()).hasSize(1);
    }

    // --- Secret skip parity ---

    @Test
    void secretFileRejectedByBothForms() throws IOException {
        Path file = projectRoot.resolve("application-secret.properties");
        Files.writeString(file, "k=v");

        ExtractionContext ctx = context();
        ctx.setPluginId("properties");
        ctx.setSecretSkip(path -> path.contains("secret"));

        String rel = "application-secret.properties";

        boolean inlinedResult = ctx.accepts(projectRoot, projectRoot.resolve(rel));

        Predicate<String> acceptor = ctx.pathAwareAcceptor(projectRoot);
        boolean helperResult = acceptor.test(rel);

        assertThat(helperResult).isEqualTo(inlinedResult).isFalse();
        assertThat(ctx.excludedFileCount()).isZero(); // secret skip not counted
    }
}
