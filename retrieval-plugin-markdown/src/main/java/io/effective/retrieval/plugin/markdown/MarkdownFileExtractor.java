package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.core.api.plugin.sdk.PrunedDirectoryNames;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Feature 161 (FR-001/FR-016/FR-017/FR-023/FR-028) — discovers Markdown files under the configured/
 * auto-detected docs roots (a bounded project-root walk), reads each VERBATIM (no line-ending
 * normalization), applies the byte cap + symlink guard, parses → classifies → applies the two exclusion
 * timings ({@code exclude:true} = pre-parse skip; archived/rejected = post-classify pre-build skip),
 * then builds {@code doc.file}/{@code doc.section} artifacts + {@code doc.contains} links. Tolerant:
 * every skip emits a namespaced {@code markdown.*} diagnostic. LOCAL files only — no network.
 */
final class MarkdownFileExtractor {


    private final MarkdownConfig config;
    private final MarkdownArtifactFactory factory;
    private final FilePatternSelector filePatterns;

    MarkdownFileExtractor(MarkdownConfig config) {
        this.config = config;
        this.factory = new MarkdownArtifactFactory(config.sectionBodyCharCap, config.fileBodyCharCap,
                config.referenceCap);
        FilePatternSelector selector;
        try {
            selector = FilePatternSelector.defaultOf(config.filePatterns);
        } catch (RuntimeException ex) {
            selector = FilePatternSelector.defaultOf(MarkdownConfig.DEFAULT_FILE_PATTERNS);
        }
        this.filePatterns = selector;
    }

    /** Test convenience: a walk's artifacts + the diagnostics it emitted. */
    record Walk(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
    }

    List<Artifact> extract(Path projectRoot, Consumer<Diagnostic> sink, Predicate<String> accept) {
        Path base = projectRoot.toAbsolutePath().normalize();
        List<Path> markdownFiles = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();

        for (String root : config.docsRoots) {
            Path resolved = base.resolve(root.replace('\\', '/')).normalize();
            if (Files.isRegularFile(resolved)) {
                String relative = relativize(base, resolved);
                if (filePatterns.matches(resolved.getFileName().toString())
                        && accept.test(relative) && seen.add(relative)) {
                    markdownFiles.add(resolved);
                }
            } else if (Files.isDirectory(resolved)) {
                walkDir(base, resolved, markdownFiles, seen, accept, sink);
            }
        }

        markdownFiles.sort(Comparator.comparing(p -> relativize(base, p)));

        Path rootReal = realPathOrNull(base);
        List<Artifact> artifacts = new ArrayList<>();
        for (Path file : markdownFiles) {
            String relative = relativize(base, file);
            if (escapesProjectRoot(file, rootReal)) {
                sink.accept(unsafePath(relative));
                continue;
            }
            extractFile(file, relative, sink, artifacts);
        }
        return artifacts;
    }

