package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.sdk.PrunedDirectoryNames;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.parser.Parser;

/**
 * Feature 160 (research R0/R2, FR-017..022/FR-025) — discovers generated Javadoc HTML under the
 * auto-detected/configured roots (a bounded project-root name-walk pruning build/VCS dirs, accepting
 * only {@code *.html} files under a directory whose name matches a configured Javadoc root), reads
 * each with a per-file byte cap, parses with Jsoup position-tracking enabled, and delegates to the
 * section parser + artifact factory. Tolerant: every skip/partial path emits a namespaced
 * {@code javadoc.*} diagnostic, never a crash, never a silent drop. LOCAL files only — no network.
 */
final class JavadocHtmlExtractor {

    static final String PRODUCER = "javadoc";
    static final String GENERATION_ID = "artifacts-1";

    /** Default auto-detected Javadoc root directory names / paths. */
    static final List<String> DEFAULT_ROOTS = List.of("target/site/apidocs", "apidocs", "javadoc");


    private final List<String> roots;
    private final int classBodyCharCap;
    private final int methodBodyCharCap;
    private final long fileByteCap;
    private final JavadocArtifactFactory artifactFactory;

    JavadocHtmlExtractor(List<String> roots, int classBodyCharCap, int methodBodyCharCap, long fileByteCap) {
        this.roots = roots;
        this.classBodyCharCap = classBodyCharCap;
        this.methodBodyCharCap = methodBodyCharCap;
        this.fileByteCap = fileByteCap;
        this.artifactFactory = new JavadocArtifactFactory(classBodyCharCap, methodBodyCharCap);
    }

    List<Artifact> extract(Path projectRoot, Consumer<Diagnostic> sink, Predicate<String> accept) {
        Path base = projectRoot.toAbsolutePath().normalize();
        List<Path> files = discover(base, accept, sink);
        if (files.isEmpty()) {
            sink.accept(noRootsMatch());
            return List.of();
        }
        // Containment guard: a symlinked .html whose REAL target escapes the project root is rejected
        // (javadoc.unsafe_path) and never read — an additional defense beyond the path-aware acceptor,
        // which cannot see the symlink target. The root realpath is resolved once.
        Path rootReal = realPathOrNull(base);
        List<Artifact> artifacts = new ArrayList<>();
        for (Path file : files) {
            String relative = relativize(base, file);
            if (escapesProjectRoot(file, rootReal)) {
                sink.accept(unsafePath(relative));
                continue;
            }
            artifacts.addAll(extractFile(file, relative, sink));
        }
        return artifacts;
    }

