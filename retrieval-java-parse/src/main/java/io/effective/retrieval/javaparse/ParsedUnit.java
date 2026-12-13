package io.effective.retrieval.javaparse;

import com.github.javaparser.Problem;
import com.github.javaparser.ast.CompilationUnit;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Feature 241 (data-model): the result of parsing one Java source file through the seam.
 *
 * <p>On success {@link #compilationUnit()} is present and {@link #success()} is {@code true}. On
 * failure {@link #success()} is {@code false}, the compilation unit is absent, and {@link #problems()}
 * carries the backend's parse problems — the CALLER then emits its existing {@code PARSE_FAILURE}
 * diagnostic (unchanged code/shape), so routing through the seam does not alter the failure contract.
 */
public final class ParsedUnit {

    private final Path sourcePath;
    private final CompilationUnit compilationUnit;
    private final boolean success;
    private final List<Problem> problems;
    private final boolean skippedTooLarge;

    private ParsedUnit(Path sourcePath, CompilationUnit compilationUnit, boolean success,
            List<Problem> problems, boolean skippedTooLarge) {
        this.sourcePath = sourcePath;
        this.compilationUnit = compilationUnit;
        this.success = success;
        this.problems = List.copyOf(problems == null ? List.of() : problems);
        this.skippedTooLarge = skippedTooLarge;
    }

    public static ParsedUnit success(Path sourcePath, CompilationUnit compilationUnit) {
        return new ParsedUnit(sourcePath, compilationUnit, true, List.of(), false);
    }

    public static ParsedUnit failure(Path sourcePath, List<Problem> problems) {
        return new ParsedUnit(sourcePath, null, false, problems, false);
    }

    /**
     * File was not parsed because it reached the run's parse-size cap
     * ({@code java-parse.parseMaxFileBytes}, read from {@code ParseContext}; the constant
     * {@link ParseService#PARSE_SKIP_MIN_BYTES} is only the DEFAULT).
     */
    public static ParsedUnit tooLarge(Path sourcePath) {
        return new ParsedUnit(sourcePath, null, false, List.of(), true);
    }

    public Path sourcePath() {
        return sourcePath;
    }

    public boolean success() {
        return success;
    }

    /** The parsed compilation unit, present iff {@link #success()}. */
    public Optional<CompilationUnit> compilationUnit() {
        return Optional.ofNullable(compilationUnit);
    }

    /** Backend parse problems (empty on success). */
    public List<Problem> problems() {
        return problems;
    }

    /**
     * {@code true} when the seam refused to parse because the file exceeded
     * the run's configured parse-size cap. Callers should skip the file without emitting a syntax
     * {@code PARSE_FAILURE} — the seam has already reported the refusal once for the whole run.
     */
    public boolean skippedTooLarge() {
        return skippedTooLarge;
    }
}
