package io.effective.retrieval.plugin.mybatis;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.constant.JavaConstantEvaluator;
import io.effective.retrieval.javaparse.constant.JavaSourceBindings;
import io.effective.retrieval.javaparse.constant.JavaSourceRoots;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class MyBatisAnnotationInputs {
    private static final String ANNOTATIONS = "org.apache.ibatis.annotations";
    private static final String XML_DRIVER = "org.apache.ibatis.scripting.xmltags.XMLLanguageDriver";
    private static final String LANG = ANNOTATIONS + ".Lang";
    private static final String SELECT_KEY = ANNOTATIONS + ".SelectKey";
    private static final String SELECT_KEY_LIST = SELECT_KEY + ".List";
    private static final String STATEMENT_TYPE = "org.apache.ibatis.mapping.StatementType";
    private static final Set<String> STATEMENTS = Set.of(
            "Select", "Insert", "Update", "Delete", "SelectProvider", "InsertProvider", "UpdateProvider", "DeleteProvider");
    private static final Set<String> KNOWN = knownTypes();
    private static final int ARRAY_LIMIT = 512;
    private static final DecodedSql UNRESOLVED_SQL = new DecodedSql(null, "", "java_sql_unresolved");
    private static final String DEFAULT_PROVIDER_METHOD = "provideSql";
    private static final DecodedSql UNRESOLVED_PROVIDER = new DecodedSql(null, "", "provider_sql_unresolved");

    private final ExtractionContext context;
    private final JavaSourceBindings bindings = new JavaSourceBindings(KNOWN, Set.of(ANNOTATIONS));
    private final ParseService parser;
    private final MyBatisProviderInputs providers;

    private MyBatisAnnotationInputs(ExtractionContext context, Path root) {
        this.context = context;
        parser = ParseService.forRun(context);
        providers = new MyBatisProviderInputs(root, parser, bindings);
    }

    static List<MyBatisAnalysis.Declaration> read(Path projectRoot, ExtractionContext context) {
        try {
            Path root = projectRoot.toAbsolutePath().normalize();
            List<Path> files = javaFiles(root, context);
            return files.isEmpty() ? List.of() : new MyBatisAnnotationInputs(context, root).collect(root, files);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private List<MyBatisAnalysis.Declaration> collect(Path root, List<Path> files) throws IOException {
        List<Path> mappers = new ArrayList<>();
        for (Path file : files) {
            String path = relative(root, file);
            var parsed = parser.parse(file);
            CompilationUnit unit = parsed.compilationUnit().orElse(null);
            if (unit == null) {
                diagnose(new MyBatisAnalysis.Origin(path, 1, 1, EvidencePrecision.FILE_LEVEL), null,
                        parsed.skippedTooLarge() ? "java_source_limit" : "java_source_parse_unresolved");
                continue;
            }
            bindings.add(unit, path);
            if (unit.getTypes().stream().anyMatch(MyBatisAnnotationInputs::mayContainMapper)) {
                mappers.add(file);
            }
        }
        List<MyBatisAnalysis.Declaration> output = new ArrayList<>();
        for (Path file : mappers) {
            String path = relative(root, file);
            CompilationUnit unit = parser.parse(file).compilationUnit().orElse(null);
            if (unit == null) {
                diagnose(new MyBatisAnalysis.Origin(path, 1, 1, EvidencePrecision.FILE_LEVEL), null,
                        "java_source_parse_unresolved");
                continue;
            }
            String packageName = unit.getPackageDeclaration().map(declaration -> declaration.getNameAsString()).orElse("");
            unit.getTypes().forEach(type -> discover(type, packageName, path, output));
        }
        return List.copyOf(output);
    }

    private static List<Path> javaFiles(Path root, ExtractionContext context) throws IOException {
        return JavaSourceRoots.candidates(root, context.projectProfile()).stream()
                .filter(file -> context.accepts(root, file)).toList();
    }

    private static boolean mayContainMapper(TypeDeclaration<?> declaration) {
        return mapperType(declaration) && declaration.getMethods().stream().filter(MyBatisAnnotationInputs::mapperMethod)
                .flatMap(method -> method.getAnnotations().stream()).anyMatch(MyBatisAnnotationInputs::candidate)
                || declaration.getMembers().stream().filter(TypeDeclaration.class::isInstance)
                        .map(member -> (TypeDeclaration<?>) member).anyMatch(MyBatisAnnotationInputs::mayContainMapper);
    }

    private void discover(TypeDeclaration<?> declaration, String scope, String path,
            List<MyBatisAnalysis.Declaration> output) {
        String canonical = JavaSourceBindings.qualified(scope, declaration.getNameAsString());
        if (mapperType(declaration)) {
            var owner = bindings.owner(canonical, path);
            for (MethodDeclaration method : declaration.getMethods()) {
                if (mapperMethod(method) && method.getAnnotations().stream().anyMatch(MyBatisAnnotationInputs::candidate)) {
                    if (owner == null) {
                        diagnose(origin(path, method), null, "ambiguous_java_name");
                    } else {
                        discoverMethod(owner, method, path, output);
                    }
                }
            }
        }
        declaration.getMembers().stream().filter(TypeDeclaration.class::isInstance)
                .map(member -> (TypeDeclaration<?>) member).filter(MyBatisAnnotationInputs::mayContainMapper)
                .forEach(member -> discover(member, canonical, path, output));
    }

    private void discoverMethod(JavaSourceBindings.Type owner, MethodDeclaration method, String path,
            List<MyBatisAnalysis.Declaration> output) {
        Set<String> typeParameters = method.getTypeParameters().stream().map(parameter -> parameter.getNameAsString())
                .collect(Collectors.toUnmodifiableSet());
        MyBatisAnalysis.Origin methodOrigin = origin(path, method);
        String name = method.getNameAsString();
        boolean supportedDriver = supportedDriver(owner, typeParameters, method);
        List<MyBatisAnalysis.Declaration> declarations = new ArrayList<>();
        for (AnnotationExpr annotation : method.getAnnotations()) {
            if (!candidate(annotation)) {
                continue;
            }
            var binding = bindings.type(owner, annotation.getNameAsString(), typeParameters);
            var bound = binding.one();
            if (bound == null) {
                if (!possibleKeyAnnotation(annotation)) {
                    diagnose(origin(path, annotation), statementId(owner, name), "ambiguous_java_name");
                }
                continue;
            }
            String family = statementFamily(bound);
            if (family == null) {
                if (STATEMENTS.contains(annotation.getNameAsString()) && bound.declaration() != null) {
                    recordShadow(owner, name, bound.declaration().sourcePath());
                }
                continue;
            }
            if (bound.name().endsWith(".List")) {
                List<Expression> entries = elements(member(annotation, "value"));
                if (entries.size() > ARRAY_LIMIT || entries.isEmpty() || repeatedMember(annotation, "value")) {
                    diagnose(origin(path, annotation), statementId(owner, name), "unsupported_annotation_container");
                    continue;
                }
                for (Expression entry : entries) {
                    if (entry instanceof AnnotationExpr repeated
                            && (ANNOTATIONS + "." + family).equals(annotationType(owner, typeParameters, repeated))) {
                        declarations.add(declaration(owner, name, family, repeated, typeParameters, methodOrigin, supportedDriver));
                    } else {
                        diagnose(origin(path, entry), statementId(owner, name), "unsupported_annotation_container");
                    }
                }
            } else {
                declarations.add(declaration(owner, name, family, annotation, typeParameters, methodOrigin, supportedDriver));
            }
        }
        List<MyBatisAnalysis.KeyQuery> keys = declarations.stream().anyMatch(MyBatisAnnotationInputs::takesKey)
                ? keyQueries(owner, method, typeParameters, path, supportedDriver) : List.of();
        declarations.forEach(declaration -> output.add(takesKey(declaration)
                ? declaration.withKeyQueries(keys) : declaration));
    }

    private static boolean takesKey(MyBatisAnalysis.Declaration declaration) {
        return declaration.kind().equals("insert") || declaration.kind().equals("update");
    }

    private List<MyBatisAnalysis.KeyQuery> keyQueries(JavaSourceBindings.Type owner, MethodDeclaration method,
            Set<String> parameters, String path, boolean supportedDriver) {
        String name = method.getNameAsString();
        List<MyBatisAnalysis.KeyQuery> keys = new ArrayList<>();
        for (AnnotationExpr annotation : method.getAnnotations()) {
            String simple = annotation.getName().getIdentifier();
            if (!simple.equals("SelectKey") && !simple.equals("List")) {
                continue;
            }
            String type = annotationType(owner, parameters, annotation);
            if (SELECT_KEY.equals(type)) {
                keys.add(keyQuery(owner, name, annotation, parameters, path, supportedDriver));
            } else if (SELECT_KEY_LIST.equals(type)) {
                Expression value = member(annotation, "value");
                List<Expression> entries = elements(value);
                if (value == null || entries.size() > ARRAY_LIMIT || repeatedMember(annotation, "value")) {
                    return List.of(unresolvedKey(owner, name, origin(path, annotation)));
                }
                for (Expression entry : entries) {
                    if (!(entry instanceof AnnotationExpr repeated)
                            || !SELECT_KEY.equals(annotationType(owner, parameters, repeated))) {
                        return List.of(unresolvedKey(owner, name, origin(path, entry)));
                    }
                    keys.add(keyQuery(owner, name, repeated, parameters, path, supportedDriver));
                }
            } else if (type == null && possibleKeyAnnotation(annotation)) {
                return List.of(unresolvedKey(owner, name, origin(path, annotation)));
            }
        }
        return List.copyOf(keys);
    }

    private static boolean possibleKeyAnnotation(AnnotationExpr annotation) {
        String name = annotation.getNameAsString();
        if (annotation.getName().getIdentifier().equals("SelectKey") || name.endsWith("SelectKey.List")) {
            return true;
        }
        return name.equals("List") && elements(member(annotation, "value")).stream()
                .anyMatch(entry -> entry instanceof AnnotationExpr nested
                        && nested.getName().getIdentifier().equals("SelectKey"));
    }

    private static MyBatisAnalysis.KeyQuery unresolvedKey(JavaSourceBindings.Type owner, String name,
            MyBatisAnalysis.Origin origin) {
        return new MyBatisAnalysis.KeyQuery(new MyBatisAnalysis.Declaration(owner.binaryName, name, "select",
                null, owner.name, origin, null, "", "unresolved_key_annotation", Map.of()), null);
    }

    private MyBatisAnalysis.KeyQuery keyQuery(JavaSourceBindings.Type owner, String name, AnnotationExpr annotation,
            Set<String> parameters, String path, boolean supportedDriver) {
        var origin = origin(path, annotation);
        var constants = new JavaConstantEvaluator(bindings);
        String databaseId = databaseId(annotation, constants, owner, parameters);
        List<String> selectorInputs = constants.inputPaths(path);
        Boolean before = repeatedMember(annotation, "before") ? null
                : constants.bool(member(annotation, "before"), owner, parameters);
        String order = before == null ? null : before ? "BEFORE" : "AFTER";
        String reason = databaseId == null ? "unresolved_database_id"
                : order == null ? "unresolved_key_order"
                : !supportedDriver ? "unsupported_language_driver"
                : !supportedStatementType(annotation, owner, parameters) ? "unsupported_key_statement_type" : null;
        var decoded = reason == null ? decodeSql(annotation, "statement", constants, owner, parameters, origin)
                : new DecodedSql(null, "", reason);
        var sql = new MyBatisAnalysis.Declaration(owner.binaryName, name, "select", databaseId, owner.name, origin,
                decoded.node, decoded.source, decoded.reason, Map.of(),
                decoded.node == null ? List.of() : constants.inputPaths(path), selectorInputs);
        return new MyBatisAnalysis.KeyQuery(sql, order);
    }

    private boolean supportedStatementType(AnnotationExpr annotation, JavaSourceBindings.Type owner,
            Set<String> parameters) {
        if (repeatedMember(annotation, "statementType")) {
            return false;
        }
        Expression value = member(annotation, "statementType");
        if (value == null) {
            return true;
        }
        if (!(value instanceof FieldAccessExpr field) || !Set.of("PREPARED", "STATEMENT").contains(field.getNameAsString())) {
            return false;
        }
        String qualifier = JavaConstantEvaluator.referenceName(field.getScope());
        if (qualifier == null || bindings.hasPotentialField(owner, JavaSourceBindings.first(qualifier))) {
            return false;
        }
        var bound = bindings.type(owner, qualifier, parameters).one();
        return bound != null && STATEMENT_TYPE.equals(bound.name()) && bound.declaration() == null;
    }

    private void recordShadow(JavaSourceBindings.Type owner, String name, String shadowPath) {
        Map<String, Set<String>> shadows = context.parseRunState().computeIfAbsentTransient(
                MyBatisAnalysis.JAVA_SHADOWS, LinkedHashMap::new);
        shadows.computeIfAbsent(statementId(owner, name), ignored -> new LinkedHashSet<>()).add(shadowPath);
    }

    private MyBatisAnalysis.Declaration declaration(JavaSourceBindings.Type owner, String name, String family,
            AnnotationExpr annotation, Set<String> typeParameters, MyBatisAnalysis.Origin method, boolean supportedDriver) {
        MyBatisAnalysis.Origin annotated = origin(method.path(), annotation);
        MyBatisAnalysis.Origin declaration = declarationOrigin(annotated, method);
        boolean provider = family.endsWith("Provider");
        String kind = (provider ? family.substring(0, family.length() - "Provider".length()) : family)
                .toLowerCase(java.util.Locale.ROOT);
        JavaConstantEvaluator constants = new JavaConstantEvaluator(bindings);
        String databaseId = databaseId(annotation, constants, owner, typeParameters);
        List<String> selectorInputs = constants.inputPaths(declaration.path());
        ProviderChoice choice = provider ? provider(owner, annotation, typeParameters, constants) : null;
        Map<String, Object> metadata = provider ? choice.metadata() : Map.of();
        if (databaseId == null || !supportedDriver) {
            String reason = databaseId == null ? "unresolved_database_id"
                    : provider ? "provider_sql_unresolved" : "unsupported_language_driver";
            return new MyBatisAnalysis.Declaration(owner.binaryName, name, kind, databaseId, owner.name, declaration,
                    null, "", reason, metadata, List.of(), selectorInputs);
        }
        var returned = provider ? providers.read(choice.type().source(), choice.resolvedMethod(), constants) : null;
        DecodedSql decoded = !provider ? decodeSql(annotation, "value", constants, owner, typeParameters, annotated)
                : returned == null ? UNRESOLVED_PROVIDER : decodeSql(List.of(returned.text()), returned.origin(), true);
        if (decoded.node != null && provider && choice.defaulted()) {
            // Only a proven, decoded body makes the standard provideSql resolution visible; failures keep 0.2.7 metadata.
            metadata = new HashMap<>(metadata);
            metadata.put("providerMethod", DEFAULT_PROVIDER_METHOD);
            metadata.put("providerMethodDefaulted", true);
        }
        List<String> inputs = List.of();
        if (decoded.node != null) {
            inputs = constants.inputPaths(declaration.path());
            if (provider) {
                var providerInputs = new ArrayList<>(inputs);
                providerInputs.addAll(choice.type().inputs());
                // Keep the annotation site visible alongside the return's source evidence.
                providerInputs.add(declaration.path());
                providerInputs.add(choice.type().source().sourcePath());
                inputs = providerInputs.stream().distinct().toList();
            }
        }
        return new MyBatisAnalysis.Declaration(owner.binaryName, name, kind, databaseId, owner.name, declaration,
                decoded.node, decoded.source, decoded.reason, metadata, inputs, selectorInputs);
    }

    private static String databaseId(AnnotationExpr annotation, JavaConstantEvaluator constants,
            JavaSourceBindings.Type owner, Set<String> typeParameters) {
        Expression selector = member(annotation, "databaseId");
        return repeatedMember(annotation, "databaseId") ? null
                : selector == null ? "" : constants.string(selector, owner, typeParameters);
    }

    private static DecodedSql decodeSql(AnnotationExpr annotation, String memberName, JavaConstantEvaluator constants,
            JavaSourceBindings.Type owner, Set<String> typeParameters, MyBatisAnalysis.Origin annotated) {
        Expression argument = member(annotation, memberName);
        List<Expression> parts = elements(argument);
        if (argument == null || repeatedMember(annotation, memberName) || parts.size() > ARRAY_LIMIT) {
            return UNRESOLVED_SQL;
        }
        List<JavaConstantEvaluator.Text> values = new ArrayList<>();
        int remaining = JavaConstantEvaluator.TEXT_LIMIT;
        for (Expression part : parts) {
            var value = constants.text(part, owner, typeParameters);
            if (value == null || value.value().length() >= remaining) {
                return UNRESOLVED_SQL;
            }
            remaining -= value.value().length() + 1;
            values.add(value);
        }
        return decodeSql(values, annotated, false);
    }

    private static DecodedSql decodeSql(List<JavaConstantEvaluator.Text> values, MyBatisAnalysis.Origin origin,
            boolean provider) {
        String joined = String.join(" ", values.stream().map(JavaConstantEvaluator.Text::value).toList());
        String sql = joined.trim();
        String driverInput = provider ? joined : sql;
        boolean script = driverInput.startsWith("<script>");
        if (provider && !script && driverInput.stripLeading().startsWith("<")) {
            return UNRESOLVED_PROVIDER;
        }
        if (driverInput.getBytes(StandardCharsets.UTF_8).length > JavaConstantEvaluator.TEXT_LIMIT) {
            return provider ? UNRESOLVED_PROVIDER : UNRESOLVED_SQL;
        }
        MyBatisAnalysis.Origin scriptOrigin = values.size() == 1 && values.getFirst().parts().size() == 1
                ? MyBatisAnalysis.Origin.of(values.getFirst().parts().getFirst().origin()) : origin;
        MyBatisAnalysis.Node source = script ? MyBatisXmlInputs.script(driverInput, scriptOrigin)
                : literalGroup(values, joined, sql, origin);
        return new DecodedSql(source, sql, source == null ? "unsafe_annotation_script" : null);
    }

    private record DecodedSql(MyBatisAnalysis.Node node, String source, String reason) {}

    private boolean supportedDriver(JavaSourceBindings.Type owner, Set<String> parameters, MethodDeclaration method) {
        for (AnnotationExpr annotation : method.getAnnotations()) {
            if (!annotation.getName().getIdentifier().equals("Lang")) {
                continue;
            }
            String binding = annotationType(owner, parameters, annotation);
            if (binding == null || binding.equals(LANG) && (repeatedMember(annotation, "value")
                    || !XML_DRIVER.equals(className(owner, parameters, member(annotation, "value"))))) {
                return false;
            }
        }
        return true;
    }

    private ProviderChoice provider(JavaSourceBindings.Type owner, AnnotationExpr annotation,
            Set<String> parameters, JavaConstantEvaluator constants) {
        Expression value = member(annotation, "value");
        Expression type = member(annotation, "type");
        ClassChoice selected = ClassChoice.NONE;
        if (!repeatedMember(annotation, "value") && !repeatedMember(annotation, "type")) {
            var valueClass = classChoice(owner, parameters, value);
            var typeClass = classChoice(owner, parameters, type);
            if (defaultProviderClass(type)) {
                selected = valueClass;
            } else if (defaultProviderClass(value)) {
                selected = typeClass;
            } else if (valueClass.name() != null && valueClass.name().equals(typeClass.name())) {
                var source = valueClass.source() == typeClass.source() ? valueClass.source() : null;
                selected = new ClassChoice(valueClass.name(), source,
                        Stream.concat(valueClass.inputs().stream(), typeClass.inputs().stream()).distinct().toList());
            }
        }
        Map<String, Object> metadata = new HashMap<>();
        if (selected.name() != null) {
            metadata.put("providerType", selected.name());
        }
        Expression member = member(annotation, "method");
        boolean repeated = repeatedMember(annotation, "method");
        String method = member == null ? "" : constants.string(member, owner, parameters);
        // An absent or proven-empty name is MyBatis's standard provideSql; an unproven name never defaults.
        boolean defaulted = !repeated && "".equals(method);
        if (method != null && !method.isEmpty() && method.length() <= 256 && !repeated
                && Character.isJavaIdentifierStart(method.codePointAt(0))
                && method.codePoints().allMatch(Character::isJavaIdentifierPart)) {
            metadata.put("providerMethod", method);
        } else {
            method = null;
        }
        return new ProviderChoice(selected, method, defaulted, metadata);
    }

    private record ProviderChoice(ClassChoice type, String method, boolean defaulted, Map<String, Object> metadata) {
        String resolvedMethod() {
            return method != null ? method : defaulted ? DEFAULT_PROVIDER_METHOD : null;
        }
    }

    private record ClassChoice(String name, JavaSourceBindings.Type source, List<String> inputs) {
        private static final ClassChoice NONE = new ClassChoice(null, null, List.of());
    }

    private static boolean defaultProviderClass(Expression expression) {
        return expression == null || expression instanceof ClassExpr literal && literal.getType().isVoidType();
    }

    private String className(JavaSourceBindings.Type owner, Set<String> parameters, Expression expression) {
        return classChoice(owner, parameters, expression).name();
    }

    private ClassChoice classChoice(JavaSourceBindings.Type owner, Set<String> parameters, Expression expression) {
        if (!(expression instanceof ClassExpr literal) || !literal.getType().isClassOrInterfaceType()) {
            return ClassChoice.NONE;
        }
        String written = literal.getType().asClassOrInterfaceType().getNameWithScope();
        var binding = bindings.typeWithInputs(owner, written, parameters);
        var target = binding.candidates().one();
        // A fully written external class can supply metadata without proving a provider body.
        if (target == null) {
            return !binding.candidates().encountered() && written.contains(".")
                    ? new ClassChoice(written, null, List.of()) : ClassChoice.NONE;
        }
        return new ClassChoice(target.name(), target.declaration(), binding.consultedPaths());
    }

    private String annotationType(JavaSourceBindings.Type owner, Set<String> parameters, AnnotationExpr annotation) {
        var result = bindings.type(owner, annotation.getNameAsString(), parameters).one();
        return result == null || result.declaration() != null && !result.declaration().annotation ? null : result.name();
    }

    private static MyBatisAnalysis.Node literalGroup(List<JavaConstantEvaluator.Text> values, String joined, String sql,
            MyBatisAnalysis.Origin annotation) {
        List<MyBatisAnalysis.Node> children = new ArrayList<>();
        int start = 0;
        while (start < joined.length() && joined.charAt(start) <= ' ') {
            start++;
        }
        int end = start + sql.length();
        int offset = 0;
        for (int i = 0; i < values.size(); i++) {
            var parts = values.get(i).parts();
            for (int j = 0; j < parts.size(); j++) {
                var part = parts.get(j);
                int next = offset + part.value().length();
                if (j + 1 == parts.size() && i + 1 < values.size()) {
                    next++;
                }
                int segmentStart = Math.max(start, offset);
                int segmentEnd = Math.min(end, next);
                if (segmentEnd > segmentStart) {
                    children.add(new MyBatisAnalysis.Node("#text", joined.substring(segmentStart, segmentEnd),
                            Map.of(), List.of(), MyBatisAnalysis.Origin.of(part.origin())));
                }
                offset = next;
            }
        }
        return new MyBatisAnalysis.Node("annotation_text", sql, Map.of(), children, annotation);
    }

    private static Expression member(AnnotationExpr annotation, String name) {
        return switch (annotation) {
            case SingleMemberAnnotationExpr single -> name.equals("value") ? single.getMemberValue() : null;
            case NormalAnnotationExpr named -> named.getPairs().stream().filter(pair -> pair.getNameAsString().equals(name))
                    .map(pair -> pair.getValue()).findFirst().orElse(null);
            default -> null;
        };
    }

    private static boolean repeatedMember(AnnotationExpr annotation, String name) {
        return annotation instanceof NormalAnnotationExpr named
                && named.getPairs().stream().filter(pair -> pair.getNameAsString().equals(name)).limit(2).count() > 1;
    }

    private static List<Expression> elements(Expression value) {
        return value instanceof ArrayInitializerExpr array ? array.getValues()
                : value == null ? List.of() : List.of(value);
    }

    private static String statementFamily(JavaSourceBindings.NamedType bound) {
        if (!bound.name().startsWith(ANNOTATIONS + ".") || bound.declaration() != null && !bound.declaration().annotation) {
            return null;
        }
        String suffix = bound.name().substring(ANNOTATIONS.length() + 1);
        String family = suffix.endsWith(".List") ? suffix.substring(0, suffix.length() - ".List".length()) : suffix;
        return STATEMENTS.contains(family) ? family : null;
    }

    private static boolean candidate(AnnotationExpr annotation) {
        String name = annotation.getName().getIdentifier();
        return STATEMENTS.contains(name) || name.equals("List");
    }

    private static boolean mapperType(TypeDeclaration<?> declaration) {
        return declaration instanceof ClassOrInterfaceDeclaration type && type.isInterface();
    }

    private static boolean mapperMethod(MethodDeclaration method) {
        return !method.isPrivate() && !method.isDefault();
    }

    private static Set<String> knownTypes() {
        Set<String> names = new HashSet<>(Set.of(LANG, XML_DRIVER, SELECT_KEY, SELECT_KEY_LIST, STATEMENT_TYPE));
        for (String name : STATEMENTS) {
            names.add(ANNOTATIONS + "." + name);
            names.add(ANNOTATIONS + "." + name + ".List");
        }
        return Set.copyOf(names);
    }

    static MyBatisAnalysis.Origin origin(String path, Node node) {
        return node.getRange().map(range -> new MyBatisAnalysis.Origin(path, range.begin.line, range.end.line,
                range.begin.line == range.end.line ? EvidencePrecision.EXACT_LINE : EvidencePrecision.EXACT_RANGE))
                .orElseGet(() -> new MyBatisAnalysis.Origin(path, 1, 1, EvidencePrecision.FILE_LEVEL));
    }

    private static MyBatisAnalysis.Origin declarationOrigin(MyBatisAnalysis.Origin annotation,
            MyBatisAnalysis.Origin method) {
        if (annotation.precision() == EvidencePrecision.FILE_LEVEL || method.precision() == EvidencePrecision.FILE_LEVEL) {
            return method;
        }
        EvidencePrecision precision = annotation.startLine() == method.endLine()
                ? EvidencePrecision.EXACT_LINE : EvidencePrecision.EXACT_RANGE;
        return new MyBatisAnalysis.Origin(method.path(), annotation.startLine(), method.endLine(), precision);
    }

    private void diagnose(MyBatisAnalysis.Origin origin, String statement, String reason) {
        context.emitBudgeted(new Diagnostic("mybatis.source_unresolved", DiagnosticSeverity.WARN,
                "Could not establish the MyBatis annotation declaration from Java source.",
                statement == null ? List.of() : List.of(statement), origin.path(),
                List.of(origin.evidence(Confidence.HEURISTIC, reason)),
                "Check the indexed Java source roots, declaration scope, and imports.", "artifacts-1", "mybatis",
                Map.of("reason", reason)));
    }

    private static String statementId(JavaSourceBindings.Type owner, String name) {
        return io.effective.retrieval.core.api.model.ArtifactIds.myBatisStatement(owner.binaryName, name);
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace(java.io.File.separatorChar, '/');
    }
}
