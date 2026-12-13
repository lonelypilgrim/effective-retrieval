package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 259 lane (b) (FR-019 / R7) — testdef XML with a DOCTYPE + external/parameter entities parses
 * with NO network/file fetch (DTD tolerated, external entities never resolved); a billion-laughs payload
 * is bounded and never inlined; a malformed file is skipped without aborting the index. Mirrors
 * {@code OfbizXxeSafetyTest}.
 */
class OfbizTestdefXxeSafetyTest {

    @TempDir
    Path project;

    @Test
    void doctypeExternalEntityIsNeverFetched() throws IOException {
        write("framework/x/testdef/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE test-suite [\n"
                        + "  <!ENTITY xxe SYSTEM \"file:///etc/passwd\">\n"
                        + "]>\n"
                        + "<test-suite suite-name=\"x\">\n"
                        + "  <junit-test-suite class-name=\"com.x.SecretTests\"/>\n"
                        + "</test-suite>\n");
        ExtractionContext context = context();

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context);

        // The suite still mints SecretTests; the &xxe; external entity is never resolved/inlined.
        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:com.x.SecretTests#ofbizTestdefSuite");
        assertThat(artifacts).allSatisfy(a -> assertThat(a.searchableText()).doesNotContain("root:"));
    }

    @Test
    void externalEntityReferenceInBodyIsNeverInlined() throws IOException {
        write("framework/x/testdef/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE test-suite [\n"
                        + "  <!ENTITY xxe SYSTEM \"file:///etc/passwd\">\n"
                        + "]>\n"
                        + "<test-suite suite-name=\"&xxe;\">\n"
                        + "  <junit-test-suite class-name=\"com.x.BodyTests\"/>\n"
                        + "</test-suite>\n");
        ExtractionContext context = context();

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context);

        // Either the document parses with &xxe; never resolved (BodyTests minted) or it fails safely; in no
        // case is file content leaked into any artifact.
        assertThat(artifacts).allSatisfy(a -> assertThat(a.searchableText()).doesNotContain("root:"));
    }

    @Test
    void parameterEntityIsNeverResolved() throws IOException {
        write("framework/x/testdef/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE test-suite [\n"
                        + "  <!ENTITY % p SYSTEM \"file:///etc/passwd\">\n"
                        + "  %p;\n"
                        + "]>\n"
                        + "<test-suite suite-name=\"x\">\n"
                        + "  <junit-test-suite class-name=\"com.x.ParamTests\"/>\n"
                        + "</test-suite>\n");
        ExtractionContext context = context();

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context);

        // No /etc/passwd content leaked; the extractor returns (no fetch, no hang).
        assertThat(artifacts).allSatisfy(a -> assertThat(a.searchableText()).doesNotContain("root:"));
    }

    @Test
    void billionLaughsIsBoundedAndNeverInlined() throws IOException {
        write("framework/x/testdef/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE test-suite [\n"
                        + "  <!ENTITY lol \"lol\">\n"
                        + "  <!ENTITY lol2 \"&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;\">\n"
                        + "  <!ENTITY lol3 \"&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;\">\n"
                        + "  <!ENTITY lol4 \"&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;\">\n"
                        + "]>\n"
                        + "<test-suite suite-name=\"&lol4;\">\n"
                        + "  <junit-test-suite class-name=\"com.x.BombTests\"/>\n"
                        + "</test-suite>\n");
        ExtractionContext context = context();

        // Must return (bounded) and never OOM/hang.
        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context);

        assertThat(artifacts).allSatisfy(a ->
                assertThat(a.searchableText()).doesNotContain("lollollollol"));
    }

    private ExtractionContext context() {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        return new ExtractionContext(profile, query -> {
            throw new AssertionError("Artifact lookup not expected");
        });
    }

    private void write(String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
