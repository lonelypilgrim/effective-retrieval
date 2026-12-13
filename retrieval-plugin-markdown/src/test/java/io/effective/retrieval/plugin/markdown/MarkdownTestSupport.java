package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Shared helpers for the markdown plugin tests: in-memory extract + link from raw content. */
final class MarkdownTestSupport {

    private MarkdownTestSupport() {
    }

    record Extracted(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
        Artifact byId(String id) {
            return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow(
                    () -> new AssertionError("no artifact with id " + id + " in "
                            + artifacts.stream().map(Artifact::id).toList()));
        }

        List<String> ids() {
            return artifacts.stream().map(Artifact::id).toList();
        }

        List<String> codes() {
            return diagnostics.stream().map(Diagnostic::code).toList();
        }
    }

    /** Extract one file's artifacts + diagnostics with default config. */
    static Extracted extract(String relativePath, String content) {
        return extract(relativePath, content, MarkdownConfig.defaults(List.of(), false, false));
    }

    static Extracted extract(String relativePath, String content, MarkdownConfig config) {
        MarkdownFileExtractor extractor = new MarkdownFileExtractor(config);
        List<Artifact> artifacts = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        Consumer<Diagnostic> sink = diagnostics::add;
        extractor.extractFromContent(relativePath, content.getBytes(StandardCharsets.UTF_8), sink,
                artifacts);
        return new Extracted(artifacts, diagnostics);
    }

    /** Extract multiple files into one snapshot, then return artifacts + diagnostics. */
    static Extracted extractAll(MarkdownConfig config, java.util.Map<String, String> files) {
        MarkdownFileExtractor extractor = new MarkdownFileExtractor(config);
        List<Artifact> artifacts = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        files.forEach((path, content) -> extractor.extractFromContent(path,
                content.getBytes(StandardCharsets.UTF_8), diagnostics::add, artifacts));
        return new Extracted(artifacts, diagnostics);
    }

    /** Run all three link extractors over a snapshot (contains + references + supersession). */
    static List<Link> allLinks(List<Artifact> artifacts, List<Diagnostic> sink) {
        List<Link> links = new ArrayList<>();
        links.addAll(ContainsLinker.extract(artifacts));
        links.addAll(new MarkdownReferenceResolver(MarkdownConfig.DEFAULT_REFERENCE_CAP)
                .extract(artifacts, sink::add));
        links.addAll(SupersessionLinker.extract(artifacts, sink::add));
        return links;
    }
}