    /** A file escapes the root when its real path is not under the root's real path. */
    private boolean escapesProjectRoot(Path file, Path rootReal) {
        if (rootReal == null) {
            return false; // cannot resolve the root real path — do not over-reject.
        }
        Path fileReal = realPathOrNull(file);
        if (fileReal == null) {
            return false; // unresolvable (e.g. broken symlink); the read path will emit parse_failure.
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

    /**
     * The byte/parse path for one file, visible for unit tests: parse the raw HTML content.
     */
    List<Artifact> extractFromContent(String relativePath, byte[] content, Consumer<Diagnostic> sink) {
        if (content.length > fileByteCap) {
            sink.accept(fileTooLarge(relativePath, content.length));
            return List.of();
        }
        Document doc;
        try {
            Parser parser = Parser.htmlParser().setTrackPosition(true);
            doc = Jsoup.parse(new String(content, StandardCharsets.UTF_8), "", parser);
        } catch (RuntimeException ex) {
            sink.accept(parseFailure(relativePath, ex.getMessage()));
            return List.of();
        }
        return toArtifacts(doc, relativePath, sink);
    }

    private List<Artifact> extractFile(Path file, String relativePath, Consumer<Diagnostic> sink) {
        long size;
        try {
            size = Files.size(file);
        } catch (IOException ex) {
            sink.accept(parseFailure(relativePath, "Failed to stat file: " + ex.getMessage()));
            return List.of();
        }
        if (size > fileByteCap) {
            sink.accept(fileTooLarge(relativePath, size));
            return List.of();
        }
        Document doc;
        try {
            Parser parser = Parser.htmlParser().setTrackPosition(true);
            doc = Jsoup.parse(file.toFile(), "UTF-8", "", parser);
        } catch (IOException | RuntimeException ex) {
            sink.accept(parseFailure(relativePath, ex.getMessage()));
            return List.of();
        }
        return toArtifacts(doc, relativePath, sink);
    }

    private List<Artifact> toArtifacts(Document doc, String relativePath, Consumer<Diagnostic> sink) {
        JavadocSectionParser.Outcome outcome = JavadocSectionParser.parse(doc);
        switch (outcome.status()) {
            case NON_JAVADOC_HTML:
                sink.accept(simple(JavadocDiagnosticCodes.NON_JAVADOC_HTML, relativePath,
                        "HTML in a Javadoc root is not a Javadoc class page (skipped).",
                        "No action: index/allclasses/frame/plain pages are not documentation artifacts."));
                return List.of();
            case UNRECOGNIZED_LAYOUT:
                sink.accept(simple(JavadocDiagnosticCodes.UNRECOGNIZED_LAYOUT, relativePath,
                        "Recognizable HTML but not a known JDK-11+ Javadoc layout (skipped).",
                        "Regenerate with a JDK 11+ javadoc, or add a parser for the legacy layout."));
                return List.of();
            case MISSING_CLASS_SECTION:
                sink.accept(simple(JavadocDiagnosticCodes.MISSING_CLASS_SECTION, relativePath,
                        "Javadoc class page has no class-description section (artifact emitted, empty body).",
                        "Verify the page was generated normally; the class doc body is empty."));
                break;
            case OK:
            default:
                break;
        }
        List<Artifact> artifacts = artifactFactory.build(outcome.page(), relativePath, sink);
        // Tolerant: an unparseable method anchor still yields an artifact + a WARN diagnostic.
        for (JavadocSectionParser.MethodSection method : outcome.page().methods()) {
            if (!method.parseable()) {
                sink.accept(unparseableAnchor(relativePath, method.anchorId()));
            }
        }
        return artifacts;
    }

    // ===== discovery =====

    private List<Path> discover(Path base, Predicate<String> accept, Consumer<Diagnostic> sink) {
        Set<Path> rootDirs = resolveRootDirs(base);
        List<Path> files = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Path rootDir : rootDirs) {
            for (Path file : walkHtml(rootDir)) {
                String relative = relativize(base, file);
                if (!seen.add(relative)) {
                    continue;
                }
                if (!accept.test(relative)) {
                    continue;
                }
                files.add(file);
            }
        }
        files.sort(Comparator.comparing(p -> relativize(base, p)));
        return files;
    }

    /**
     * Find directories under {@code base} that are Javadoc roots: either the exact configured relative
     * path (e.g. {@code target/site/apidocs}) OR any directory whose NAME matches a single-segment
     * configured root (e.g. {@code apidocs}/{@code javadoc}), discovered by a bounded pruned name-walk
     * for multi-module coverage.
     */
    private Set<Path> resolveRootDirs(Path base) {
        Set<Path> result = new LinkedHashSet<>();
        Set<String> nameRoots = new LinkedHashSet<>();
        for (String root : roots) {
            String normalized = root.replace('\\', '/');
            if (normalized.contains("/")) {
                Path exact = base.resolve(normalized).normalize();
                if (Files.isDirectory(exact)) {
                    result.add(exact);
                }
                // Also treat the LAST segment as a name root so multi-module modules/x/apidocs match.
                nameRoots.add(normalized.substring(normalized.lastIndexOf('/') + 1));
            } else {
                nameRoots.add(normalized);
            }
        }
        if (!nameRoots.isEmpty() && Files.isDirectory(base)) {
            try {
                Files.walkFileTree(base, new java.nio.file.SimpleFileVisitor<Path>() {
                    @Override
                    public java.nio.file.FileVisitResult preVisitDirectory(Path dir,
                            java.nio.file.attribute.BasicFileAttributes attrs) {
                        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                        if (!dir.equals(base) && PrunedDirectoryNames.isPruned(name)) {
                            // target/ is pruned, but target/site/apidocs is the canonical Maven root,
                            // so allow descending into a pruned dir if a configured exact path needs it.
                            if (!name.equals("target")) {
                                return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                            }
                        }
                        if (nameRoots.contains(name)) {
                            result.add(dir);
                        }
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException ex) {
                // Discovery is best-effort; an IO failure yields whatever roots were already found.
            }
        }
        return result;
    }

    private List<Path> walkHtml(Path rootDir) {
        if (!Files.isDirectory(rootDir)) {
            return List.of();
        }
        List<Path> files = new ArrayList<>();
        try {
            Files.walkFileTree(rootDir, new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(Path file,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    // Accept regular .html files AND symlinks that name a .html (the walk does not follow
                    // links, so a symlinked page surfaces here as a non-regular entry). Symlinks are then
                    // containment-checked in extract() and rejected with javadoc.unsafe_path if they escape.
                    boolean isHtmlName = file.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".html");
                    if (isHtmlName && (attrs.isRegularFile() || attrs.isSymbolicLink())) {
                        files.add(file);
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            return files;
        }
        return files;
    }

    // ===== diagnostics =====

    private Diagnostic simple(String code, String relativePath, String message, String action) {
        return new Diagnostic(code, JavadocDiagnosticCodes.severity(code), message,
                List.of(), relativePath, List.of(), action, GENERATION_ID, PRODUCER,
                Map.of("path", relativePath));
    }

    private Diagnostic parseFailure(String relativePath, String reason) {
        return new Diagnostic(JavadocDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                "Failed to parse Javadoc HTML " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify the file is readable, valid HTML; skipping.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private Diagnostic fileTooLarge(String relativePath, long observedSize) {
        return new Diagnostic(JavadocDiagnosticCodes.FILE_TOO_LARGE, DiagnosticSeverity.INFO,
                "Skipped Javadoc HTML " + relativePath + ": size " + observedSize + " exceeds cap "
                        + fileByteCap,
                List.of(), relativePath, List.of(),
                "Reduce file size or relocate; this file was not parsed.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "observedSize", observedSize, "cap", fileByteCap));
    }

    private Diagnostic unparseableAnchor(String relativePath, String anchorId) {
        return new Diagnostic(JavadocDiagnosticCodes.UNPARSEABLE_METHOD_ANCHOR, DiagnosticSeverity.WARN,
                "Method anchor '" + anchorId + "' in " + relativePath
                        + " is not parseable into name+params; captured best-effort (HEURISTIC).",
                List.of(), relativePath, List.of(),
                "No fabricated signature was minted; verify the generated anchor format.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath, "anchorId", anchorId));
    }

    private Diagnostic unsafePath(String relativePath) {
        return new Diagnostic(JavadocDiagnosticCodes.UNSAFE_PATH, DiagnosticSeverity.WARN,
                "Javadoc HTML " + relativePath + " resolves (via symlink) outside the project root; skipped.",
                List.of(), relativePath, List.of(),
                "Remove the symlink or point it inside the project root; this file was not read.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private Diagnostic noRootsMatch() {
        return new Diagnostic(JavadocDiagnosticCodes.NO_ROOTS_MATCH, DiagnosticSeverity.INFO,
                "Configured/auto-detected Javadoc roots matched zero Javadoc HTML files.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Generate Javadoc (e.g. mvn javadoc:javadoc) or set pluginSettings.javadoc.roots.",
                GENERATION_ID, PRODUCER, Map.of("roots", roots));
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
}
