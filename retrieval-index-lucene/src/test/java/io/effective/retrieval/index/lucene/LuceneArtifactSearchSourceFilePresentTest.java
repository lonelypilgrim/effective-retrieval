package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 507 (Amendment A1.1, final diff gate Opus r3): {@code sourceFilePresent} is a whole path or a whole
 * trailing path segment, matched literally. A partial segment must not count, or a mistyped class whose name
 * ends another file's name would lose its honest negative.
 */
class LuceneArtifactSearchSourceFilePresentTest {

    private LuceneArtifactSearch search;

    @BeforeEach
    void indexTwoFiles() {
        search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.acme.order.SubmitOrderAction", "java.class", "orders",
                        "SubmitOrderAction", "com.acme.order.SubmitOrderAction", "submit",
                        "src/main/java/com/acme/order/SubmitOrderAction.java"),
                artifact("doc.file:docs/a?b*.md", "doc.file", "docs", "a?b*.md", "a?b*.md", "odd",
                        "docs/a?b*.md")),
                "generation-507-source-file");
    }

    @Test
    void aWholePathOrAWholeTrailingSegmentIsPresent() {
        assertThat(search.sourceFilePresent("src/main/java/com/acme/order/SubmitOrderAction.java")).isTrue();
        assertThat(search.sourceFilePresent("com/acme/order/SubmitOrderAction.java")).isTrue();
        assertThat(search.sourceFilePresent("SubmitOrderAction.java")).isTrue();
    }

    @Test
    void aPartialSegmentOrAnotherNameIsAbsent() {
        assertThat(search.sourceFilePresent("Action.java")).as("partial trailing segment").isFalse();
        assertThat(search.sourceFilePresent("SubmitOrderActio")).as("prefix of the file name").isFalse();
        assertThat(search.sourceFilePresent("SubmitOrderAction")).as("the class name, no extension").isFalse();
        assertThat(search.sourceFilePresent("ain/java/com/acme/order/SubmitOrderAction.java")).isFalse();
    }

    @Test
    void wildcardCharactersInTheNameMatchOnlyLiterally() {
        assertThat(search.sourceFilePresent("a?b*.md")).isTrue();
        assertThat(search.sourceFilePresent("axb*.md")).as("? is not a wildcard").isFalse();
        assertThat(search.sourceFilePresent("a?bzz.md")).as("* is not a wildcard").isFalse();
        assertThat(search.sourceFilePresent("*.java")).as("a bare * matches nothing literal").isFalse();
    }

    @Test
    void nullBlankAndAnUnopenedIndexAnswerFalse() {
        assertThat(search.sourceFilePresent(null)).isFalse();
        assertThat(search.sourceFilePresent("  ")).isFalse();
        assertThat(new LuceneArtifactSearch().sourceFilePresent("SubmitOrderAction.java")).isFalse();
    }
}
