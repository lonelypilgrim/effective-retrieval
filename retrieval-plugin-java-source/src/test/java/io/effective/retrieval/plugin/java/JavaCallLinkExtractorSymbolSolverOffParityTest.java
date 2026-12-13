package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 089 — OFF == current regression guard (FR-004 / SC-003). With the symbol-solver flag ABSENT
 * vs explicitly {@code false}, the emitted {@code calls}/constructor links MUST be byte-identical (the
 * default hand-rolled path). A sanity assertion proves ON actually changes a headroom link (so the
 * parity is not vacuous because the lane is a no-op).
 */
class JavaCallLinkExtractorSymbolSolverOffParityTest {

    private List<Link> index(Path project, Map<String, Object> pluginSettings) throws IOException {
        Map<String, List<String>> sourceRoots = Map.of("java", List.of("src/main/java"));
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                pluginSettings, List.of(), sourceRoots, "gen");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile)
                .artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaCallLinkExtractor().extract(context);
    }

    private String signature(List<Link> links) {
        return links.stream()
                .sorted((a, b) -> a.id().compareTo(b.id()))
                .map(l -> l.id() + "|" + l.sourceId() + "|" + l.targetId() + "|" + l.type() + "|" + l.confidence()
                        + "|" + l.fields().get("resolutionStrategy") + "|" + l.fields().get("candidateCount")
                        + "|" + l.fields().get("candidateIds") + "|" + l.fields().get("callKind"))
                .reduce("", (x, y) -> x + "\n" + y);
    }

    @Test
    void flagAbsentEqualsFlagFalseByteIdentical(@TempDir Path a, @TempDir Path b) throws IOException {
        writeFixture(a);
        writeFixture(b);
        List<Link> absent = index(a, Map.of());
        List<Link> explicitFalse = index(b, Map.of("java-source", Map.of("symbolSolver", false)));
        assertThat(signature(explicitFalse)).isEqualTo(signature(absent));
    }

    @Test
    void enabledLaneChangesAtLeastOneHeadroomLink(@TempDir Path off, @TempDir Path on) throws IOException {
        writeFixture(off);
        writeFixture(on);
        List<Link> offLinks = index(off, Map.of());
        List<Link> onLinks = index(on, Map.of("java-source", Map.of("symbolSolver", true)));
        // INHERITED_METHOD: OFF emits no/declaring-class link; ON resolves to BaseEntity#describe().
        boolean onHasInherited = onLinks.stream()
                .anyMatch(l -> l.sourceId().endsWith("InheritanceUser#inheritedCall()")
                        && l.targetId().equals("java.method:com.example.ss.BaseEntity#describe()"));
        boolean offHasInherited = offLinks.stream()
                .anyMatch(l -> l.sourceId().endsWith("InheritanceUser#inheritedCall()")
                        && l.targetId().equals("java.method:com.example.ss.BaseEntity#describe()"));
        assertThat(onHasInherited).isTrue();
        assertThat(offHasInherited).isFalse();
    }

    private void writeFixture(Path project) throws IOException {
        String pkg = "com.example.ss";
        w(project, "Battery.java", "package " + pkg + ";\npublic class Battery { public int charge(){return 1;} }\n");
        w(project, "BaseEntity.java", "package " + pkg + ";\npublic class BaseEntity { public String describe(){return \"e\";} }\n");
        w(project, "Widget.java", "package " + pkg + ";\npublic class Widget extends BaseEntity {}\n");
        w(project, "EngineUser.java", "package " + pkg + ";\npublic class EngineUser {\n"
                + " private final Battery battery = new Battery();\n"
                + " public int viaField(){ return battery.charge(); }\n}\n");
        w(project, "InheritanceUser.java", "package " + pkg + ";\npublic class InheritanceUser {\n"
                + " private final Widget widget = new Widget();\n"
                + " public String inheritedCall(){ return widget.describe(); }\n}\n");
    }

    private void w(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/example/ss").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
