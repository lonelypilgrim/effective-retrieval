package io.effective.retrieval.plugin.js;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ArrayList;
import java.util.List;

public class JavaScriptRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "javascript";
    static final String FILE_KIND = "js.file";
    static final String LINK_CALLS_ENDPOINT = "js.calls_endpoint";
    static final String LINK_IMPORTS = "js.imports";
    static final String DIAG_IMPORT_UNRESOLVED = "javascript.import_unresolved";
    /** FR-013: bound import_unresolved volume on large TS projects (matches java-source convention). */
    private static final int IMPORT_UNRESOLVED_SAMPLE_LIMIT = 10;

    // Feature 100: default filePatterns for javascript = the family of JS/TS extensions.
    private static final List<String> DEFAULT_FILE_PATTERNS =
            List.of("*.js", "*.mjs", "*.cjs", "*.jsx", "*.ts", "*.tsx");

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.2.0",
            List.of(), List.of(),
            List.of(FILE_KIND),
            List.of(LINK_CALLS_ENDPOINT, LINK_IMPORTS),
            List.of(
                    "javascript.no_roots_match",
                    "javascript.malformed_settings",
                    "javascript.unsafe_path",
                    "javascript.defaults_displaced",
                    "javascript.parse_failure",
                    "javascript.empty_file",
                    "javascript.file_too_large",
                    DIAG_IMPORT_UNRESOLVED,
                    // Feature 100 FR-013: redundant_setting when both filePatterns and extensions are set.
                    "javascript.redundant_setting",
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "javascript.unknown_setting"),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("javascript.file-extractor",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context.pathAwareAcceptor; the js.file artifact derives from each .js file's own
                    // content (imports/calls-endpoint are LINK extractors, re-link-all on the fast path).
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100 FR-007: self-describing config schema.
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            DEFAULT_FILE_PATTERNS,
                            "File name glob patterns for JavaScript/TypeScript files. Replaces the " +
                            "default when set. Wins over 'extensions' when both are configured (FR-006). " +
                            "CASE-INSENSITIVE."),
                    new PluginConfigKey("extensions", "list<string>",
                            DEFAULT_FILE_PATTERNS,
                            "Legacy extension list (e.g. [.js, .ts]). Use filePatterns instead. " +
                            "Diagnosed as redundant when filePatterns is also set."),
                    // Benchmark-caught (post-100 OpenMRS run): this key was read by the extractor
                    // but undeclared, so the new validator flagged real-world profiles.
                    new PluginConfigKey("maxFileSizeBytes", "integer",
                            JavaScriptFileExtractor.DEFAULT_MAX_FILE_SIZE_BYTES,
                            "Maximum JS/TS file size in bytes; larger files are skipped with " +
                            "javascript.file_too_large. Default 524288 (512 KiB).")));

    private final JavaScriptFileExtractor extractor = new JavaScriptFileExtractor();
    private final JavaScriptEndpointLinkExtractor endpointLinkExtractor = new JavaScriptEndpointLinkExtractor();
    private final JavaScriptImportLinkExtractor importLinkExtractor = new JavaScriptImportLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public String summarize(Artifact artifact) {
        if (!FILE_KIND.equals(artifact.kind())) return artifact.summary();
        int funcs = listSize(artifact, "functions");
        int classes = listSize(artifact, "classes");
        int ajax = listSize(artifact, "ajaxUrls");
        int sel = listSize(artifact, "jquerySelectors");
        int imports = listSize(artifact, "es6Imports");
        Object sizeBytesRaw = artifact.fields().get("sizeBytes");
        String sizeKB = sizeBytesRaw instanceof Number n
                ? " (" + (n.longValue() / 1024) + " KB)" : "";
        return "JS file: " + funcs + " function(s), " + classes + " class(es), " + ajax + " AJAX URL(s), "
                + sel + " jQuery selector(s), " + imports + " ES6 import(s) — "
                + artifact.name() + sizeKB;
    }

    private static int listSize(Artifact artifact, String key) {
        Object o = artifact.fields().get(key);
        return o instanceof java.util.List<?> l ? l.size() : 0;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            List<Artifact> artifacts = extractor.extract(
                    projectRoot, context.projectProfile(), context::emit,
                    context.pathAwareAcceptor(projectRoot));
            return artifacts == null ? List.of() : artifacts;
        });
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            List<Artifact> jsFiles = new ArrayList<>();
            for (Artifact a : context.artifacts()) {
                if (FILE_KIND.equals(a.kind())) jsFiles.add(a);
            }
            if (jsFiles.isEmpty()) return List.of();
            context.budgetDiagnostics(DIAG_IMPORT_UNRESOLVED, IMPORT_UNRESOLVED_SAMPLE_LIMIT);
            List<Link> links = new ArrayList<>();
            links.addAll(endpointLinkExtractor.extract(
                    jsFiles, context.artifacts(), context.projectProfile(), context::emit));
            links.addAll(importLinkExtractor.extract(jsFiles, context::emitBudgeted));
            return links;
        });
    }
}
