package io.effective.retrieval.javaparse.constant;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.CharLiteralExpr;
import com.github.javaparser.ast.expr.DoubleLiteralExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** JLS 15.29 constant folding over source-only bindings ({@link JavaSourceBindings}). */
public final class JavaConstantEvaluator {
    private static final String JAVA_STRING = "java.lang.String";
    private static final int REFERENCE_LIMIT = 16;
    private static final int EXPRESSION_DEPTH = 64;
    private static final int STEP_LIMIT = 512;
    public static final int TEXT_LIMIT = 512 * 1024;

    private final JavaSourceBindings bindings;
    private final Set<JavaSourceBindings.Field> evaluating = new HashSet<>();
    private final Set<String> inputPaths = new TreeSet<>();
    private int remaining = STEP_LIMIT;
    // Feature 517: the fold side channel. None of it changes what the MyBatis entry points return.
    private final String sitePath;
    private final Set<String> consulted = new TreeSet<>();
    private FoldResult.Outcome failure;
    private String failureOperand;
    private boolean unbound;

    public JavaConstantEvaluator(JavaSourceBindings bindings) {
        this(bindings, null);
    }

    private JavaConstantEvaluator(JavaSourceBindings bindings, String sitePath) {
        this.bindings = bindings;
        this.sitePath = sitePath;
    }

    /**
     * Feature 517: folds one annotation value expression written in {@code owner} (declared in
     * {@code sitePath}) with its own step budget. A name-free expression needs no owner; any other expression
     * without an owner refuses as {@link FoldResult.Outcome#UNBOUND}.
     */
    public static FoldResult fold(JavaSourceBindings bindings, Expression expression, JavaSourceBindings.Type owner,
            String sitePath) {
        String asWritten = expression == null ? "" : expression.toString();
        JavaConstantEvaluator evaluator = new JavaConstantEvaluator(bindings, sitePath);
        evaluator.consulted.add(sitePath);
        if (owner == null && !nameFree(expression)) {
            evaluator.unbound = true;
            return evaluator.result(null, asWritten);
        }
        Object value = evaluator.value(expression, owner, Set.of());
        // A bound that was reached may have stopped the fold before a lookup another file decides (FR-011):
        // with a name anywhere in the expression, that is a dependence.
        evaluator.unbound |= evaluator.failure == FoldResult.Outcome.LIMIT && !nameFree(expression);
        return evaluator.result(value, asWritten);
    }

    /** True when the expression holds no name: it folds (or refuses) without any lookup. */
    public static boolean nameFree(Expression expression) {
        if (expression == null) {
            return true;
        }
        var pending = new ArrayDeque<Node>();
        pending.push(expression);
        int left = STEP_LIMIT;
        while (!pending.isEmpty()) {
            Node node = pending.pop();
            if (left-- == 0 || node instanceof NameExpr || node instanceof FieldAccessExpr) {
                return false;
            }
            node.getChildNodes().forEach(pending::push);
        }
        return true;
    }

    private FoldResult result(Object value, String asWritten) {
        boolean crossFile = unbound || consulted.stream().anyMatch(path -> !path.equals(sitePath));
        if (value != null) {
            Object plain = value instanceof Text text ? text.value : value;
            return new FoldResult(plain, FoldResult.Outcome.FOLDED, null, asWritten, consulted, crossFile);
        }
        FoldResult.Outcome outcome = failure == null ? FoldResult.Outcome.UNBOUND : failure;
        return new FoldResult(null, outcome, failureOperand == null ? asWritten : failureOperand, asWritten,
                consulted, crossFile);
    }

    /** Records the first refusal, left to right; later ones never overwrite it. Always returns null. */
    private Object fail(FoldResult.Outcome outcome, String operand) {
        if (failure == null) {
            failure = outcome;
            failureOperand = operand;
        }
        return null;
    }

    /**
     * Retain only bounded initializer trees, detached from the owning compilation unit. Unsupported
     * expressions are retained as a declaration without a value so they still participate in shadowing.
     */
    public static Expression snapshot(Expression expression) {
        record Item(Node node, int depth) {}
        var pending = new ArrayDeque<Item>();
        pending.push(new Item(expression, 0));
        int left = STEP_LIMIT;
        while (!pending.isEmpty()) {
            Item item = pending.pop();
            if (left-- == 0 || item.depth() > EXPRESSION_DEPTH
                    || item.node() instanceof Expression expr && !canEvaluate(expr)) {
                return null;
            }
            item.node().getChildNodes().forEach(child -> pending.push(new Item(child, item.depth() + 1)));
        }
        Expression copy = expression.clone();
        // The shared parser has dropped the token chain. JavaParser's clone copies token
        // ranges, so retain the detached source positions separately.
        List<Expression> originals = expression.findAll(Expression.class);
        List<Expression> copies = copy.findAll(Expression.class);
        for (int i = 0; i < originals.size(); i++) {
            copies.get(i).setRange(originals.get(i).getRange().orElse(null));
        }
        return copy;
    }

