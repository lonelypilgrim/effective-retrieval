package io.effective.retrieval.plugin.java;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 075 — {@code declares} links from a Java type to each member it declares, built from the
 * REAL extraction output (so member ids + {@code containingType} fields are authentic).
 */
class JavaDeclaresLinkExtractorTest {

    @TempDir
    Path projectRoot;

    private List<Link> declaresLinks(List<Artifact> artifacts) {
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaDeclaresLinkExtractor().extract(context);
    }

    @Test
    void typeDeclaresEachMethodConstructorAndField() throws IOException {
        write("src/main/java/com/acme/Repo.java",
                "package com.acme;\n"
                        + "public class Repo {\n"
                        + "    private final String name = \"x\";\n"        // field
                        + "    public Repo() {}\n"                          // constructor
                        + "    public String load() { return name; }\n"     // method
                        + "    public void save(String v) {}\n"            // method
                        + "}\n");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);

        List<Link> links = declaresLinks(artifacts);

        assertThat(links).extracting(Link::type).containsOnly("declares");
        assertThat(links).allSatisfy(l -> assertThat(l.sourceId()).isEqualTo("java.class:com.acme.Repo"));
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "java.field:com.acme.Repo#name",
                "java.constructor:com.acme.Repo#<init>()",
                "java.method:com.acme.Repo#load()",
                "java.method:com.acme.Repo#save(String)");
        // EXACT confidence + member-located evidence + stable id.
        Link load = links.stream().filter(l -> l.targetId().endsWith("#load()")).findFirst().orElseThrow();
        assertThat(load.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(load.id()).isEqualTo("java.class:com.acme.Repo:declares:java.method:com.acme.Repo#load()");
        assertThat(load.producer()).isEqualTo("java-source");
        assertThat(load.evidence().get(0).sourcePath()).endsWith("Repo.java");
        assertThat(load.evidence().get(0).lineStart()).isGreaterThanOrEqualTo(1);

        // Feature 075: the type artifact also carries member counts (2 methods, 1 field). The
        // constructor IS linked (above) but is NOT counted as a method — methodCount is methods only.
        Artifact repo = artifacts.stream().filter(a -> a.id().equals("java.class:com.acme.Repo"))
                .findFirst().orElseThrow();
        assertThat(repo.fields()).containsEntry(JavaArtifactFields.METHOD_COUNT, 2)
                .containsEntry(JavaArtifactFields.FIELD_COUNT, 1);
        assertThat(links).extracting(Link::targetId)
                .contains("java.constructor:com.acme.Repo#<init>()"); // linked but not counted
    }

    @Test
    void multiVariableFieldYieldsOneDeclaresPerVariableAndCountsEach() throws IOException {
        write("src/main/java/com/acme/Coords.java",
                "package com.acme;\npublic class Coords {\n    int x, y;\n}\n");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);

        List<Link> links = declaresLinks(artifacts);

        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "java.field:com.acme.Coords#x", "java.field:com.acme.Coords#y");
        Artifact coords = artifacts.stream().filter(a -> a.id().equals("java.class:com.acme.Coords"))
                .findFirst().orElseThrow();
        assertThat(coords.fields()).containsEntry(JavaArtifactFields.FIELD_COUNT, 2)
                .containsEntry(JavaArtifactFields.METHOD_COUNT, 0);
    }

    @Test
    void enumDeclaresItsConstants() throws IOException {
        write("src/main/java/com/acme/Color.java",
                "package com.acme;\npublic enum Color {\n    RED, GREEN, BLUE;\n}\n");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);

        List<Link> links = declaresLinks(artifacts);

        assertThat(links).allSatisfy(l -> assertThat(l.sourceId()).isEqualTo("java.enum:com.acme.Color"));
        assertThat(links).extracting(Link::targetId).contains(
                "java.enum_constant:com.acme.Color#RED",
                "java.enum_constant:com.acme.Color#GREEN",
                "java.enum_constant:com.acme.Color#BLUE");
    }

    @Test
    void recordDeclaresItsComponents() throws IOException {
        write("src/main/java/com/acme/Point.java",
                "package com.acme;\npublic record Point(int x, int y) {}\n");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);

        List<Link> links = declaresLinks(artifacts);

        assertThat(links).allSatisfy(l -> assertThat(l.sourceId()).isEqualTo("java.record:com.acme.Point"));
        assertThat(links).extracting(Link::targetId).contains(
                "java.record_component:com.acme.Point#x", "java.record_component:com.acme.Point#y");
    }

    @Test
    void interfaceDeclaresItsAbstractMethods() throws IOException {
        write("src/main/java/com/acme/Dao.java",
                "package com.acme;\npublic interface Dao {\n    String find(String id);\n}\n");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);

        List<Link> links = declaresLinks(artifacts);

        assertThat(links).extracting(Link::sourceId, Link::targetId).containsExactly(
                org.assertj.core.groups.Tuple.tuple(
                        "java.interface:com.acme.Dao", "java.method:com.acme.Dao#find(String)"));
        Artifact dao = artifacts.stream().filter(a -> a.id().equals("java.interface:com.acme.Dao"))
                .findFirst().orElseThrow();
        assertThat(dao.fields()).containsEntry(JavaArtifactFields.METHOD_COUNT, 1)
                .containsEntry(JavaArtifactFields.FIELD_COUNT, 0);
    }

    @Test
    void memberWithNoMatchingTypeArtifactIsSkipped() {
        // A member artifact whose containingType has no type artifact in the set → no link, no error.
        Artifact orphanMethod = method("java.method:com.x.Ghost#run()", "com.x.Ghost");
        // No "java.class:com.x.Ghost" artifact present.
        List<Link> links = declaresLinks(List.of(orphanMethod));

        assertThat(links).isEmpty();
    }

    @Test
    void noArtifactsYieldsNoLinks() {
        assertThat(declaresLinks(List.of())).isEmpty();
    }

    private static Artifact method(String id, String containingTypeFqn) {
        String qn = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "module", "run", qn, "Java method " + qn, qn,
                "src/main/java/com/x/Ghost.java",
                Map.of(JavaArtifactFields.CONTAINING_TYPE, containingTypeFqn),
                "java-source", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source",
                        "src/main/java/com/x/Ghost.java", 3, 3, "", "t", Confidence.EXACT)));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
