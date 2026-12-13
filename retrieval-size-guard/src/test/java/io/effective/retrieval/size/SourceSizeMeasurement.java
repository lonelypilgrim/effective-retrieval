package io.effective.retrieval.size;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Measures one tracked file on one dimension, from source alone.
 *
 * <p><strong>Source only, deliberately.</strong> Bytecode would be the more obvious instrument —
 * it is what these counts were calibrated against — but reading it requires depending on
 * {@code retrieval-core-runtime}, {@code retrieval-cli} and {@code retrieval-mcp} to reach their
 * compiled output, which inverts the dependency direction of a guard and drags the entire runtime
 * onto its classpath. A source <em>grep</em> is equally unavailable: it is precisely what produced
 * the ROADMAP row's false "80 public methods". That leaves an AST, and the AST agrees with
 * {@code javap} on all three tracked files: 58 / 3 / 9.
 */
public final class SourceSizeMeasurement {

    /**
     * Pinned exactly, and pinned to the level this project <em>compiles</em> at.
     *
     * <p>{@code maven.compiler.release} is <strong>25</strong> (root {@code pom.xml:72}), so a
     * tracked file may legally contain any Java 25 syntax. An earlier revision pinned
     * {@code JAVA_21} on the reasoning that it was the lowest level parsing all three files today —
     * which is the most fragile choice available, not the safest: the first unnamed variable or
     * flexible constructor body added to `RetrievalService` would have reddened the build with
     * {@code CANNOT_MEASURE} on a file that compiles perfectly. Raised to {@code JAVA_25} after the
     * final review named it. JavaParser 3.28.2 offers up to {@code JAVA_26}; matching the compiler
     * rather than exceeding it keeps the parser honest about what the build actually accepts.
     *
     * <p>Under JavaParser's <em>default</em> configuration, parsing {@code RetrievalService.java}
     * reports {@code Record Declarations are not supported} — the class declares 10 public nested
     * records.
     *
     * <p><strong>What that does is subtler than "it fails", and the subtlety is the whole reason
     * this constant matters.</strong> JavaParser does not stop: it recovers, returns an AST with
     * the unparseable constructs missing, and files the complaint in its problem list. So a guard
     * that only asked whether a result was present would carry on and count the members it
     * happened to understand. Sabotage S7 measured exactly that — with the level dropped, the gate
     * printed {@code HOT_CLASS_SIZE_OK} over a file it had only half-read. The pinned level plus
     * the {@code isSuccessful()} check in {@link #measure} are two halves of one guarantee.
     */
    public static final LanguageLevel LANGUAGE_LEVEL = LanguageLevel.JAVA_25;

    private SourceSizeMeasurement() {}

    /**
     * @return the measured value, or a failure reason when the file cannot be measured. Never a
     *     zero standing in for "unknown".
     */
    public static Measurement measure(Path file, SizeMetric metric) {
        if (!Files.exists(file)) {
            return Measurement.failed("file does not exist");
        }
        if (!Files.isReadable(file)) {
            return Measurement.failed("file is not readable");
        }
        return switch (metric) {
            case LINES -> lines(file);
            case PUBLIC_METHODS -> publicMethods(file);
            case CONSTRUCTORS -> constructors(file);
        };
    }

    private static Measurement lines(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            int count = 0;
            for (byte b : bytes) {
                if (b == '\n') {
                    count++;
                }
            }
            return Measurement.of(count);
        } catch (IOException e) {
            return Measurement.failed("could not read: " + e.getMessage());
        }
    }

    private static Measurement publicMethods(Path file) {
        // Direct members only. Constructors are ConstructorDeclaration, not MethodDeclaration, so
        // they are excluded by this test rather than by a special case; nested types are
        // TypeDeclaration and are not descended into.
        return onPrimaryType(file, primary -> {
            int count = 0;
            for (BodyDeclaration<?> member : primary.getMembers()) {
                if (member instanceof MethodDeclaration method && method.isPublic()) {
                    count++;
                }
            }
            return count;
        });
    }

    /**
     * Feature 330: constructors declared directly on the primary type, at EVERY visibility.
     *
     * <p>{@code getConstructors()} returns exactly the direct constructor members and does not
     * descend into nested types — probed on this classpath against a fixture carrying a public, a
     * package-private and a private constructor on the primary type plus a nested {@code record}
     * with a compact and a canonical constructor: it answered 3, not 5. So the nested-type exclusion
     * this metric promises is a property of the API rather than something enforced here.
     *
     * <p>Package-private and private declarations count deliberately. The only callers of
     * {@code RetrievalService}'s two widest constructors are tests in its own package, so a
     * public-only count would be blind to the next same-package overload.
     */
    private static Measurement constructors(Path file) {
        return onPrimaryType(file, primary -> primary.getConstructors().size());
    }

    /**
     * Parses at {@link #LANGUAGE_LEVEL}, resolves the primary type, and applies {@code counter}.
     *
     * <p>Every source-AST metric goes through here so the {@code isSuccessful()} bar below cannot be
     * bypassed by a metric added later. A second metric that built its own {@code JavaParser} would
     * reintroduce feature 324's headline defect on the very carrier that exists to prevent it.
     */
    private static Measurement onPrimaryType(Path file,
            java.util.function.ToIntFunction<TypeDeclaration<?>> counter) {
        CompilationUnit unit;
        try {
            JavaParser parser =
                    new JavaParser(new ParserConfiguration().setLanguageLevel(LANGUAGE_LEVEL));
            ParseResult<CompilationUnit> result = parser.parse(file);
            // isSuccessful(), NOT getResult().isPresent(). JavaParser recovers from errors: it
            // returns a usable AST alongside its problem list, with the constructs it could not
            // parse simply missing. Accepting that partial tree means a source the parser only
            // half-understood is silently UNDER-counted, and an under-count satisfies a pin from
            // below. Sabotage S7 found this: with the language level dropped, the guard printed
            // HOT_CLASS_SIZE_OK over the very file whose 10 nested records it had failed to parse.
            if (!result.isSuccessful() || result.getResult().isEmpty()) {
                return Measurement.failed("source did not parse cleanly at language level "
                        + LANGUAGE_LEVEL + ": " + firstProblem(result));
            }
            unit = result.getResult().get();
        } catch (IOException e) {
            return Measurement.failed("could not read: " + e.getMessage());
        } catch (RuntimeException e) {
            // JavaParser raises on constructs the configured level does not admit. Surfacing this
            // as a failure rather than a count is the difference between a gate that reports it
            // cannot see the file and one that silently reports the file has no public API.
            return Measurement.failed("parse failed: " + e.getMessage());
        }
        Optional<TypeDeclaration<?>> primary = unit.getPrimaryType();
        if (primary.isEmpty()) {
            return Measurement.failed("no primary type in compilation unit");
        }
        return Measurement.of(counter.applyAsInt(primary.get()));
    }

    private static String firstProblem(ParseResult<CompilationUnit> result) {
        return result.getProblems().isEmpty()
                ? "no result and no reported problem"
                : result.getProblems().get(0).getMessage();
    }

    /** A measured value, or the reason there is none. */
    public record Measurement(int value, String failureReason) {

        static Measurement of(int value) {
            return new Measurement(value, null);
        }

        static Measurement failed(String reason) {
            return new Measurement(-1, reason);
        }

        public boolean measured() {
            return failureReason == null;
        }
    }
}
