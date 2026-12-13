package io.effective.retrieval.plugin.mybatis;

import com.github.javaparser.ast.AccessSpecifier;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.stmt.ReturnStmt;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.constant.JavaConstantEvaluator;
import io.effective.retrieval.javaparse.constant.JavaSourceBindings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Set;

/** Recovers the direct, source-proved subset of annotation SQL providers. */
final class MyBatisProviderInputs {
    private static final int MEMBER_LIMIT = 256;
    private static final Set<String> RETURN_TYPES = Set.of("java.lang.String", "java.lang.CharSequence");
    private static final String PROVIDER_CONTEXT = "org.apache.ibatis.builder.annotation.ProviderContext";
    private static final Set<String> OBJECT_METHODS = Set.of(
            "clone", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait");

    private final Path root;
    private final ParseService parser;
    private final JavaSourceBindings bindings;

    MyBatisProviderInputs(Path root, ParseService parser, JavaSourceBindings bindings) {
        this.root = root;
        this.parser = parser;
        this.bindings = bindings;
    }

    record ReturnedSql(JavaConstantEvaluator.Text text, MyBatisAnalysis.Origin origin) {}

    ReturnedSql read(JavaSourceBindings.Type provider, String name, JavaConstantEvaluator constants) {
        if (provider == null || name == null || !provider.isPublic() || OBJECT_METHODS.contains(name)
                || !bindings.isUniqueSourceType(provider)) {
            return null;
        }
        var source = declaration(provider);
        if (source == null || !source.getExtendedTypes().isEmpty() || !source.getImplementedTypes().isEmpty()
                || source.getMembers().size() > MEMBER_LIMIT) {
            return null;
        }
        var methods = source.getMethodsByName(name);
        if (methods.size() != 1 || !supportedSignature(source, methods.getFirst(), provider)) {
            return null;
        }
        var body = methods.getFirst().getBody().orElse(null);
        if (body == null || body.getStatements().size() != 1
                || !(body.getStatement(0) instanceof ReturnStmt returned)) {
            return null;
        }
        Expression expression = returned.getExpression().orElse(null);
        // A field sharing the context parameter's name is shadowed at runtime, so any such name is refused.
        var parameters = methods.getFirst().getParameters();
        if (expression == null || !parameters.isEmpty() && expression.findAll(NameExpr.class).stream()
                .anyMatch(used -> used.getNameAsString().equals(parameters.get(0).getNameAsString()))) {
            return null;
        }
        var sql = constants.text(expression, provider, Set.of());
        return sql == null ? null : new ReturnedSql(sql, MyBatisAnnotationInputs.origin(provider.sourcePath(), expression));
    }

    private ClassOrInterfaceDeclaration declaration(JavaSourceBindings.Type provider) {
        // Only types from the eligible source binding index carry this path.
        try {
            var parsed = parser.parse(root.resolve(provider.sourcePath()));
            var type = parsed.compilationUnit().map(provider::sourceDeclaration).orElse(null);
            if (type instanceof ClassOrInterfaceDeclaration ordinary
                    && ordinary.getFullyQualifiedName().filter(provider.name::equals).isPresent()) {
                return ordinary;
            }
            return null;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private boolean supportedSignature(ClassOrInterfaceDeclaration source, MethodDeclaration method,
            JavaSourceBindings.Type provider) {
        var access = method.getAccessSpecifier();
        boolean isPublic = access == AccessSpecifier.PUBLIC || source.isInterface() && access == AccessSpecifier.NONE;
        var parameters = method.getParameters();
        if (!isPublic || !method.isStatic() || parameters.size() > 1 || !method.getTypeParameters().isEmpty()) {
            return false;
        }
        // MyBatis passes a sole ProviderContext parameter the context, whatever the mapper method takes.
        if (!parameters.isEmpty() && (parameters.get(0).isVarArgs()
                || !external(provider, parameters.get(0).getType(), Set.of(PROVIDER_CONTEXT)))) {
            return false;
        }
        return external(provider, method.getType(), RETURN_TYPES);
    }

    private boolean external(JavaSourceBindings.Type provider, com.github.javaparser.ast.type.Type type,
            Set<String> names) {
        if (!type.isClassOrInterfaceType() || type.asClassOrInterfaceType().getTypeArguments().isPresent()) {
            return false;
        }
        String written = type.asClassOrInterfaceType().getNameWithScope();
        var candidates = bindings.type(provider, written, Set.of());
        var bound = candidates.one();
        // A fully written name no source declaration claims is the external type itself, as for provider classes.
        return bound == null ? !candidates.encountered() && names.contains(written)
                : bound.declaration() == null && names.contains(bound.name());
    }
}
