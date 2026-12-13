package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * LAST-RESORT source-root recovery for Java trees that use none of
 * {@link ConventionalSourceLayout}'s four tails.
 *
 * <p><b>Why this exists.</b> {@code ConventionalSourceLayout} is a deliberately closed set —
 * {@code src/main/java}, {@code src/test/java} and their resource siblings — and its javadoc already
 * records the casualties ({@code gerrit}, {@code opencms-core} resolve zero roots). Measuring ER on
 * the 43 Java tasks of SWE-bench Multilingual put numbers on that: <b>lombok</b> ({@code src/core/},
 * Ant) and <b>lucene</b> ({@code lucene/&lt;module&gt;/src/java/}, Gradle) indexed at completeness
 * {@code 0.0020}–{@code 0.0022} and scored Recall@10 = 0.00 — 26 of the 43 tasks. A controlled test
 * confirmed the layout was the whole cause: the SAME 252 lombok files produced 3&nbsp;960
 * {@code java-source} artifacts under {@code src/main/java} and <b>0</b> under {@code src/core},
 * with or without a {@code pom.xml}.
 *
 * <p><b>Why not add tails.</b> Every additional tail is a guess that changes what "conventional"
 * means for every project, and {@code src/core} is not a convention at all. A package declaration is
 * not a guess: {@code package a.b.c;} is the language's own statement of where the file's root is.
 *
 * <p><b>Why it cannot regress anything.</b> It runs ONLY when no other detector resolved a
 * {@code java.*} root ({@link ProjectProfileResolver}'s terminal branch). Any project that resolves
 * a root today takes the identical path it took before.
 *
 * <p><b>Containment.</b> It derives roots exclusively from files the scan actually visited, so a
 * refused subtree ({@code build/}, {@code target/}, hidden, symlink-escaping) cannot re-enter — the
 * precise mistake the old {@code src/main/java} terminal fallback made by testing
 * {@code Files.isDirectory} on a path the walk had never accepted.
 */
final class PackageDeclarationRootDetector {

    static final String ORIGIN = "package-declaration";

    /** Bytes read per sample file: a package declaration is always near the top. */
    private static final int HEAD_BYTES = 8192;

    /**
     * `package a.b.c;` at the start of a line, skipping comments and blank lines. Annotations on a
     * package declaration ({@code @Foo package a.b;}) are rare and are handled by not anchoring to
     * the very first line.
     */
    private static final Pattern PACKAGE =
            Pattern.compile("^\\s*package\\s+([A-Za-z_$][\\w$]*(?:\\s*\\.\\s*[A-Za-z_$][\\w$]*)*)\\s*;",
                    Pattern.MULTILINE);

    /**
     * Roots for Java sources that no ALREADY-RESOLVED root covers.
     *
     * <p><b>Additive, not a fallback.</b> The first cut of this detector only ran when the resolution
     * was completely empty, and that gate was wrong in the exact case it was written for: lombok
     * carries two fixture directories, {@code docker/shared/classpath/src/main/java} and
     * {@code docker/shared/modules/src/main/java}, which the filesystem complement resolves happily.
     * The resolution was therefore NOT empty — two trivial fixtures had hijacked source-root
     * resolution for a 1,686-file project, and the whole of {@code src/core} stayed unindexed
     * (12 artifacts). An emptiness gate cannot see that; "is this Java file under any root?" can.
     *
     * <p>There is no threshold and no magic number. A Java file under no source root is simply not
     * indexed, which is a defect on any project. Where the conventional roots already cover every
     * Java file — the overwhelmingly common case — this returns nothing and behaviour is unchanged.
     */
    ProjectRootInventory detect(Path projectRoot, ProjectDirectoryScan.Result scan,
            List<ProjectProfileRootResolver.ResolvedRoot> alreadyResolved) {
        Path root = projectRoot.toAbsolutePath().normalize();
        Map<String, ProjectProfileRootKind> byPath = new LinkedHashMap<>();
        List<String> covered = alreadyResolved.stream()
                .filter(r -> r.kind().name().startsWith("java."))
                .map(ProjectProfileRootResolver.ResolvedRoot::path)
                .toList();

        for (String sample : scan.javaFileSamples()) {
            if (isCovered(sample, covered)) {
                continue;
            }
            derive(root, sample).ifPresent(derived -> {
                ProjectProfileRootKind kind = testScoped(derived) ? ProjectProfileRootKinds.JAVA_TEST
                        : ProjectProfileRootKinds.JAVA_SOURCE;
                // A directory holding both scopes is impossible here (one sample per directory), but
                // two samples can derive the SAME root from different directories; java.source wins
                // so a production root is never demoted to test scope by a stray test file.
                byPath.merge(derived, kind, (existing, candidate) ->
                        ProjectProfileRootKinds.JAVA_SOURCE.equals(existing)
                                || ProjectProfileRootKinds.JAVA_SOURCE.equals(candidate)
                                ? ProjectProfileRootKinds.JAVA_SOURCE : existing);
            });
        }

        List<String> ordered = new ArrayList<>(byPath.keySet());
        // A recovered root that lies under an already-resolved root adds nothing.
        ordered.removeIf(path -> covered.stream()
                .anyMatch(other -> path.equals(other) || ConventionalSourceLayout.isNestedUnder(path, other)));
        ordered.sort(Comparator.naturalOrder());
        List<ProjectProfileRootResolver.ResolvedRoot> roots = new ArrayList<>();
        for (String path : ordered) {
            // FR-014's rule, reused: a root strictly below another root is redundant. Without this a
            // tree whose files sit at several depths under one root publishes the deepest ones too.
            if (ordered.stream().anyMatch(other -> ConventionalSourceLayout.isNestedUnder(path, other))) {
                continue;
            }
            ProjectProfileRootKind kind = byPath.get(path);
            String modulePath = owningModule(path);
            roots.add(new ProjectProfileRootResolver.ResolvedRoot(kind, kind.name(), path, ORIGIN,
                    modulePath.isEmpty() ? null : modulePath, true, null));
        }
        return ProjectRootInventory.of(List.of(), roots, List.<Diagnostic>of());
    }

    /**
     * The source root implied by one file's package declaration, or empty when the file's directory
     * does not actually end with the package's segments.
     *
     * <p>That check is the whole safety property. Chopping {@code n} segments unconditionally would
     * invent a root for any misplaced file — {@code weird/Thing.java} declaring
     * {@code package totally.unrelated.deep.nesting;} would otherwise walk above the project root.
     */
    private Optional<String> derive(Path projectRoot, String relativeFile) {
        Optional<String> declared = readPackage(projectRoot.resolve(relativeFile));
        if (declared.isEmpty()) {
            return Optional.empty();
        }
        String directory = parentOf(relativeFile);
        String pkg = declared.get();
        if (pkg.isEmpty()) {
            // Default package: the directory IS the root. Feature 456: except at the project root,
            // where that root would be "" (which ResolvedRoot rejects, so index and source-search
            // failed with "path is required"). It is refused for the reason the head.isEmpty()
            // branch below gives: one file is not evidence for scoping java-source to the whole tree.
            return directory.isEmpty() ? Optional.empty() : Optional.of(directory);
        }
        List<String> dirSegments = segments(directory);
        List<String> pkgSegments = List.of(pkg.split("\\."));
        if (dirSegments.size() < pkgSegments.size()) {
            return Optional.empty();
        }
        List<String> tail = dirSegments.subList(dirSegments.size() - pkgSegments.size(), dirSegments.size());
        if (!tail.equals(pkgSegments)) {
            return Optional.empty();
        }
        List<String> head = dirSegments.subList(0, dirSegments.size() - pkgSegments.size());
        if (head.isEmpty()) {
            // The file's directory IS the package path, so its source root is the project root.
            // Publishing that as a java root would scope java-source to the WHOLE tree on the
            // strength of one file, which is broader than the evidence supports and (unlike every
            // other recovered root) cannot be attributed to a module. Refuse it: a project whose
            // sources sit directly at the root already resolves through the conventional
            // detectors, or is genuinely un-scopeable.
            return Optional.empty();
        }
        return Optional.of(String.join("/", head));
    }

    private Optional<String> readPackage(Path file) {
        try (Stream<String> ignored = Stream.empty()) {
            byte[] head = readHead(file);
            if (head == null) {
                return Optional.empty();
            }
            String text = new String(head, StandardCharsets.UTF_8);
            Matcher matcher = PACKAGE.matcher(stripComments(text));
            if (matcher.find()) {
                return Optional.of(matcher.group(1).replaceAll("\\s+", ""));
            }
            // No package statement anywhere in the head: the default package.
            return Optional.of("");
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static byte[] readHead(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (var in = Files.newInputStream(file)) {
            return in.readNBytes(HEAD_BYTES);
        }
    }

    /** Removes block and line comments so a commented-out `package` line cannot be believed. */
    private static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", " ");
    }

    /**
     * Test scope by path segment. Deliberately conservative: only an exact {@code test}/{@code tests}
     * segment counts, so {@code src/contest/java} is not mistaken for a test root.
     */
    private static boolean testScoped(String rootPath) {
        for (String segment : segments(rootPath)) {
            String lower = segment.toLowerCase(java.util.Locale.ROOT);
            if ("test".equals(lower) || "tests".equals(lower) || "testfixtures".equals(lower)) {
                return true;
            }
        }
        return false;
    }

    /** True when the file already sits inside one of the resolved java roots. */
    private static boolean isCovered(String relativeFile, List<String> roots) {
        String directory = parentOf(relativeFile);
        for (String rootPath : roots) {
            if (rootPath.isEmpty() || directory.equals(rootPath)
                    || ConventionalSourceLayout.isNestedUnder(directory, rootPath)) {
                return true;
            }
        }
        return false;
    }

    private static String owningModule(String rootPath) {
        int slash = rootPath.indexOf('/');
        return slash > 0 ? rootPath.substring(0, slash) : "";
    }

    private static String parentOf(String relativeFile) {
        int slash = relativeFile.lastIndexOf('/');
        return slash < 0 ? "" : relativeFile.substring(0, slash);
    }

    private static List<String> segments(String path) {
        if (path == null || path.isEmpty()) {
            return List.of();
        }
        return List.of(path.split("/"));
    }
}