    private static boolean canEvaluate(Expression expression) {
        return expression instanceof EnclosedExpr || expression instanceof NameExpr || expression instanceof FieldAccessExpr
                || expression instanceof BinaryExpr binary && binary.getOperator() == BinaryExpr.Operator.PLUS
                || expression instanceof UnaryExpr unary && isSign(unary)
                || expression instanceof StringLiteralExpr string && string.getValue().length() <= TEXT_LIMIT
                || expression instanceof TextBlockLiteralExpr text && text.getValue().length() <= TEXT_LIMIT
                || expression instanceof IntegerLiteralExpr || expression instanceof LongLiteralExpr
                || expression instanceof DoubleLiteralExpr || expression instanceof CharLiteralExpr
                || expression instanceof BooleanLiteralExpr;
    }

    public String string(Expression expression, JavaSourceBindings.Type owner, Set<String> methodTypeParameters) {
        Text text = text(expression, owner, methodTypeParameters);
        return text == null ? null : text.value;
    }

    public Text text(Expression expression, JavaSourceBindings.Type owner, Set<String> methodTypeParameters) {
        Object value = value(expression, owner, methodTypeParameters);
        return value instanceof Text text ? text : null;
    }

    public Boolean bool(Expression expression, JavaSourceBindings.Type owner, Set<String> methodTypeParameters) {
        Object value = value(expression, owner, methodTypeParameters);
        return value instanceof Boolean bool ? bool : null;
    }

    private Object value(Expression expression, JavaSourceBindings.Type owner, Set<String> methodTypeParameters) {
        try {
            return evaluate(expression, owner, methodTypeParameters, null, 0);
        } catch (IllegalArgumentException malformedLiteral) {
            // JavaParser builds syntax, not a compiler-validated constant.
            return fail(FoldResult.Outcome.UNSUPPORTED_FORM, expression.toString());
        }
    }

    public List<String> inputPaths(String declarationPath) {
        return inputPaths.stream().filter(path -> !path.equals(declarationPath)).toList();
    }

    private Object evaluate(Expression expression, JavaSourceBindings.Type owner, Set<String> parameters,
            JavaSourceBindings.Field initializer, int depth) {
        if (expression == null) {
            return fail(FoldResult.Outcome.UNSUPPORTED_FORM, null);
        }
        if (depth > EXPRESSION_DEPTH) {
            return fail(FoldResult.Outcome.LIMIT, "depth");
        }
        if (remaining-- <= 0 || inputPaths.size() > STEP_LIMIT) {
            return fail(FoldResult.Outcome.LIMIT, "steps");
        }
        if (!canEvaluate(expression)) {
            boolean longText = expression instanceof StringLiteralExpr || expression instanceof TextBlockLiteralExpr;
            return longText ? fail(FoldResult.Outcome.LIMIT, "text")
                    : fail(FoldResult.Outcome.UNSUPPORTED_FORM, expression.toString());
        }
        return switch (expression) {
            case StringLiteralExpr literal -> Text.single(literal.asString(), origin(owner, literal));
            case TextBlockLiteralExpr block -> Text.single(block.asString(), origin(owner, block));
            case CharLiteralExpr character -> character.asChar();
            case BooleanLiteralExpr bool -> bool.getValue();
            case IntegerLiteralExpr integer -> integer.asNumber();
            case LongLiteralExpr number -> number.asNumber();
            case DoubleLiteralExpr floating -> {
                Number number = floating(floating);
                yield number == null ? fail(FoldResult.Outcome.UNSUPPORTED_FORM, floating.toString()) : number;
            }
            case EnclosedExpr enclosed -> evaluate(enclosed.getInner(), owner, parameters, initializer, depth + 1);
            case BinaryExpr binary -> {
                Object left = evaluate(binary.getLeft(), owner, parameters, initializer, depth + 1);
                Object right = evaluate(binary.getRight(), owner, parameters, initializer, depth + 1);
                Object sum = plus(left, right, owner, binary);
                yield sum != null || left == null || right == null ? sum : fail(
                        oversized(left, right) ? FoldResult.Outcome.LIMIT : FoldResult.Outcome.UNSUPPORTED_FORM,
                        oversized(left, right) ? "text" : binary.toString());
            }
            case UnaryExpr unary -> {
                Object operand = evaluate(unary.getExpression(), owner, parameters, initializer, depth + 1);
                Number number = signed(unary, operand);
                yield number != null || operand == null ? number
                        : fail(FoldResult.Outcome.UNSUPPORTED_FORM, unary.toString());
            }
            default -> fieldValue(expression, owner, parameters, initializer, depth);
        };
    }

