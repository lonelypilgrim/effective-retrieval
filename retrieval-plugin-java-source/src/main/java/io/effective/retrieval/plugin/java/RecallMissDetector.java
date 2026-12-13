package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 241 (T025/FR-013): the typed-recall-miss detector. When a {@code .java} file FAILS to parse
 * (the recall-loss case — e.g. a language-level gap) but a lightweight text scan shows it declares a
 * top-level type, emit an actionable {@code java.recall.typed-miss} WARN keyed by the declared FQN with
 * the source path and a "raise java-parse.languageLevel or fix syntax" hint.
 *
 * <p>Detection is tied to parse FAILURE, NOT to a lexical-vs-typed index diff: successfully-parsed
 * enums/records/annotations/{@code package-info} emit their artifacts and never reach this path, so they
 * cannot produce a false positive. The caller invokes this ONLY after a parse failure.
 */
final class RecallMissDetector {

    static final String CODE = "java.recall.typed-miss";
    private static final String PRODUCER = "java-source";

    // Strip line/block comments cheaply before scanning so a commented-out declaration is ignored.
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern PACKAGE = Pattern.compile("\\bpackage\\s+([\\w.]+)\\s*;");
    // A top-level type declaration keyword followed by a name. Anchored on a word boundary (not a line
    // start) so a single-line "package p; class X {}" is recognized; the modifier prefix is optional.
    private static final Pattern TOP_LEVEL_TYPE = Pattern.compile(
            "\\b(?:class|interface|enum|record|@\\s*interface)\\s+([A-Za-z_$][\\w$]*)");

    private RecallMissDetector() {
    }

    static void detect(Path projectRoot, Path file, Consumer<Diagnostic> sink, String generationId) {
        scan(file).ifPresent(fqn -> {
            String sourcePath = JavaSourceRootResolver.relativize(projectRoot, file);
            sink.accept(new Diagnostic(CODE, DiagnosticSeverity.WARN,
                    "Java type '" + fqn + "' declared in " + sourcePath + " was not typed-indexed because the "
                            + "file failed to parse; it is recoverable only through lexical search.",
                    List.of(), sourcePath, List.of(),
                    "Raise java-parse.languageLevel or fix syntax.",
                    generationId, PRODUCER,
                    Map.of("fqn", fqn, "sourcePath", sourcePath)));
        });
    }

    /** Returns the FQN of the first declared top-level type, or empty when none is found. */
    static Optional<String> scan(Path file) {
        String source;
        try {
            source = Files.readString(file);
        } catch (IOException ex) {
            return Optional.empty();
        }
        return scanSource(source, file);
    }

    static Optional<String> scanSource(String rawSource, Path file) {
        String source = LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(rawSource).replaceAll(" ")).replaceAll(" ");
        // package-info.java declares no type — never a typed-miss.
        if (file != null && file.getFileName() != null
                && "package-info.java".equals(file.getFileName().toString())) {
            return Optional.empty();
        }
        Matcher type = TOP_LEVEL_TYPE.matcher(source);
        if (!type.find()) {
            return Optional.empty();
        }
        String simpleName = type.group(1);
        Matcher pkg = PACKAGE.matcher(source);
        String fqn = pkg.find() ? pkg.group(1) + "." + simpleName : simpleName;
        return Optional.of(fqn);
    }
}