    private void walkDir(Path base, Path dir, List<Path> markdownFiles, LinkedHashSet<String> seen,
            Predicate<String> accept, Consumer<Diagnostic> sink) {
        try {
            Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path d,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    String name = d.getFileName() == null ? "" : d.getFileName().toString();
                    if (!d.equals(dir) && PrunedDirectoryNames.isPruned(name)) {
                        return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path file,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    String relative = relativize(base, file);
                    boolean isMarkdown = filePatterns.matches(file.getFileName().toString());
                    if (isMarkdown && (attrs.isRegularFile() || attrs.isSymbolicLink())) {
                        if (accept.test(relative) && seen.add(relative)) {
                            markdownFiles.add(file);
                        }
                    } else if (!isMarkdown && attrs.isRegularFile()) {
                        // A non-Markdown file inside a configured docs root (INFO only).
                        sink.accept(nonMarkdownFile(relative));
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            // best-effort
        }
    }

    void extractFile(Path file, String relativePath, Consumer<Diagnostic> sink,
            List<Artifact> artifacts) {
        long size;
        try {
            size = Files.size(file);
        } catch (IOException ex) {
            return;
        }
        if (size > config.fileByteCap) {
            sink.accept(fileTooLarge(relativePath, size));
            return;
        }
        byte[] content;
        try {
            content = Files.readAllBytes(file);
        } catch (IOException ex) {
            return;
        }
        extractFromContent(relativePath, content, sink, artifacts);
    }

    /** The parse path for one file, visible to unit tests: parse the raw (verbatim) content. */
    void extractFromContent(String relativePath, byte[] content, Consumer<Diagnostic> sink,
            List<Artifact> artifacts) {
        if (content.length > config.fileByteCap) {
            sink.accept(fileTooLarge(relativePath, content.length));
            return;
        }
        // Exclusion timing 1: exclude:true path rule = TRUE pre-parse skip (never parsed).
        if (matchesExcludeRule(relativePath)) {
            sink.accept(excluded(relativePath, "exclude_rule"));
            return;
        }
        // Read VERBATIM (no line-ending normalization); the IDENTICAL String drives flexmark + the
        // offset→line map.
        String source = new String(content, StandardCharsets.UTF_8);
        MarkdownDocumentParser.ParsedDocument parsed = MarkdownDocumentParser.parse(source);
        if (parsed.frontmatterMalformed()) {
            sink.accept(frontmatterMalformed(relativePath));
        }

        String body = bodyText(parsed.blocks());
        // The ADR ## Status scan needs the RAW markdown (heading markers intact), so pass the verbatim
        // source for that layer; the flattened body is used for the doc.* artifact bodies.
        DocMetadata metadata = DocClassifier.classify(relativePath, parsed.frontmatter(), source,
                config.rules, config.defaultDocKind, config.defaultDocStatus);

        // Unknown-vocabulary diagnostics (literal frontmatter kept on the artifact regardless).
        String fmType = parsed.frontmatter().get("type");
        if (fmType != null && !fmType.isBlank() && !DocKind.isKnown(fmType)
                && metadata.kindLiteral().equals(fmType.trim())) {
            sink.accept(unknownKind(relativePath, fmType.trim()));
        }
        String fmStatus = parsed.frontmatter().get("status");
        if (fmStatus != null && !fmStatus.isBlank() && !DocStatus.isKnown(fmStatus)
                && metadata.statusLiteral().equals(fmStatus.trim())) {
            sink.accept(unknownStatus(relativePath, fmStatus.trim()));
        }

        // Exclusion timing 2: archived/rejected (when not included) = post-classify, pre-build skip.
        if (!config.includeArchived && metadata.status() == DocStatus.ARCHIVED) {
            sink.accept(excluded(relativePath, "archived"));
            return;
        }
        if (!config.includeRejected && metadata.status() == DocStatus.REJECTED) {
            sink.accept(excluded(relativePath, "rejected"));
            return;
        }

        // Chunk → build.
        HeadingSlugger slugger = new HeadingSlugger();
        List<DocSectionChunker.Section> sections = DocSectionChunker.chunk(parsed.blocks(),
                config.maxHeadingDepth, slugger, base -> sink.accept(duplicateHeadingSlug(relativePath, base)));
        MarkdownArtifactFactory.FileArtifacts built = factory.build(relativePath, body, sections,
                metadata, sink);
        artifacts.addAll(built.all());
    }

    private boolean matchesExcludeRule(String relativePath) {
        for (DocRule rule : config.rules) {
            if (rule.matches(relativePath)) {
                return rule.exclude();
            }
        }
        return false;
    }

    private static String bodyText(List<MarkdownDocumentParser.Block> blocks) {
        StringBuilder sb = new StringBuilder();
        for (MarkdownDocumentParser.Block block : blocks) {
            String text = block.isHeading() ? block.headingText() : block.text();
            if (text == null || text.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(text.strip());
        }
        return sb.toString();
    }

    private boolean escapesProjectRoot(Path file, Path rootReal) {
        if (rootReal == null) {
            return false;
        }
        Path fileReal = realPathOrNull(file);
        if (fileReal == null) {
            return false;
        }
        return !fileReal.startsWith(rootReal);
    }

    private static Path realPathOrNull(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException ex) {
            return null;
        }
    }

    private static String relativize(Path projectRoot, Path file) {
        try {
            return projectRoot.toAbsolutePath().normalize()
                    .relativize(file.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (IllegalArgumentException ex) {
            return file.toString().replace('\\', '/');
        }
    }

    // ===== diagnostics =====

    private static Diagnostic simple(String code, String relativePath, String message, String action) {
        return new Diagnostic(code, MarkdownDiagnosticCodes.severity(code), message, List.of(),
                relativePath, List.of(), action, MarkdownNames.ARTIFACT_GENERATION_ID,
                MarkdownDiagnosticCodes.PRODUCER, Map.of("path", relativePath));
    }

    private static Diagnostic excluded(String relativePath, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativePath);
        details.put("reason", reason);
        return new Diagnostic(MarkdownDiagnosticCodes.EXCLUDED, DiagnosticSeverity.INFO,
                "Markdown file " + relativePath + " skipped at walk time (" + reason + ").",
                List.of(), relativePath, List.of(),
                "Adjust pluginSettings.markdown rules / includeArchived / includeRejected to index it.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static Diagnostic frontmatterMalformed(String relativePath) {
        return simple(MarkdownDiagnosticCodes.FRONTMATTER_MALFORMED, relativePath,
                "Frontmatter in " + relativePath + " is malformed/empty; treated as no frontmatter.",
                "Fix the YAML frontmatter block (terminated ---, a key:value map).");
    }

    private static Diagnostic unknownKind(String relativePath, String value) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativePath);
        details.put("value", value);
        return new Diagnostic(MarkdownDiagnosticCodes.UNKNOWN_KIND, DiagnosticSeverity.INFO,
                "Frontmatter type '" + value + "' in " + relativePath
                        + " is not a recognized docKind; kept as-is, trust derived conservatively.",
                List.of(), relativePath, List.of(),
                "Use one of the recognized docKinds, or accept the conservative INFORMATIONAL floor.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static Diagnostic unknownStatus(String relativePath, String value) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativePath);
        details.put("value", value);
        return new Diagnostic(MarkdownDiagnosticCodes.UNKNOWN_STATUS, DiagnosticSeverity.INFO,
                "Frontmatter status '" + value + "' in " + relativePath
                        + " is not a recognized docStatus; kept as-is, treated as active for derivation.",
                List.of(), relativePath, List.of(),
                "Use one of the recognized docStatuses, or accept the conservative derivation.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static Diagnostic duplicateHeadingSlug(String relativePath, String baseSlug) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativePath);
        details.put("baseSlug", baseSlug);
        return new Diagnostic(MarkdownDiagnosticCodes.DUPLICATE_HEADING_SLUG, DiagnosticSeverity.INFO,
                "Heading slug '" + baseSlug + "' collides within " + relativePath
                        + "; disambiguated with a numeric suffix.",
                List.of(), relativePath, List.of(),
                "Rename the duplicate heading if a stable distinct slug is needed.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static Diagnostic nonMarkdownFile(String relativePath) {
        return simple(MarkdownDiagnosticCodes.NON_MARKDOWN_FILE, relativePath,
                "Non-Markdown file " + relativePath + " sits inside a configured docs root; skipped.",
                "No action: only Markdown files are indexed as documentation artifacts.");
    }

    private Diagnostic fileTooLarge(String relativePath, long observedSize) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativePath);
        details.put("observedSize", observedSize);
        details.put("cap", config.fileByteCap);
        return new Diagnostic(MarkdownDiagnosticCodes.FILE_TOO_LARGE, DiagnosticSeverity.INFO,
                "Skipped Markdown " + relativePath + ": size " + observedSize + " exceeds cap "
                        + config.fileByteCap,
                List.of(), relativePath, List.of(),
                "Reduce file size or relocate; this file was not parsed.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static Diagnostic unsafePath(String relativePath) {
        return simple(MarkdownDiagnosticCodes.UNSAFE_PATH, relativePath,
                "Markdown file " + relativePath + " resolves (via symlink) outside the project root; skipped.",
                "Remove the symlink or point it inside the project root; this file was not read.");
    }
}
