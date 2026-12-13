package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T055 (FR-007/FR-008, SC-004 integration) — drive the REAL java-source + sql-schema extractors (test
 * scope) over a fixture project containing a java.class/java.method/db.table, plus an .md backtick-
 * referencing them; assert the doc.references links resolve to the REAL target ids, and a non-indexed
 * backtick → markdown.reference_unresolved.
 */
class MarkdownCrossPluginLinkMatrixTest {

    @TempDir
    Path projectRoot;

    @Test
    void docReferencesResolveAgainstLiveJavaAndSqlArtifacts() throws IOException {
        // A real java type + method.
        writeFile("src/main/java/org/example/PatientServiceImpl.java", """
                package org.example;

                public class PatientServiceImpl {
                    public Long savePatient(Long id) {
                        return id;
                    }
                }
                """);
        // A real db.table.
        writeFile("src/main/resources/db/schema.sql", """
                CREATE TABLE patient_visit (
                    id BIGINT PRIMARY KEY
                );
                """);
        // The markdown doc referencing them by FQN, name(), snake_case, plus an unresolved + a bare name.
        writeFile("docs/guides/refs.md", """
                # Persistence

                See `org.example.PatientServiceImpl` and `savePatient()` and the `patient_visit` table.
                A prose `String` must NOT link, and `org.example.not_indexed` is unresolved.
                """);

        ProjectProfile profile = new ProjectProfile("xplugin", projectRoot, List.of(), List.of(),
                Map.of("sql-schema", Map.of("roots", List.of("src/main/resources/db"),
                        "extensions", List.of(".sql"))),
                List.of(), Map.of(), null);

        // Run all discovered artifact extractors (java-source, sql-schema, markdown) into one snapshot.
        List<Artifact> snapshot = new ArrayList<>();
        for (RetrievalPlugin plugin : ServiceLoader.load(RetrievalPlugin.class)) {
            ExtractionContext ctx = new ExtractionContext(profile, q -> null);
            for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
                snapshot.addAll(extractor.extract(projectRoot, ctx));
            }
        }

        // Sanity: the real targets exist in the snapshot.
        assertThat(snapshot).anyMatch(a -> a.id().equals("java.class:org.example.PatientServiceImpl"));
        boolean hasMethod = snapshot.stream().anyMatch(a -> a.kind().equals("java.method")
                && a.qualifiedName().startsWith("org.example.PatientServiceImpl#savePatient"));
        assertThat(hasMethod).isTrue();
        assertThat(snapshot).anyMatch(a -> a.kind().equals("db.table")
                && a.name().equalsIgnoreCase("patient_visit"));

        // Resolve references over the live snapshot.
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = new MarkdownReferenceResolver(50).extract(snapshot, diags::add);
        List<String> targets = links.stream().filter(l -> l.type().equals("doc.references"))
                .map(Link::targetId).toList();

        assertThat(targets).contains("java.class:org.example.PatientServiceImpl");
        assertThat(targets).anyMatch(t -> t.startsWith("java.method:org.example.PatientServiceImpl#savePatient"));
        assertThat(targets).anyMatch(t -> t.startsWith("db.table:"));
        // Bare `String` produced NO link.
        assertThat(targets).noneMatch(t -> t.equals("java.class:String") || t.endsWith(":String"));
        // The non-indexed backtick produced an unresolved diagnostic.
        assertThat(diags).extracting(Diagnostic::code).contains("markdown.reference_unresolved");
    }

    @Test
    void ambiguousMethodAcrossTwoClassesYieldsNoLinkButADiagnostic() throws IOException {
        writeFile("src/main/java/org/example/A.java", """
                package org.example;
                public class A { public Long save(Long id) { return id; } }
                """);
        writeFile("src/main/java/org/example/B.java", """
                package org.example;
                public class B { public Long save(Long id) { return id; } }
                """);
        writeFile("docs/guides/refs.md", """
                # Saving

                Call `save()` somewhere.
                """);
        ProjectProfile profile = new ProjectProfile("x", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), null);
        List<Artifact> snapshot = new ArrayList<>();
        for (RetrievalPlugin plugin : ServiceLoader.load(RetrievalPlugin.class)) {
            ExtractionContext ctx = new ExtractionContext(profile, q -> null);
            for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
                snapshot.addAll(extractor.extract(projectRoot, ctx));
            }
        }
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = new MarkdownReferenceResolver(50).extract(snapshot, diags::add);
        assertThat(links).filteredOn(l -> l.type().equals("doc.references")).isEmpty();
        assertThat(diags).extracting(Diagnostic::code).contains("markdown.reference_ambiguous");
    }

    @Test
    void dottedFqnDisambiguatesAnOtherwiseAmbiguousMethod() throws IOException {
        writeFile("src/main/java/org/example/A.java", """
                package org.example;
                public class A { public Long save(Long id) { return id; } }
                """);
        writeFile("src/main/java/org/example/B.java", """
                package org.example;
                public class B { public Long save(Long id) { return id; } }
                """);
        writeFile("docs/guides/refs.md", """
                # Saving

                Call `org.example.A.save` explicitly.
                """);
        ProjectProfile profile = new ProjectProfile("x", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), null);
        List<Artifact> snapshot = new ArrayList<>();
        for (RetrievalPlugin plugin : ServiceLoader.load(RetrievalPlugin.class)) {
            ExtractionContext ctx = new ExtractionContext(profile, q -> null);
            for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
                snapshot.addAll(extractor.extract(projectRoot, ctx));
            }
        }
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = new MarkdownReferenceResolver(50).extract(snapshot, diags::add);
        assertThat(links).anyMatch(l -> l.type().equals("doc.references")
                && l.targetId().startsWith("java.method:org.example.A#save"));
    }

    private void writeFile(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
