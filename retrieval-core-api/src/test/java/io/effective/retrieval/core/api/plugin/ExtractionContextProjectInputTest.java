package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 517 plan Tests #3: reading a project file as an input is not the same as extracting it. */
class ExtractionContextProjectInputTest {

    @TempDir
    Path project;

    @TempDir
    Path outside;

    private ExtractionContext context() {
        return new ExtractionContext(new ProjectProfile("t", project, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "h"), null);
    }

    private Path file(String path) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class X {}");
        return file;
    }

    @Test
    void theInputAcceptorIgnoresTheChangeAndPluginSelectors() throws IOException {
        Path changed = file("src/A.java");
        Path unchanged = file("src/B.java");
        ExtractionContext context = context();
        context.setFileSelector(FileSelector.matchingExactly(Set.of("src/A.java")));
        context.setPluginFileSelector(FileSelector.matchingExactly(Set.of("src/A.java")));
        assertThat(context.accepts(project, unchanged)).isFalse();
        assertThat(context.acceptsProjectInput(project, unchanged)).isTrue();
        assertThat(context.acceptsProjectInput(project, changed)).isTrue();
    }

    @Test
    void theInputAcceptorKeepsTheRunSelectionAndSecretSkip() throws IOException {
        Path excluded = file("gen/C.java");
        Path secret = file("src/Secret.java");
        Path kept = file("src/D.java");
        ExtractionContext context = context();
        context.setProjectInputSelector(FileSelector.of(List.of("src/**"), List.of()));
        context.setSecretSkip(path -> path.endsWith("Secret.java"));
        assertThat(context.acceptsProjectInput(project, excluded)).isFalse();
        assertThat(context.acceptsProjectInput(project, secret)).isFalse();
        assertThat(context.acceptsProjectInput(project, kept)).isTrue();
        assertThat(context.excludedFileCount()).isZero();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void theInputAcceptorRejectsAFileOutsideTheProjectRoot() throws IOException {
        Path target = Files.writeString(outside.resolve("E.java"), "class E {}");
        Path link = project.resolve("src/E.java");
        Files.createDirectories(link.getParent());
        Files.createSymbolicLink(link, target);
        ExtractionContext context = context();
        assertThat(context.acceptsProjectInput(project, link)).isFalse();
        assertThat(context.acceptsProjectInput(project, project.resolve("src/missing.java"))).isFalse();
    }

    @Test
    void theDependenceRecordIsIdempotentAndStartsClear() {
        ExtractionContext context = context();
        assertThat(context.projectInputDependenceRecorded()).isFalse();
        context.recordProjectInputDependence();
        context.recordProjectInputDependence();
        assertThat(context.projectInputDependenceRecorded()).isTrue();
    }
}