    private Object fieldValue(Expression expression, JavaSourceBindings.Type owner, Set<String> parameters,
            JavaSourceBindings.Field initializer, int depth) {
        String written = referenceName(expression);
        if (written == null) {
            return fail(FoldResult.Outcome.UNSUPPORTED_FORM, expression.toString());
        }
        if (evaluating.size() >= REFERENCE_LIMIT) {
            return fail(FoldResult.Outcome.LIMIT, "references");
        }
        var binding = bindings.lookupField(owner, written, parameters);
        consulted.addAll(binding.consultedPaths());
        JavaSourceBindings.Field field = binding.field();
        if (field == null) {
            // Feature 517 (FR-011): an external miss reached through on-demand imports depends on the
            // project's own top-level types, so it is a dependence like an unbound name.
            unbound |= binding.onDemandExternal();
            return miss(binding.miss(), written);
        }
        if (field.initializer() == null) {
            return fail(FoldResult.Outcome.NOT_CONSTANT, written);
        }
        if (isIllegalForwardReference(written, field, initializer)) {
            return fail(FoldResult.Outcome.FORWARD_REFERENCE, written);
        }
        boolean bool = "boolean".equals(field.declaredType());
        if (!bool) {
            FoldResult.Outcome notString = notJavaString(field);
            if (notString != null) {
                return fail(notString, written);
            }
        }
        if (!evaluating.add(field)) {
            return fail(FoldResult.Outcome.CYCLE, written);
        }
        boolean firstFailure = failure == null;
        try {
            Object value = evaluate(field.initializer(), field.owner(), Set.of(), field, depth + 1);
            if (bool ? value instanceof Boolean : value instanceof Text) {
                // Retain successful lookups, including intermediate aliases and supertypes.
                // Intake omits this roster if the enclosing SQL expression fails.
                inputPaths.addAll(binding.consultedPaths());
                return inputPaths.size() <= STEP_LIMIT ? value : fail(FoldResult.Outcome.LIMIT, "steps");
            }
            if (firstFailure) {
                // Name the operand at this site, not the one inside the constant's own initializer.
                FoldResult.Outcome inner = failure;
                String innerOperand = failureOperand;
                failure = null;
                failureOperand = null;
                // An initializer that is not a constant expression makes the field no constant variable;
                // every other inner reason (unbound, external, cycle, forward reference, limit) is kept.
                FoldResult.Outcome reason = inner == null || inner == FoldResult.Outcome.UNSUPPORTED_FORM
                        ? FoldResult.Outcome.NOT_CONSTANT : inner;
                fail(reason, reason == FoldResult.Outcome.LIMIT ? innerOperand : written);
            }
            return null;
        } finally {
            evaluating.remove(field);
        }
    }

    private Object miss(JavaSourceBindings.Miss miss, String written) {
        return switch (miss) {
            case UNBOUND -> {
                unbound = true;
                yield fail(FoldResult.Outcome.UNBOUND, written);
            }
            case AMBIGUOUS -> {
                unbound = true;
                yield fail(FoldResult.Outcome.AMBIGUOUS, written);
            }
            case EXTERNAL -> fail(FoldResult.Outcome.EXTERNAL, written);
            case NOT_STATIC -> fail(FoldResult.Outcome.NOT_CONSTANT, written);
            case LIMIT -> fail(FoldResult.Outcome.LIMIT, "steps");
        };
    }

    /**
     * Null when the field's declared type binds to {@code java.lang.String}; otherwise why it is no String
     * constant. A type the binder cannot prove because a library supertype might declare a member type of that
     * name (feature 517: reported, not guessed) is {@code EXTERNAL}; every other answer is {@code NOT_CONSTANT}.
     */
    private FoldResult.Outcome notJavaString(JavaSourceBindings.Field field) {
        var resolved = bindings.typeWithInputs(field.owner(), field.declaredType());
        consulted.addAll(resolved.consultedPaths());
        var type = resolved.candidates().one();
        if (type != null) {
            return JAVA_STRING.equals(type.name()) && type.declaration() == null ? null
                    : FoldResult.Outcome.NOT_CONSTANT;
        }
        return resolved.candidates().cause() == JavaSourceBindings.Miss.EXTERNAL ? FoldResult.Outcome.EXTERNAL
                : FoldResult.Outcome.NOT_CONSTANT;
    }

