package io.effective.retrieval.size;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Feature 338 (FR-004, TQ-002) — enumerates every production {@code new Evidence(...)} construction
 * and reports which ones declare an {@code EvidencePrecision} and which do not.
 *
 * <p><strong>Why this parses rather than greps.</strong> A regex over raw file text is wrong in both
 * directions on this repository, measured: it false-hits test files that contain the literal
 * {@code src/main/java} inside string constants, and it silently <em>drops</em>
 * {@code WebXmlArtifactExtractor.java:382}, because an earlier line in that file contains
 * {@code /*} inside a {@code //} comment ({@code listener/*-mapping}) and naive comment-stripping
 * swallows everything after it. A roster built on a scan that can lose sites is not a roster.
 *
 * <p><strong>Why a parse problem is fatal rather than zero.</strong> JavaParser error-recovers: it
 * returns a partial tree for a file it could not fully understand. A scanner that accepted that would
 * under-count constructions and report a clean roster over a file it never read — the same false
 * green {@link Markers#CANNOT_MEASURE} exists to prevent on the size ratchet, and the shape feature
 * 324 measured there. Every parse failure therefore aborts the scan.
 */
final class EvidenceSiteScanner {

    /** The simple type name whose construction sites this scanner is about. */
    private static final String TYPE = "Evidence";

    /** The package the served record lives in. */
    private static final String CORE_API_PACKAGE = "io.effective.retrieval.core.api.model";

    /** Its fully-qualified name, as an import would spell it. */
    private static final String CORE_API_TYPE = CORE_API_PACKAGE + "." + TYPE;

    /** The pre-338 component count. A construction with this many arguments states no precision. */
    private static final int UNDECLARED_ARITY = 7;

    /** The post-338 component count, precision included. */
    private static final int DECLARED_ARITY = 8;

    private EvidenceSiteScanner() {
    }

    /** One production construction site. */
    record Site(String relativePath, int line, boolean declaresPrecision) {
    }

    /** Everything the scan found, in deterministic order. */
    record Scan(List<Site> sites) {

        List<Site> undeclared() {
            return sites.stream().filter(s -> !s.declaresPrecision()).toList();
        }

        int total() {
            return sites.size();
        }
    }

    /**
     * Walks every {@code src/main/java} tree under {@code reactorRoot} and returns all
     * {@code new Evidence(...)} sites, sorted by path then line.
     *
     * @throws IllegalStateException if any scanned file cannot be parsed cleanly
     */
    static Scan scan(Path reactorRoot) {
        List<Site> sites = new ArrayList<>();
        JavaParser parser = new JavaParser(
                new ParserConfiguration().setLanguageLevel(SourceSizeMeasurement.LANGUAGE_LEVEL));

        for (Path sourceRoot : mainSourceRoots(reactorRoot)) {
            try (Stream<Path> files = Files.walk(sourceRoot)) {
                List<Path> javaFiles = files
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".java"))
                        .sorted()
                        .toList();
                for (Path file : javaFiles) {
                    collect(parser, reactorRoot, file, sites);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("walking " + sourceRoot, e);
            }
        }

        sites.sort(Comparator.comparing(Site::relativePath).thenComparingInt(Site::line));
        return new Scan(List.copyOf(sites));
    }

    /**
     * Module {@code src/main/java} roots directly under the reactor. Deliberately one level deep:
     * git worktrees under {@code .claude/} contain full checkouts of this repository, and walking
     * them would double every count.
     */
    private static List<Path> mainSourceRoots(Path reactorRoot) {
        try (Stream<Path> modules = Files.list(reactorRoot)) {
            return modules
                    .filter(Files::isDirectory)
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .map(p -> p.resolve("src/main/java"))
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("listing modules under " + reactorRoot, e);
        }
    }

    private static void collect(JavaParser parser, Path reactorRoot, Path file, List<Site> sites) {
        ParseResult<CompilationUnit> result;
        try {
            result = parser.parse(file);
        } catch (IOException e) {
            throw new UncheckedIOException("reading " + file, e);
        }
        if (!result.isSuccessful() || result.getResult().isEmpty()) {
            throw new IllegalStateException(Markers.CANNOT_MEASURE
                    + " cannot parse " + reactorRoot.relativize(file) + " at "
                    + SourceSizeMeasurement.LANGUAGE_LEVEL + ": " + firstProblem(result)
                    + ". The scan aborts rather than skipping the file: a skipped file would be "
                    + "counted as having no Evidence constructions, which reads as a clean roster.");
        }

        CompilationUnit unit = result.getResult().orElseThrow();
        if (!constructsCoreApiEvidence(unit)) {
            return;
        }

        String relative = reactorRoot.relativize(file).toString();
        unit.findAll(ObjectCreationExpr.class).stream()
                .filter(expr -> TYPE.equals(expr.getType().getNameAsString()))
                // A QUALIFIED type reports the same simple name: JavaParser gives
                // `new Finding.Evidence(...)` the name "Evidence" with scope "Finding". That nested
                // record is a different type with a different arity, and counting it would both
                // inflate the census and, because it is a five-component record, make the arity
                // check below fire on a construction this scanner has no business reading.
                .filter(expr -> expr.getType().getScope().isEmpty())
                .forEach(expr -> sites.add(new Site(
                        relative,
                        expr.getBegin().map(p -> p.line).orElse(-1),
                        declaresPrecision(expr.getArguments()))));
    }

    /**
     * A site declares a precision when it passes the eighth component as something other than a
     * {@code null} literal. Passing an explicit {@code null} is treated exactly like using the
     * seven-argument overload: both say "this site stated nothing", and the roster's job is to keep
     * that visible rather than let it read as a decision.
     */
    private static boolean declaresPrecision(List<Expression> arguments) {
        if (arguments.size() == DECLARED_ARITY) {
            return !(arguments.get(DECLARED_ARITY - 1) instanceof NullLiteralExpr);
        }
        if (arguments.size() == UNDECLARED_ARITY) {
            return false;
        }
        throw new IllegalStateException(Markers.CANNOT_MEASURE
                + " a new Evidence(...) construction has " + arguments.size()
                + " arguments; only " + UNDECLARED_ARITY + " or " + DECLARED_ARITY
                + " are known shapes. The record's arity changed without this scanner being updated, "
                + "so every count it reports is now untrustworthy.");
    }

    /**
     * True when an unqualified {@code Evidence} in this file denotes the served core-api record.
     *
     * <p>Without this, a file declaring or importing some other type of that name would contribute
     * phantom sites. There is no symbol solver here on purpose — the import check is exact for the
     * only two ways the unqualified name can bind, and a solver would drag the whole reactor
     * classpath into a test whose input is source on disk.
     */
    private static boolean constructsCoreApiEvidence(CompilationUnit unit) {
        boolean declaredInThisPackage = unit.getPackageDeclaration()
                .map(pkg -> CORE_API_PACKAGE.equals(pkg.getNameAsString()))
                .orElse(false);
        if (declaredInThisPackage) {
            return true;
        }
        return unit.getImports().stream()
                .map(imp -> imp.getNameAsString() + (imp.isAsterisk() ? ".*" : ""))
                .anyMatch(name -> name.equals(CORE_API_TYPE) || name.equals(CORE_API_PACKAGE + ".*"));
    }

    private static String firstProblem(ParseResult<CompilationUnit> result) {
        return result.getProblems().isEmpty()
                ? "no problem reported"
                : result.getProblems().get(0).getMessage();
    }
}
