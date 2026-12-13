package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Shared fixture-extraction helpers for the javadoc plugin tests. */
final class JavadocTestSupport {

    static final Path MATRIX_ROOT = Path.of("src/test/resources/fixtures/javadoc-matrix");
    static final Path EDGE_ROOT = Path.of("src/test/resources/fixtures/javadoc-edge");

    private JavadocTestSupport() {
    }

    /** Extract artifacts from a fixture project root (one whose subtree contains apidocs/ or javadoc/). */
    static Extraction extract(Path projectRoot, List<String> roots) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        JavadocHtmlExtractor extractor = new JavadocHtmlExtractor(
                roots,
                JavadocRetrievalPlugin.DEFAULT_CLASS_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_METHOD_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_FILE_BYTE_CAP);
        List<Artifact> artifacts = extractor.extract(projectRoot, diagnostics::add, path -> true);
        return new Extraction(artifacts, diagnostics);
    }

    static Extraction extractMatrix() {
        return extract(MATRIX_ROOT, JavadocHtmlExtractor.DEFAULT_ROOTS);
    }

    /** All matrix artifacts: REAL java-source (over src/main/java) + javadoc (over apidocs). */
    static List<Artifact> matrixArtifactsWithJavaSource() {
        List<Artifact> all = new ArrayList<>();
        all.addAll(new JavaSourceArtifactExtractor().extract(MATRIX_ROOT));
        all.addAll(extractMatrix().artifacts());
        return all;
    }

    /** Run the link resolver over the combined matrix snapshot. */
    static LinkRun resolveMatrixLinks() {
        List<Artifact> artifacts = matrixArtifactsWithJavaSource();
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new JavadocLinkResolver(JavadocRetrievalPlugin.DEFAULT_REFERENCE_CAP)
                .extract(artifacts, diagnostics::add);
        return new LinkRun(artifacts, links, diagnostics);
    }

    record LinkRun(List<Artifact> artifacts, List<Link> links, List<Diagnostic> diagnostics) {

        List<String> linkIdsOfType(String type) {
            return links.stream().filter(l -> l.type().equals(type)).map(Link::id).sorted().toList();
        }

        long diagnosticCount(String code) {
            return diagnostics.stream().filter(d -> d.code().equals(code)).count();
        }
    }

    record Extraction(List<Artifact> artifacts, List<Diagnostic> diagnostics) {

        List<String> artifactIds() {
            return artifacts.stream().map(Artifact::id).sorted().toList();
        }

        List<String> idsOfKind(String kind) {
            return artifacts.stream().filter(a -> a.kind().equals(kind)).map(Artifact::id).sorted().toList();
        }

        Artifact byId(String id) {
            return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow(
                    () -> new AssertionError("no artifact " + id + " in " + artifactIds()));
        }

        long diagnosticCount(String code) {
            return diagnostics.stream().filter(d -> d.code().equals(code)).count();
        }
    }
}
