package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (T043, FR-010): the {@link JavaCallLinkExtractor} symbol-solver LANE GATE wiring honors the
 * two-key precedence END TO END (not just {@code SymbolSolverActivation.resolve} in isolation). A
 * receiver-typed call ({@code battery.charge()}) is resolved to the project-local target ONLY when the
 * symbol-solver lane is enabled; the new canonical {@code java-parse.enrichers.symbolSolver} key wins over
 * the legacy {@code java-source.symbolSolver}.
 */
class JavaCallLinkSymbolSolverGateTest {

    private ProjectProfile profile(Path project, Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", project, List.of(), List.of("target/**"), pluginSettings,
                List.of(), Map.of("java", List.of("src/main/java")), "gen");
    }

    private void writeFixture(Path project) throws IOException {
        write(project, "Battery.java",
                "package com.ex; public class Battery { public int charge(){return 1;} }\n");
        write(project, "BatteryUser.java", "package com.ex; public class BatteryUser {\n"
                + " private final Battery battery = new Battery();\n"
                + " public int use(){ return battery.charge(); }\n}\n");
    }

    private void write(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/ex").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private List<Artifact> artifacts(Path project) throws IOException {
        return new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project, Map.of())).artifacts();
    }

    private Optional<Link> useCall(Path project, Map<String, Object> pluginSettings) throws IOException {
        ProjectProfile profile = profile(project, pluginSettings);
        LinkContext context = new LinkContext(profile, q -> null, artifacts(project),
                LinkExtractionScope.PROJECT_WIDE);
        return new JavaCallLinkExtractor().extract(context).stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> l.sourceId().endsWith("BatteryUser#use()"))
                .findFirst();
    }

    @Test
    void newCanonicalKeyOnEnablesSymbolSolverResolutionOfReceiverCall(@TempDir Path project)
            throws IOException {
        writeFixture(project);
        Optional<Link> call = useCall(project,
                Map.of("java-parse", Map.of("enrichers", Map.of("symbolSolver", "on"))));

        // The symbol-solver lane resolves the receiver-typed call to the project-local Battery#charge().
        assertThat(call).isPresent();
        assertThat(call.orElseThrow().targetId())
                .isEqualTo("java.method:com.ex.Battery#charge()");
        assertThat(call.orElseThrow().confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void legacyKeyOnEnablesResolutionWhenNewKeyAbsent(@TempDir Path project) throws IOException {
        writeFixture(project);
        Optional<Link> call = useCall(project,
                Map.of("java-source", Map.of("symbolSolver", true)));

        assertThat(call).isPresent();
        assertThat(call.orElseThrow().targetId()).isEqualTo("java.method:com.ex.Battery#charge()");
    }

    @Test
    void newCanonicalKeyWinsOverLegacyAndDoesNotEmitSupersededDiagnostic(@TempDir Path project)
            throws IOException {
        writeFixture(project);
        // Legacy ON + canonical ON: the canonical key governs; resolution succeeds and NO superseded/
        // precedence diagnostic is emitted (the plan-critique dropped that code).
        ProjectProfile profile = profile(project, Map.of(
                "java-source", Map.of("symbolSolver", true),
                "java-parse", Map.of("enrichers", Map.of("symbolSolver", "on"))));
        List<io.effective.retrieval.core.api.model.Diagnostic> emitted = new java.util.ArrayList<>();
        LinkContext context = new LinkContext(profile, q -> null, artifacts(project),
                LinkExtractionScope.PROJECT_WIDE) {
            @Override
            public void emit(io.effective.retrieval.core.api.model.Diagnostic diagnostic) {
                emitted.add(diagnostic);
                super.emit(diagnostic);
            }
        };

        List<Link> links = new JavaCallLinkExtractor().extract(context);
        assertThat(links).anySatisfy(l -> {
            assertThat(l.type()).isEqualTo("calls");
            if (l.sourceId().endsWith("BatteryUser#use()")) {
                assertThat(l.targetId()).isEqualTo("java.method:com.ex.Battery#charge()");
            }
        });
        assertThat(emitted).noneSatisfy(d -> assertThat(d.code()).contains("superseded"));
    }
}
