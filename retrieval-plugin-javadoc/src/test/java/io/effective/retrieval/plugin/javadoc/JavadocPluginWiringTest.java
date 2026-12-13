package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import org.junit.jupiter.api.Test;

/**
 * Plugin-surface coverage (FR-006/FR-026): deterministic summarize() one-liners for both kinds, and the
 * searchableText composition so single-field search finds an artifact by name, FQN, and body terms.
 */
class JavadocPluginWiringTest {

    private final JavadocRetrievalPlugin plugin = new JavadocRetrievalPlugin();

    @Test
    void summarizeClassProducesDeterministicOneLiner() {
        Artifact api = JavadocTestSupport.extractMatrix().byId("javadoc.class:org.example.matrix.Api");
        String summary = plugin.summarize(api);
        assertThat(summary).startsWith("Javadoc class org.example.matrix.Api");
        assertThat(summary).contains("matrix API surface");
    }

    @Test
    void summarizeMethodProducesDeterministicOneLiner() {
        Artifact greet = JavadocTestSupport.extractMatrix()
                .byId("javadoc.method:org.example.matrix.Api#greet(String)");
        String summary = plugin.summarize(greet);
        assertThat(summary).startsWith("Javadoc method org.example.matrix.Api#greet(String)");
        assertThat(summary).contains("Imported-simple-name row");
    }

    @Test
    void searchableTextCarriesIdNameFqnAndBodyTerms() {
        Artifact greet = JavadocTestSupport.extractMatrix()
                .byId("javadoc.method:org.example.matrix.Api#greet(String)");
        assertThat(greet.searchableText())
                .contains("javadoc.method:org.example.matrix.Api#greet(String)")
                .contains("greet")
                .contains("org.example.matrix.Api#greet(String)")
                .contains("String param");
    }

    @Test
    void summarizeOfAnUnknownKindFallsBackToTheArtifactSummaryExactly() {
        // A non-javadoc artifact hits the default branch and returns its OWN summary() verbatim.
        var e = new io.effective.retrieval.core.api.model.Evidence(
                "java", "src/p/Foo.java", 1, 1, "", "r",
                io.effective.retrieval.core.api.model.Confidence.EXACT);
        Artifact javaClass = new Artifact("java.class:p.Foo", "java.class", "root", "Foo", "p.Foo",
                "Java class p.Foo summary", "t", "src/p/Foo.java", java.util.Map.of(), "java", "g",
                java.util.List.of(e));
        assertThat(plugin.summarize(javaClass)).isEqualTo("Java class p.Foo summary");
    }
}
