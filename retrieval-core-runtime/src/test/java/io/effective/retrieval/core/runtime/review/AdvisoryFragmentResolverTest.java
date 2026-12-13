package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.review.FragmentsSection;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 218 (RC3.1): DISK-BACKED end-to-end test of the REAL body resolver
 * ({@link AssembleReviewContextService#bodyResolver}) + the core {@code SourceFragmentService} driving the
 * selector — the seam the stub-resolver tests cannot reach. Pins SC-001 (fragment text == exact source
 * slice), the critique-C1 fix (a no-location artifact → resolve-failure DIAGNOSTIC, not a budget omission),
 * and the critique-C2 fix (a method with a &gt;200-char line is still INCLUDED, not dropped).
 */
class AdvisoryFragmentResolverTest {

    @TempDir
    Path projectRoot;

    @Test
    void realResolverYieldsExactSliceSkipsNoLocationAndKeepsLongLineBodies() throws IOException {
        String bigLine = "x".repeat(230); // >200 chars → the reader elides it but the body is still returned
        write("src/Foo.java",
                "package p;\n"          // 1
                        + "  int a = 1;\n"     // 2
                        + "  int b = 2;\n"     // 3
                        + "  int c = 3;\n"     // 4
                        + bigLine + "\n");     // 5

        Artifact small = artifact("java.method:p.Foo#small", "src/Foo.java", 2, 4);
        Artifact longLine = artifact("java.method:p.Foo#longLine", "src/Foo.java", 5, 5);
        Map<String, Artifact> index = Map.of(small.id(), small, longLine.id(), longLine);
        Function<String, Optional<Artifact>> lookup = id -> Optional.ofNullable(index.get(id));

        Function<String, Optional<FragmentResult>> resolver =
                AssembleReviewContextService.bodyResolver(projectRoot, lookup);
        List<ReviewDiagnostic> diagnostics = new ArrayList<>();

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of(small.id(), longLine.id(), "java.method:p.Foo#missing"),
                List.of(), 1_000_000, 1_000_000, resolver, diagnostics::add);

        // small + longLine resolved; missing is a resolve failure (NOT a budget omission).
        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo)
                .containsExactly("java.method:p.Foo#small", "java.method:p.Foo#longLine");
        assertThat(section.omittedCount()).isEqualTo(0);
        assertThat(section.truncated()).isFalse();

        // SC-001: exact slice text for lines 2-4.
        ReviewFragment small0 = section.fragments().get(0);
        assertThat(small0.text()).isEqualTo("  int a = 1;\n  int b = 2;\n  int c = 3;");
        assertThat(small0.lines()).isEqualTo("2-4");
        assertThat(small0.path()).isEqualTo("src/Foo.java");
        assertThat(small0.language()).isEqualTo("java");
        assertThat(small0.fragmentId()).isEqualTo("frag:java.method:p.Foo#small:2-4");

        // C2: the >200-char-line method body is INCLUDED (reader elided the long line but did not drop it).
        ReviewFragment long1 = section.fragments().get(1);
        assertThat(long1.text()).isNotEmpty();
        assertThat(long1.text()).contains("…"); // the elision marker, proving inclusion despite truncation

        // C1: the no-location/missing artifact is reported as a diagnostic, not counted against the budget.
        assertThat(diagnostics).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("fragments.unresolved");
            assertThat(d.message()).contains("missing");
        });
    }

    @Test
    void noProjectRootResolvesNothing() {
        Function<String, Optional<FragmentResult>> resolver =
                AssembleReviewContextService.bodyResolver(null, id -> Optional.empty());
        assertThat(resolver.apply("java.method:p.Foo#small")).isEmpty();
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static Artifact artifact(String id, String sourcePath, Integer lineStart, Integer lineEnd) {
        Evidence ev = new Evidence("test-plugin", sourcePath, lineStart, lineEnd, null, "test evidence",
                Confidence.EXACT);
        String sourceLocation = sourcePath + ":L" + lineStart + "-L" + lineEnd;
        return new Artifact(id, id.split(":")[0], "root", id.split(":")[1], id, "test artifact",
                "searchable", sourceLocation, Map.of(), "test-plugin", "gen-test-1", List.of(ev));
    }
}
