package io.effective.retrieval.tests.receipts;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSet;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.plugin.annotationentrypoint.AnnotationEntrypointRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.jaxrs.JaxrsRetrievalPlugin;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static io.effective.retrieval.tests.fixtures.ReceiptFixtures.write;
import static org.assertj.core.api.Assertions.assertThat;

class ReceiptAttributionTest {
    private static final String JAVA = "src/main/java/p/A.java";
    private static final String NOTES = "src/main/java/p/notes.txt";
    private static final String SOURCE = "package p; public class A { public void save() {} "
            + "public void write() { save(); } }";
    private static final String CALLER = "java.method:p.A#write()";
    private static final String CALLEE = "java.method:p.A#save()";
    private static final Map<String, Set<String>> EXCLUSIONS = Map.of(
            "annotation-entrypoint", Set.of(".java"), "jaxrs", Set.of(".java"));
    private final RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(
            new JavaSourceRetrievalPlugin(), new AnnotationEntrypointRetrievalPlugin(), new JaxrsRetrievalPlugin()));
    @TempDir
    Path root;

    private RetrievalStatus index(boolean full) {
        return ReceiptFixtures.index(root, full, factory);
    }

    private ReceiptSet current() {
        return ReceiptFixtures.receipts(root).orElseThrow();
    }

    private Map<String, Object> lookup(String name) {
        return SkipReceiptQuery.run(root, SkipReceiptQuery.Request.lookup(name));
    }

    private record Facts(Set<String> artifacts, Set<String> links) {}

    private Facts facts() throws IOException {
        var graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        var artifacts = new TreeSet<String>();
        var links = new TreeSet<String>();
        graph.artifacts().forEach(artifact -> artifacts.add(artifact.id()));
        graph.linksUnboundedScan().forEach(link -> links.add(link.id()));
        assertThat(artifacts).contains(CALLER, CALLEE);
        assertThat(graph.linksFrom(CALLER)).anySatisfy(link -> {
            assertThat(link.type()).isEqualTo("calls");
            assertThat(link.targetId()).isEqualTo(CALLEE);
            assertThat(links).contains(link.id());
        });
        return new Facts(artifacts, links);
    }

    private void prepare() throws IOException {
        write(root, JAVA, SOURCE);
        write(root, NOTES, SOURCE);
        index(true);
    }

    @Test
    void aRealEditRebuildsExclusionsWithoutChangingGraphIdentityOrSkipEligibility() throws IOException {
        prepare();
        assertThat(current().inputSuffixes()).isEqualTo(EXCLUSIONS);
        assertThat(current().inventory()).containsKeys(JAVA, NOTES);
        assertThat(current().inventory().get(NOTES).producedBy()).isEmpty();
        assertThat(current().inventory().get(JAVA).producedBy()).contains("java-source");
        var before = facts();
        var javaAnswer = lookup(JAVA);
        var notesAnswer = lookup(NOTES);
        assertThat(javaAnswer.toString()).contains("annotation-entrypoint", "jaxrs", "MATCH_UNKNOWN");
        assertThat(notesAnswer.toString()).doesNotContain("annotation-entrypoint", "jaxrs");
        write(root, JAVA, SOURCE + " // revision");
        assertThat(index(false).diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.INCREMENTAL_REINDEX);
        var incremental = current();
        assertThat(incremental.inputSuffixes()).isEqualTo(EXCLUSIONS);
        assertThat(facts()).isEqualTo(before);
        assertThat(lookup(JAVA)).isEqualTo(javaAnswer);
        assertThat(lookup(NOTES)).isEqualTo(notesAnswer);
        index(false);
        assertThat(current()).isEqualTo(incremental);
        index(true);
        assertThat(facts()).isEqualTo(before);
        assertThat(current()).isEqualTo(incremental);
        assertThat(lookup(JAVA)).isEqualTo(javaAnswer);
        assertThat(lookup(NOTES)).isEqualTo(notesAnswer);
    }

    @Test
    void renameAndDeletionCannotLeavePhantomAttribution() throws IOException {
        prepare();
        String renamed = "src/main/java/p/Note.java";
        Files.move(root.resolve(NOTES), root.resolve(renamed));
        Files.writeString(root.resolve(renamed), "package p; class Note {}");
        index(false);
        assertThat(lookup(NOTES)).containsEntry("status", "NOT_IN_SCOPE");
        assertThat(lookup(renamed).toString()).contains("MATCH_UNKNOWN", "jaxrs");
        var changed = current();
        index(true);
        assertThat(current()).isEqualTo(changed);
        Files.delete(root.resolve(renamed));
        index(false);
        assertThat(lookup(renamed)).isEqualTo(Map.of("status", "NOT_IN_SCOPE"));
        var deleted = current();
        index(true);
        assertThat(current()).isEqualTo(deleted);
    }

    @Test
    void aResolvedProfileDomainOverridesTheReceiptOnlyHint() throws IOException {
        prepare();
        write(root, "retrieval-profile.yml", "pluginSettings:\n  jaxrs:\n    filePatterns: ['*.txt']");
        index(false);
        assertThat(current().inputSuffixes()).isEqualTo(Map.of("annotation-entrypoint", Set.of(".java")));
        assertThat(current().inventory().get(NOTES).matchedBy()).contains("jaxrs");
        assertThat(lookup(NOTES).toString()).contains("jaxrs", "PROCESSED_EMPTY").doesNotContain("annotation-entrypoint");
        Files.delete(root.resolve("retrieval-profile.yml"));
        assertThat(lookup(NOTES).toString()).contains("jaxrs", "PROCESSED_EMPTY");
        index(true);
        assertThat(current().inputSuffixes()).isEqualTo(EXCLUSIONS);
        assertThat(lookup(NOTES).toString()).doesNotContain("jaxrs");
    }

    @Test
    void snapshotTransferRetainsExclusionsWithoutReadingTheDestinationSource(@TempDir Path exports) throws IOException {
        prepare();
        var saved = current();
        var expected = lookup(NOTES);
        Path bundle = exports.resolve("snapshot.bundle");
        var service = factory.create(root);
        try {
            service.loadStoredIndex(root);
            assertThat(service.exportSnapshot(bundle).freshness()).isNotEqualTo("FAILED");
        } finally {
            service.release();
        }
        Path target = Files.createDirectory(root.resolve("destination"));
        var importer = factory.create(target);
        try {
            assertThat(importer.importSnapshot(bundle, true).freshness()).isNotEqualTo("FAILED");
        } finally {
            importer.release();
        }
        assertThat(ReceiptFixtures.receipts(target)).contains(saved);
        assertThat(SkipReceiptQuery.run(target, SkipReceiptQuery.Request.lookup(NOTES))).isEqualTo(expected);
    }
}
