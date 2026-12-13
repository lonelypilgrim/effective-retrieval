package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 - a boundary record must never leak back into name resolution.
 *
 * <p>This is a hot-path constraint on the inheritance extractor, not a later audit. {@link
 * TypeResolver} answers "what project type does this name mean", and a boundary record is not a
 * project type: if one could be returned, the override ancestry walk would enqueue a node with no
 * methods and, worse, an in-tree supertype could lose to a boundary record carrying the same
 * qualified name.
 *
 * <p>It holds structurally rather than by a check - {@link JavaCallProjectIndex#from} indexes only
 * the five project type kinds - which is exactly why it needs a test: a structural guarantee with no
 * assertion behind it is one refactor away from being an assumption.
 */
class ExternalBoundaryResolverIsolationTest {

    @TempDir
    Path projectRoot;

    /**
     * The union as PRODUCTION assembles it: the extractor's artifacts plus the boundary records, run
     * through the platform's placeholder-shadowing rule. Applying that rule here is not decoration —
     * the producer mints a record for every qualifying name without asking what is in the project,
     * and the union filter is where a name this repository DOES declare is removed. A helper that
     * skipped it would be testing a graph the indexer never builds.
     */
    private List<Artifact> union() {
        return io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing.dropShadowedPlaceholders(
                ExternalBoundaryArtifactFactory.appendTo(
                        new JavaSourceArtifactExtractor().extract(projectRoot), "artifacts-1"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Artifact> withBoundaryRecords() throws IOException {
        write("src/main/java/com/acme/A.java", """
                package com.acme;
                import p.q.Ext;
                public class A implements Ext {
                    private Ext held;
                }
                """);
        return union();
    }

    private static Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> id.equals(a.id())).findFirst()
                .orElseThrow(() -> new AssertionError("no artifact " + id));
    }

    @Test
    void theProjectIndexNeverAdmitsABoundaryRecordAsAType() throws IOException {
        List<Artifact> artifacts = withBoundaryRecords();

        assertThat(artifacts).anyMatch(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()));
        assertThat(new TypeResolver(JavaCallProjectIndex.from(artifacts)).type("p.q.Ext"))
                .describedAs("an exact-FQN lookup must not find the boundary record")
                .isNull();
    }

    @Test
    void resolvingTheWrittenNameStillRefusesRatherThanReturningTheBoundaryRecord() throws IOException {
        List<Artifact> artifacts = withBoundaryRecords();
        TypeResolver resolver = new TypeResolver(JavaCallProjectIndex.from(artifacts));

        assertThat(resolver.resolve(byId(artifacts, "java.class:com.acme.A"), "Ext"))
                .describedAs("the resolver's refusal is what the boundary branch keys on; if the "
                        + "record resolved, the branch could never run")
                .isNull();
    }

    @Test
    void theSimpleNameIndexDoesNotListTheBoundaryRecordAsACandidate() throws IOException {
        List<Artifact> artifacts = withBoundaryRecords();

        assertThat(JavaCallProjectIndex.from(artifacts).typesBySimpleName("Ext"))
                .describedAs("a boundary candidate here would make an in-tree homonym look ambiguous")
                .isEmpty();
    }

    @Test
    void anInTreeTypeOfTheSameSimpleNameStillWinsWithABoundaryRecordPresent() throws IOException {
        write("src/main/java/com/acme/A.java", """
                package com.acme;
                import p.q.Ext;
                public class A implements Ext {}
                """);
        write("src/main/java/com/other/Ext.java", """
                package com.other;
                public interface Ext {}
                """);
        write("src/main/java/com/other/B.java", """
                package com.other;
                public class B implements Ext {}
                """);
        List<Artifact> artifacts = union();
        TypeResolver resolver = new TypeResolver(JavaCallProjectIndex.from(artifacts));

        assertThat(resolver.resolve(byId(artifacts, "java.class:com.other.B"), "Ext"))
                .isNotNull()
                .satisfies(resolution -> assertThat(resolution.target().id())
                        .isEqualTo("java.interface:com.other.Ext"));
    }
}