    private static boolean isIllegalForwardReference(String written, JavaSourceBindings.Field field,
            JavaSourceBindings.Field initializer) {
        return !written.contains(".") && initializer != null && initializer.owner() == field.owner()
                && (field.begin() == null || initializer.begin() == null || field.begin().isAfter(initializer.begin()));
    }

    public static String referenceName(Expression expression) {
        var components = new ArrayDeque<String>();
        while (expression instanceof FieldAccessExpr access) {
            if (components.size() >= EXPRESSION_DEPTH) {
                return null;
            }
            components.addFirst(access.getNameAsString());
            expression = access.getScope();
        }
        if (!(expression instanceof NameExpr name)) {
            return null;
        }
        components.addFirst(name.getNameAsString());
        return String.join(".", components);
    }

    private static Number floating(DoubleLiteralExpr literal) {
        String value = literal.getValue().replace("_", "");
        char suffix = value.charAt(value.length() - 1);
        if (suffix == 'f' || suffix == 'F') {
            float parsed = Float.parseFloat(value);
            return Float.isFinite(parsed) ? parsed : null;
        }
        double parsed = Double.parseDouble(value);
        return Double.isFinite(parsed) ? parsed : null;
    }

    private static boolean isSign(UnaryExpr unary) {
        return unary.getOperator() == UnaryExpr.Operator.PLUS || unary.getOperator() == UnaryExpr.Operator.MINUS;
    }

    private static Number signed(UnaryExpr unary, Object operand) {
        Number number = numeric(operand);
        if (number == null || unary.getOperator() == UnaryExpr.Operator.PLUS) {
            return number;
        }
        // Java admits the two decimal magnitudes just outside the positive signed range only
        // as the direct operands of unary minus. JavaParser represents them with a wider Number.
        if (unary.getExpression() instanceof IntegerLiteralExpr && number instanceof Long) {
            return Integer.MIN_VALUE;
        }
        if (number instanceof BigInteger && unary.getExpression() instanceof LongLiteralExpr) {
            return Long.MIN_VALUE;
        }
        return switch (number) {
            case Double value -> -value;
            case Float value -> -value;
            case Long value -> -value;
            default -> -number.intValue();
        };
    }

    private static Number numeric(Object value) {
        return switch (value) {
            case Character character -> (int) character;
            case Number number -> number;
            case null, default -> null;
        };
    }

    private static boolean oversized(Object left, Object right) {
        if (!(left instanceof Text) && !(right instanceof Text)) {
            return false;
        }
        String prefix = left instanceof Text text ? text.value : String.valueOf(left);
        String suffix = right instanceof Text text ? text.value : String.valueOf(right);
        return prefix.length() > TEXT_LIMIT - suffix.length();
    }

    private Object plus(Object left, Object right, JavaSourceBindings.Type owner, BinaryExpr expression) {
        if (left == null || right == null) {
            return null;
        }
        if (left instanceof Text || right instanceof Text) {
            Text prefix = left instanceof Text text ? text : Text.single(left.toString(), origin(owner, expression.getLeft()));
            Text suffix = right instanceof Text text ? text : Text.single(right.toString(), origin(owner, expression.getRight()));
            if (prefix.value.length() > TEXT_LIMIT - suffix.value.length()) {
                return null;
            }
            var parts = new ArrayList<>(prefix.parts);
            parts.addAll(suffix.parts);
            return new Text(prefix.value + suffix.value, parts);
        }
        Number x = numeric(left);
        Number y = numeric(right);
        if (x == null || y == null) {
            return null;
        }
        if (x instanceof Double || y instanceof Double) {
            return x.doubleValue() + y.doubleValue();
        }
        if (x instanceof Float || y instanceof Float) {
            return x.floatValue() + y.floatValue();
        }
        if (x instanceof Long || y instanceof Long) {
            return x.longValue() + y.longValue();
        }
        return x.intValue() + y.intValue();
    }

    private SourceOrigin origin(JavaSourceBindings.Type owner, Node node) {
        return SourceOrigin.of(owner == null ? sitePath : owner.sourcePath(), node);
    }

    public record Part(String value, SourceOrigin origin) {}

    public record Text(String value, List<Part> parts) {
        public static Text single(String value, SourceOrigin origin) {
            return new Text(value, List.of(new Part(value, origin)));
        }
    }
}
