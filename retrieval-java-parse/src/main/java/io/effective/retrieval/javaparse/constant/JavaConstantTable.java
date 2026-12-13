package io.effective.retrieval.javaparse.constant;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.Expression;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Feature 517: the run's source-only constant table, shared by every annotation-value consumer.
 *
 * <p>Built at most once per indexing run, on the first fold that needs a name, into the transient
 * {@code ParseRunState} slot {@value #SLOT} (released with the other transient slots, feature 347). It
 * holds every project Java input under the profile's JAVA_SOURCE, JAVA_TEST and GENERATED_SOURCE roots
 * that {@link ExtractionContext#acceptsProjectInput} admits, parsed through the run's {@link ParseService}.
 * Unlike MyBatis's own instance it binds no extra known names or packages.
 */
public final class JavaConstantTable {
    /** The {@code ParseRunState} slot key. */
    public static final String SLOT = "java-parse.constant-table";
    private static final JavaSourceBindings NO_BINDINGS = new JavaSourceBindings(Set.of(), Set.of());
    /** The refusals a declaration missing from an incomplete table can explain. */
    private static final Set<FoldResult.Outcome> MISSING_DECLARATION = Set.of(FoldResult.Outcome.UNBOUND,
            FoldResult.Outcome.EXTERNAL, FoldResult.Outcome.AMBIGUOUS, FoldResult.Outcome.LIMIT);

    private final JavaSourceBindings bindings;
    private final int files;
    private final boolean incomplete;

    private JavaConstantTable(JavaSourceBindings bindings, int files, boolean incomplete) {
        this.bindings = bindings;
        this.files = files;
        this.incomplete = incomplete;
    }

    /** How many Java inputs the table parsed (for tests and the census). */
    public int files() {
        return files;
    }

    /**
     * True when an admitted input could not be read or parsed (or the roots could not be walked): a name it
     * declares is missing from the table, so every refusal is a dependence (FR-011).
     */
    public boolean incomplete() {
        return incomplete;
    }

    /** The run's table for {@code projectRoot}, building it on first use. */
    public static JavaConstantTable forRun(Path projectRoot, ExtractionContext context) {
        return context.parseRunState().computeIfAbsentTransient(SLOT, () -> build(projectRoot, context));
    }

    /** Whether this run has built its table yet (laziness is observable, plan Tests #2). */
    public static boolean built(ExtractionContext context) {
        return context.parseRunState().get(SLOT) != null;
    }

    /**
     * A folder for one extractor's sites. A name-free value folds without the table; a value with a name
     * builds (or reuses) the run's table. A cross-file result records the plugin's project-input
     * dependence on {@code context} (spec FR-011), so no consumer can forget it.
     */
    public static Folder folder(Path projectRoot, ExtractionContext context) {
        Path root = projectRoot.toAbsolutePath().normalize();
        return (expression, declaringType, file) -> {
            String sitePath = relative(root, file);
            FoldResult result;
            if (JavaConstantEvaluator.nameFree(expression)) {
                result = JavaConstantEvaluator.fold(NO_BINDINGS, expression, null, sitePath);
            } else {
                JavaConstantTable table = forRun(root, context);
                result = JavaConstantEvaluator.fold(table.bindings, expression,
                        siteScope(table.bindings, expression, declaringType, sitePath), sitePath);
            }
            if (!result.crossFile() && MISSING_DECLARATION.contains(result.outcome())
                    && !JavaConstantEvaluator.nameFree(expression) && forRun(root, context).incomplete) {
                // The refusal may be the missing file's doing: fixing it is a modify, so it is a dependence.
                result = new FoldResult(result.value(), result.outcome(), result.operand(), result.asWritten(),
                        result.consultedPaths(), true);
            }
            if (result.crossFile()) {
                context.recordProjectInputDependence();
            }
            return result;
        };
    }

    /**
     * Folds a value with no table: name-free values fold, every name refuses as
     * {@link FoldResult.Outcome#UNBOUND}. For tests, census baselines and readers that have no run context.
     */
    public static FoldResult foldWithoutTable(Expression expression, String sitePath) {
        return JavaConstantEvaluator.fold(NO_BINDINGS, expression, null, sitePath);
    }

    /** Folds one annotation value written on (or in) {@code declaringType}, declared in {@code file}. */
    @FunctionalInterface
    public interface Folder {
        FoldResult fold(Expression expression, TypeDeclaration<?> declaringType, Path file);

        /**
         * Folds {@code expression} in the scope of the type that declares it: its nearest enclosing type
         * declaration in the tree. An annotation on an interface method folds in the interface's scope.
         */
        default FoldResult fold(Expression expression, Path file) {
            return fold(expression, declaringType(expression), file);
        }
    }

    /**
     * The scope a value written at {@code expression} is read in: {@code declaringType}'s body, or, for an
     * annotation on {@code declaringType}'s own declaration, the scope enclosing it
     * ({@link JavaSourceBindings#declarationScope}), as javac reads it. Null when the type is not bound uniquely.
     */
    public static JavaSourceBindings.Type siteScope(JavaSourceBindings bindings, Expression expression,
            TypeDeclaration<?> declaringType, String sitePath) {
        String name = declaringType == null ? null : declaringType.getFullyQualifiedName().orElse(null);
        JavaSourceBindings.Type owner = name == null ? null : bindings.owner(name, sitePath);
        return onDeclaration(expression, declaringType) ? bindings.declarationScope(owner) : owner;
    }

    /** True when {@code node} lies in an annotation written on {@code type}'s own declaration. */
    static boolean onDeclaration(com.github.javaparser.ast.Node node, TypeDeclaration<?> type) {
        com.github.javaparser.ast.Node child = node;
        for (var parent = node.getParentNode(); parent.isPresent(); parent = parent.get().getParentNode()) {
            if (parent.get() == type) {
                return child instanceof com.github.javaparser.ast.expr.AnnotationExpr;
            }
            child = parent.get();
        }
        return false;
    }

    /** The nearest type declaration enclosing {@code node}, or null. */
    public static TypeDeclaration<?> declaringType(com.github.javaparser.ast.Node node) {
        for (var parent = node.getParentNode(); parent.isPresent(); parent = parent.get().getParentNode()) {
            if (parent.get() instanceof TypeDeclaration<?> type) {
                return type;
            }
        }
        return null;
    }

    /**
     * Never throws: a table failure must not take a consumer's sites with it. An input that cannot be read or
     * parsed is skipped, and roots that cannot be walked leave an empty table; either way it is incomplete.
     */
    private static JavaConstantTable build(Path root, ExtractionContext context) {
        List<Path> inputs;
        try {
            inputs = JavaSourceRoots.candidates(root, context.projectProfile()).stream()
                    .filter(file -> context.acceptsProjectInput(root, file)).toList();
        } catch (IOException | RuntimeException failure) {
            return new JavaConstantTable(new JavaSourceBindings(Set.of(), Set.of(), true), 0, true);
        }
        ParseService parser = ParseService.forRun(context);
        JavaSourceBindings bindings = new JavaSourceBindings(Set.of(), Set.of(), true);
        int parsed = 0;
        boolean incomplete = false;
        for (Path file : inputs) {
            CompilationUnit unit;
            try {
                unit = parser.parse(file).compilationUnit().orElse(null);
            } catch (IOException | RuntimeException failure) {
                unit = null;
            }
            if (unit != null) {
                bindings.add(unit, relative(root, file));
                parsed++;
            } else {
                incomplete = true;
            }
        }
        return new JavaConstantTable(bindings, parsed, incomplete);
    }

    private static String relative(Path root, Path file) {
        Path absolute = file.isAbsolute() ? file.normalize() : root.resolve(file).normalize();
        return root.relativize(absolute).toString().replace(java.io.File.separatorChar, '/');
    }
}
