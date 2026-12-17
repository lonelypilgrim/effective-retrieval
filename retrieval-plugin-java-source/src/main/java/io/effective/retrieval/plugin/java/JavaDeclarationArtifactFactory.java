package io.effective.retrieval.plugin.java;

import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.CompactConstructorDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.nodeTypes.NodeWithModifiers;
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters;
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt;
import com.github.javaparser.ast.stmt.LocalRecordDeclarationStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public class JavaDeclarationArtifactFactory {
    private static final String PRODUCER = "java-source";
    private static final String GENERATION = "artifacts-1";

    private final JavaSourceRootResolver.JavaSourceRoot sourceRoot;
    private final String relativePath;
    private final String packageName;
    private final List<ImportDeclaration> imports;
    private final List<Diagnostic> diagnostics;
    // Feature 241 (T037/FR-006b): the optional ASM semantic enricher. When non-null and available, class
    // artifacts get ADDITIVE enriched* fields (never overwriting source-derived fields). Flatten into
    // Lucene searchableText happens at write via SearchableText.indexed.
    private final io.effective.retrieval.javaparse.spi.JavaSemanticEnricher enricher;
    // Feature 298 (FR-002/FR-007): redact-by-field-name patterns resolved from java-parse settings.
    private final List<Pattern> redactPatterns;

    public JavaDeclarationArtifactFactory(
            Path projectRoot,
            JavaSourceRootResolver.JavaSourceRoot sourceRoot,
            Path file,
            String packageName,
            List<ImportDeclaration> imports,
            List<Diagnostic> diagnostics
    ) {
        this(projectRoot, sourceRoot, file, packageName, imports, diagnostics, null);
    }

    public JavaDeclarationArtifactFactory(
            Path projectRoot,
            JavaSourceRootResolver.JavaSourceRoot sourceRoot,
            Path file,
            String packageName,
            List<ImportDeclaration> imports,
            List<Diagnostic> diagnostics,
            io.effective.retrieval.javaparse.spi.JavaSemanticEnricher enricher
    ) {
        this(projectRoot, sourceRoot, file, packageName, imports, diagnostics, enricher,
                SecretValueRedactor.resolveKeyPatterns(null).patterns());
    }

    public JavaDeclarationArtifactFactory(
            Path projectRoot,
            JavaSourceRootResolver.JavaSourceRoot sourceRoot,
            Path file,
            String packageName,
            List<ImportDeclaration> imports,
            List<Diagnostic> diagnostics,
            io.effective.retrieval.javaparse.spi.JavaSemanticEnricher enricher,
            List<Pattern> redactPatterns
    ) {
        this.sourceRoot = sourceRoot;
        this.relativePath = JavaSourceRootResolver.relativize(projectRoot, file);
        this.packageName = packageName == null ? "" : packageName;
        this.imports = List.copyOf(imports == null ? List.of() : imports);
        this.diagnostics = diagnostics;
        this.enricher = enricher;
        this.redactPatterns = redactPatterns == null || redactPatterns.isEmpty()
                ? SecretValueRedactor.resolveKeyPatterns(null).patterns()
                : List.copyOf(redactPatterns);
    }

    public List<Artifact> artifacts(TypeDeclaration<?> type) {
        List<Artifact> artifacts = new ArrayList<>();
        String typeFqn = qualifiedName(type);
        artifacts.add(typeArtifact(type, typeFqn));
        if (type instanceof EnumDeclaration enumDeclaration) {
            int ordinal = 0;
            for (EnumConstantDeclaration constant : enumDeclaration.getEntries()) {
                artifacts.add(enumConstantArtifact(enumDeclaration, typeFqn, constant, ordinal++));
            }
        }
        if (type instanceof RecordDeclaration recordDeclaration) {
            for (Parameter parameter : recordDeclaration.getParameters()) {
                artifacts.add(recordComponentArtifact(recordDeclaration, typeFqn, parameter));
            }
        }
        if (type instanceof AnnotationDeclaration annotationDeclaration) {
            for (BodyDeclaration<?> member : annotationDeclaration.getMembers()) {
                if (member instanceof AnnotationMemberDeclaration annotationMember) {
                    artifacts.add(annotationMemberArtifact(annotationDeclaration, typeFqn, annotationMember));
                }
            }
        }
        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof ConstructorDeclaration constructor) {
                artifacts.add(constructorArtifact(typeFqn, constructor));
            } else if (member instanceof CompactConstructorDeclaration constructor && type instanceof RecordDeclaration record) {
                artifacts.add(compactConstructorArtifact(typeFqn, record, constructor));
            } else if (member instanceof MethodDeclaration method && !(type instanceof AnnotationDeclaration)) {
                artifacts.add(methodArtifact(typeFqn, method));
            } else if (member instanceof FieldDeclaration field) {
                artifacts.addAll(fieldArtifacts(typeFqn, field));
            }
        }
        return artifacts;
    }

    private Artifact typeArtifact(TypeDeclaration<?> type, String typeFqn) {
        String kind = typeKind(type);
        Map<String, Object> fields = baseFields(type, kind);
        String superclass = superclass(type);
        List<String> interfaces = interfaces(type);
        fields.put(JavaArtifactFields.SUPERCLASS, superclass);
        fields.put(JavaArtifactFields.INTERFACES, interfaces);
        fields.put(JavaArtifactFields.IMPORTS, importMap());
        if (isScopedType(type)) {
            markScoped(fields, type);
            fields.put(JavaArtifactFields.LOCAL_SCOPES, localScopes(type));
            Map<String, List<Object>> parents = new LinkedHashMap<>();
            addScopedSupertype(parents, type, superclass);
            interfaces.forEach(name -> addScopedSupertype(parents, type, name));
            if (!parents.isEmpty()) {
                fields.put(JavaArtifactFields.LOCAL_SUPERTYPES, parents);
            }
        }
        // Feature 075: counts of THIS type's own declared methods + fields (fields count individual
        // variable declarators, matching the one-artifact-per-variable extraction below).
        int methodCount = 0;
        int fieldCount = 0;
        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof MethodDeclaration && !(type instanceof AnnotationDeclaration)) {
                methodCount++;
            } else if (member instanceof FieldDeclaration field) {
                fieldCount += field.getVariables().size();
            }
        }
        fields.put(JavaArtifactFields.METHOD_COUNT, methodCount);
        fields.put(JavaArtifactFields.FIELD_COUNT, fieldCount);
        // Feature 272: a java.record carries the flat erased component-type list as parameterTypes
        // (its canonical-constructor signature), mirroring java.method/java.constructor.
        if (type instanceof RecordDeclaration record) {
            fields.put(JavaArtifactFields.PARAMETER_TYPES,
                    record.getParameters().stream().map(JavaDeclarationArtifactFactory::parameterTypeForSignature).toList());
        }
        // Feature 241 (T037/FR-006b/FR-009): merge ASM bytecode facts ADDITIVELY. Source-derived
        // SUPERCLASS/INTERFACES/ANNOTATIONS are already set above and are NEVER overwritten (source wins).
        // The enriched* fields flow into Lucene searchableText via SearchableText.indexed at write.
        enrich(fields, typeFqn);
        // Feature 470: initializer-block literals belong to the enclosing type (one shared budget).
        putBodyLiterals(fields, JavaBodyLiteralCollector.collect(
                type.getMembers().stream().filter(InitializerDeclaration.class::isInstance).toList(),
                Set.of(), redactPatterns));
        String id = switch (kind) {
            case "java.interface" -> ArtifactIds.javaInterface(typeFqn);
            case "java.enum" -> ArtifactIds.javaEnum(typeFqn);
            case "java.record" -> ArtifactIds.javaRecord(typeFqn);
            case "java.annotation" -> ArtifactIds.javaAnnotation(typeFqn);
            default -> ArtifactIds.javaClass(typeFqn);
        };
        return artifact(id, kind, type.getNameAsString(), typeFqn, "Java " + fields.get(JavaArtifactFields.DECLARATION_KIND) + " " + typeFqn,
                fields, type);
    }

    /**
     * Feature 241 (T037/T033b, FR-006b/FR-009): query the ASM enricher by the type FQN and, when facts are
     * present, add ADDITIVE {@code enriched*} fields. The source-derived {@code superclass}/{@code
     * interfaces}/{@code annotations} fields are left UNCHANGED — source remains authoritative on
     * disagreement; the bytecode facts are recorded separately + carry their provenance. No artifacts or
     * links are created (topology-invariant, SC-002c).
     */
    private void enrich(Map<String, Object> fields, String typeFqn) {
        if (enricher == null) {
            return;
        }
        Optional<io.effective.retrieval.javaparse.spi.TypeFacts> resolved =
                enricher.resolveType(new io.effective.retrieval.javaparse.spi.TypeQuery(typeFqn));
        if (resolved.isEmpty()) {
            return;
        }
        io.effective.retrieval.javaparse.spi.TypeFacts facts = resolved.get();
        facts.superType().ifPresent(value -> fields.put(JavaArtifactFields.ENRICHED_SUPER_TYPE, value));
        if (!facts.interfaces().isEmpty()) {
            fields.put(JavaArtifactFields.ENRICHED_INTERFACES, List.copyOf(facts.interfaces()));
        }
        if (!facts.annotations().isEmpty()) {
            fields.put(JavaArtifactFields.ENRICHED_ANNOTATIONS, List.copyOf(facts.annotations()));
        }
        Map<String, Object> provenance = new LinkedHashMap<>();
        provenance.put("origin", facts.provenance().origin());
        facts.provenance().bytecodePath().ifPresent(path -> provenance.put("bytecodePath", path));
        provenance.put("sourceNewerThanBytecode", facts.provenance().sourceNewerThanBytecode());
        provenance.put("confidence", facts.confidence().name());
        fields.put(JavaArtifactFields.ENRICHED_PROVENANCE, provenance);
    }

    private Artifact methodArtifact(String typeFqn, MethodDeclaration method) {
        List<String> parameterTypes = method.getParameters().stream().map(JavaDeclarationArtifactFactory::parameterTypeForSignature).toList();
        Map<String, Object> fields = baseMemberFields(typeFqn, method);
        fields.put(JavaArtifactFields.RETURN_TYPE, normalizeType(method.getType().asString()));
        // Feature 272: the flat erased parameter-type FQN list (additive; the rich PARAMETERS stays).
        fields.put(JavaArtifactFields.PARAMETER_TYPES, parameterTypes);
        fields.put(JavaArtifactFields.PARAMETERS, parameters(method.getParameters()));
        fields.put(JavaArtifactFields.THROWS_TYPES, method.getThrownExceptions().stream().map(type -> normalizeType(type.asString())).toList());
        fields.put(JavaArtifactFields.VARARGS, method.getParameters().stream().anyMatch(Parameter::isVarArgs));
        // Feature 287 (FR-013): the additive curated distinctive-string-literal list. Present ONLY when
        // >=1 method-body literal passes the gate-shared shape/stopword predicate — omitted (not an empty
        // list) otherwise, so a method with no distinctive literal stays byte-identical to pre-feature.
        List<Map<String, Object>> distinctiveLiterals = distinctiveStringLiterals(method);
        if (!distinctiveLiterals.isEmpty()) {
            fields.put(JavaArtifactFields.DISTINCTIVE_STRING_LITERALS, distinctiveLiterals);
        }
        // Feature 470: every other kept body literal, as search text (never repeating the above).
        Set<String> distinctiveValues = new HashSet<>();
        distinctiveLiterals.forEach(entry -> distinctiveValues.add(String.valueOf(entry.get("value"))));
        method.getBody().ifPresent(body -> putBodyLiterals(fields,
                JavaBodyLiteralCollector.collect(body, distinctiveValues, redactPatterns)));
        String id = ArtifactIds.javaMethod(typeFqn, method.getNameAsString(), parameterTypes);
        String qualified = typeFqn + "#" + method.getNameAsString() + "(" + String.join(",", parameterTypes) + ")";
        return artifact(id, "java.method", method.getNameAsString(), qualified, "Java method " + qualified, fields, method);
    }

    /**
     * Feature 287 (FR-013/FR-014): walk the method body's {@code StringLiteralExpr} nodes (body ONLY —
     * not annotations/signature), keep only literals passing
     * {@link JavaDistinctiveLiteralPredicate#isDistinctiveJoinToken}, and collect {@code {value,line}} in
     * source order. No raw body/snippet is stored — only the curated gate-passing literal values (stays
     * within {@link JavaArtifactFields#isForbiddenRawSourceField}).
     */
    private List<Map<String, Object>> distinctiveStringLiterals(MethodDeclaration method) {
        if (method.getBody().isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (com.github.javaparser.ast.expr.StringLiteralExpr literal
                : method.getBody().get().findAll(com.github.javaparser.ast.expr.StringLiteralExpr.class)) {
            String value = literal.asString();
            if (!JavaDistinctiveLiteralPredicate.isDistinctiveJoinToken(value)) {
                continue;
            }
            int line = literal.getBegin().map(p -> p.line).orElse(0);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("value", value);
            entry.put("line", line);
            out.add(entry);
        }
        return out;
    }

    private Artifact constructorArtifact(String typeFqn, ConstructorDeclaration constructor) {
        List<String> parameterTypes = constructor.getParameters().stream().map(JavaDeclarationArtifactFactory::parameterTypeForSignature).toList();
        Map<String, Object> fields = baseMemberFields(typeFqn, constructor);
        fields.put(JavaArtifactFields.PARAMETER_TYPES, parameterTypes);
        fields.put(JavaArtifactFields.PARAMETERS, parameters(constructor.getParameters()));
        fields.put(JavaArtifactFields.THROWS_TYPES, constructor.getThrownExceptions().stream().map(type -> normalizeType(type.asString())).toList());
        fields.put(JavaArtifactFields.VARARGS, constructor.getParameters().stream().anyMatch(Parameter::isVarArgs));
        putBodyLiterals(fields, JavaBodyLiteralCollector.collect(constructor.getBody(), Set.of(), redactPatterns));
        String id = ArtifactIds.javaConstructor(typeFqn, parameterTypes);
        String qualified = typeFqn + "#<init>(" + String.join(",", parameterTypes) + ")";
        return artifact(id, "java.constructor", constructor.getNameAsString(), qualified, "Java constructor " + qualified, fields, constructor);
    }

    private Artifact compactConstructorArtifact(String typeFqn, RecordDeclaration record, CompactConstructorDeclaration constructor) {
        List<String> parameterTypes = record.getParameters().stream().map(JavaDeclarationArtifactFactory::parameterTypeForSignature).toList();
        Map<String, Object> fields = baseMemberFields(typeFqn, constructor);
        fields.put(JavaArtifactFields.PARAMETER_TYPES, parameterTypes);
        fields.put(JavaArtifactFields.PARAMETERS, parameters(record.getParameters()));
        fields.put(JavaArtifactFields.THROWS_TYPES, constructor.getThrownExceptions().stream().map(type -> normalizeType(type.asString())).toList());
        fields.put(JavaArtifactFields.VARARGS, record.getParameters().stream().anyMatch(Parameter::isVarArgs));
        putBodyLiterals(fields, JavaBodyLiteralCollector.collect(constructor.getBody(), Set.of(), redactPatterns));
        String id = ArtifactIds.javaConstructor(typeFqn, parameterTypes);
        String qualified = typeFqn + "#<init>(" + String.join(",", parameterTypes) + ")";
        return artifact(id, "java.constructor", constructor.getNameAsString(), qualified, "Java constructor " + qualified, fields, constructor);
    }

    /** Feature 470: both keys are omitted unless they carry something (absent, never [] or false). */
    private static void putBodyLiterals(Map<String, Object> fields, JavaBodyLiteralCollector.Result literals) {
        if (!literals.values().isEmpty()) {
            fields.put(JavaArtifactFields.BODY_STRING_LITERALS, literals.values());
        }
        if (literals.truncated()) {
            fields.put(JavaArtifactFields.BODY_STRING_LITERALS_TRUNCATED, true);
        }
    }

    private List<Artifact> fieldArtifacts(String typeFqn, FieldDeclaration field) {
        List<Artifact> artifacts = new ArrayList<>();
        for (VariableDeclarator variable : field.getVariables()) {
            Map<String, Object> fields = baseMemberFields(typeFqn, field);
            fields.put(JavaArtifactFields.FIELD_TYPE, normalizeType(variable.getType().asString()));
            fields.put(JavaArtifactFields.STATIC, field.isStatic());
            fields.put(JavaArtifactFields.FINAL, field.isFinal());
            fields.put(JavaArtifactFields.TRANSIENT, field.isTransient());
            fields.put(JavaArtifactFields.VOLATILE, field.isVolatile());
            Optional<com.github.javaparser.ast.expr.Expression> initializer = variable.getInitializer();
            fields.put(JavaArtifactFields.HAS_INITIALIZER, initializer.isPresent());
            if (initializer.isPresent()) {
                // Feature 470: the Java field cap is 16,384 (the properties/xml-fallback cap stays 2,000).
                String source = initializer.get().toString();
                String scrubbed = SecretValueRedactor.scrub(variable.getNameAsString(), source, redactPatterns,
                        JavaBodyLiteralCollector.FIELD_VALUE_CAP);
                if (!scrubbed.isEmpty() && !"\"\"".equals(scrubbed)) {
                    fields.put(JavaArtifactFields.VALUE, scrubbed);
                    if (!SecretValueRedactor.REDACTED.equals(scrubbed) && scrubbed.length() < source.length()) {
                        fields.put(JavaArtifactFields.VALUE_TRUNCATED, true);
                    }
                }
            }
            String id = ArtifactIds.javaField(typeFqn, variable.getNameAsString());
            String qualified = typeFqn + "#" + variable.getNameAsString();
            artifacts.add(artifact(id, "java.field", variable.getNameAsString(), qualified, "Java field " + qualified, fields, variable));
        }
        return artifacts;
    }

    private Artifact enumConstantArtifact(EnumDeclaration parent, String typeFqn, EnumConstantDeclaration constant, int ordinal) {
        Map<String, Object> fields = baseMemberFields(typeFqn, constant);
        fields.put(JavaArtifactFields.ORDINAL, ordinal);
        fields.put(JavaArtifactFields.HAS_ANONYMOUS_BODY, !constant.getClassBody().isEmpty());
        String id = ArtifactIds.javaEnumConstant(typeFqn, constant.getNameAsString());
        String qualified = typeFqn + "#" + constant.getNameAsString();
        return artifact(id, "java.enum_constant", constant.getNameAsString(), qualified, "Java enum constant " + qualified, fields, constant);
    }

    private Artifact recordComponentArtifact(RecordDeclaration parent, String typeFqn, Parameter parameter) {
        Map<String, Object> fields = baseMemberFields(typeFqn, parameter);
        fields.put(JavaArtifactFields.COMPONENT_TYPE, normalizeType(parameter.getType().asString()));
        String id = ArtifactIds.javaRecordComponent(typeFqn, parameter.getNameAsString());
        String qualified = typeFqn + "#" + parameter.getNameAsString();
        return artifact(id, "java.record_component", parameter.getNameAsString(), qualified, "Java record component " + qualified, fields, parameter);
    }

    private Artifact annotationMemberArtifact(AnnotationDeclaration parent, String typeFqn, AnnotationMemberDeclaration member) {
        Map<String, Object> fields = baseMemberFields(typeFqn, member);
        fields.put(JavaArtifactFields.RETURN_TYPE, normalizeType(member.getType().asString()));
        fields.put(JavaArtifactFields.HAS_DEFAULT_VALUE, member.getDefaultValue().isPresent());
        String id = ArtifactIds.javaAnnotationMember(typeFqn, member.getNameAsString());
        String qualified = typeFqn + "#" + member.getNameAsString() + "()";
        return artifact(id, "java.annotation_member", member.getNameAsString(), qualified, "Java annotation member " + qualified, fields, member);
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String summary, Map<String, Object> fields, Node evidenceNode) {
        rejectForbiddenFields(fields);
        // Store id as searchableText (same String instance). SearchableText.indexed flattens identity
        // plus fields at Lucene write so ~268k live artifacts do not retain a second copy of every value.
        return new Artifact(id, kind, sourceRoot.module(), name, qualifiedName, summary, id,
                relativePath, fields, PRODUCER, GENERATION, List.of(evidence(evidenceNode, summary)));
    }

    private Map<String, Object> baseFields(TypeDeclaration<?> type, String kind) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.DECLARATION_KIND, kind.substring("java.".length()));
        fields.put(JavaArtifactFields.PACKAGE_NAME, packageName);
        fields.put(JavaArtifactFields.SOURCE_ROOT, sourceRoot.relativePath());
        fields.put(JavaArtifactFields.TEST_SCOPE, sourceRoot.testScope());
        fields.put(JavaArtifactFields.VISIBILITY, visibility(type));
        fields.put(JavaArtifactFields.MODIFIERS, modifiers(type));
        fields.put(JavaArtifactFields.ANNOTATIONS, annotations(type));
        fields.put(JavaArtifactFields.ANNOTATION_VALUES, annotationValues(type));
        fields.put(JavaArtifactFields.TYPE_PARAMETERS, typeParameters(type));
        return fields;
    }

    private Map<String, Object> baseMemberFields(String typeFqn, Node node) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.CONTAINING_TYPE, typeFqn);
        if (node.findAncestor(TypeDeclaration.class).filter(JavaDeclarationArtifactFactory::isScopedType).isPresent()) {
            markScoped(fields, node);
        }
        fields.put(JavaArtifactFields.PACKAGE_NAME, packageName);
        fields.put(JavaArtifactFields.SOURCE_ROOT, sourceRoot.relativePath());
        fields.put(JavaArtifactFields.TEST_SCOPE, sourceRoot.testScope());
        fields.put(JavaArtifactFields.VISIBILITY, visibility(node));
        fields.put(JavaArtifactFields.MODIFIERS, modifiers(node));
        fields.put(JavaArtifactFields.ANNOTATIONS, annotations(node));
        fields.put(JavaArtifactFields.ANNOTATION_VALUES, annotationValues(node));
        fields.put(JavaArtifactFields.TYPE_PARAMETERS, typeParameters(node));
        return fields;
    }

    // Only top-level declarations and members reached through named types have importable names.
    static boolean isScopedType(TypeDeclaration<?> type) {
        Node parent = type.getParentNode().orElse(null);
        while (parent instanceof TypeDeclaration<?>) {
            parent = parent.getParentNode().orElse(null);
        }
        return !(parent instanceof CompilationUnit);
    }

    /**
     * Feature 519: the named types whose bodies (a method, constructor, initializer, anonymous class or enum
     * constant body) enclose {@code type}, innermost first. A type declared in such a body has its owner here;
     * a member of a local type does not have the local type here, which is how scope tells the two apart.
     */
    private List<String> localScopes(TypeDeclaration<?> type) {
        List<String> scopes = new ArrayList<>();
        for (Node current = type; current != null; current = current.getParentNode().orElse(null)) {
            Node parent = current instanceof TypeDeclaration<?> ? current.getParentNode().orElse(null) : null;
            if (parent != null && !(parent instanceof TypeDeclaration<?>) && !(parent instanceof CompilationUnit)) {
                parent.findAncestor(TypeDeclaration.class).ifPresent(owner -> scopes.add(qualifiedName(owner)));
            }
        }
        return List.copyOf(scopes);
    }

    private static void markScoped(Map<String, Object> fields, Node declaration) {
        fields.put(JavaArtifactFields.LOCAL_TYPE, true);
        declaration.getRange().ifPresent(range -> fields.put(JavaArtifactFields.LOCAL_RANGE,
                List.of(sourcePosition(range.begin), sourcePosition(range.end))));
    }

    private static long sourcePosition(Position position) {
        return ((long) position.line << 32) | position.column;
    }

    private void addScopedSupertype(Map<String, List<Object>> parents, TypeDeclaration<?> declaring, String reference) {
        if (reference.isBlank()) {
            return;
        }
        String[] names = JavaCallProjectIndex.eraseGenericArguments(reference).split("[.]");
        for (Node branch = declaring, scope = branch.getParentNode().orElse(null); scope != null;
                branch = scope, scope = scope.getParentNode().orElse(null)) {
            // Constructor arguments are outside the lexical scope of an anonymous body.
            if ((scope instanceof ObjectCreationExpr || scope instanceof EnumConstantDeclaration)
                    && !(branch instanceof BodyDeclaration<?>)) {
                continue;
            }
            for (Node child : scope.getChildNodes()) {
                TypeDeclaration<?> candidate = scopedCandidate(child, declaring);
                if (candidate == null || candidate == declaring || !candidate.getNameAsString().equals(names[0])) {
                    continue;
                }
                for (int i = 1; i < names.length && candidate != null; i++) {
                    String name = names[i];
                    candidate = candidate.getMembers().stream().filter(TypeDeclaration.class::isInstance)
                            .map(member -> (TypeDeclaration<?>) member)
                            .filter(member -> member.getNameAsString().equals(name)).findFirst().orElse(null);
                }
                if (candidate != null && isScopedType(candidate) && candidate.getBegin().isPresent()) {
                    parents.put(reference, List.of(qualifiedName(candidate), sourcePosition(candidate.getBegin().orElseThrow())));
                }
                return;
            }
        }
    }

    private static TypeDeclaration<?> scopedCandidate(Node node, TypeDeclaration<?> declaring) {
        if (node instanceof TypeDeclaration<?> member) {
            return member;
        }
        if (node.getBegin().isEmpty() || declaring.getBegin().isEmpty()
                || !node.getBegin().orElseThrow().isBefore(declaring.getBegin().orElseThrow())) {
            return null;
        }
        return switch (node) {
            case LocalClassDeclarationStmt local -> local.getClassDeclaration();
            case LocalRecordDeclarationStmt local -> local.getRecordDeclaration();
            default -> null;
        };
    }

    private Evidence evidence(Node node, String label) {
        Optional<com.github.javaparser.Range> range = node.getRange();
        if (range.isEmpty()) {
            diagnostics.add(reducedEvidenceDiagnostic(label));
            // Feature 338: no parser range — the file is all that localises this declaration.
            return new Evidence(PRODUCER, relativePath, null, null, label, "Java declaration without parser range", Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        Position begin = range.get().begin;
        Position end = range.get().end;
        // Feature 338: both endpoints come from the declaration's own parser range.
        return new Evidence(PRODUCER, relativePath, begin.line, end.line, label, label, Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }

    private Diagnostic reducedEvidenceDiagnostic(String label) {
        String sourcePath = relativePath;
        return new Diagnostic(JavaExtractionDiagnosticCodes.REDUCED_EVIDENCE_PRECISION, DiagnosticSeverity.INFO,
                "JavaParser did not provide an exact range for " + label, List.of(), sourcePath,
                // Feature 338: this diagnostic exists because no range was available — file only.
                List.of(new Evidence(PRODUCER, sourcePath, null, null, label, "reduced evidence precision", Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL)),
                "Use the file path and nearest enclosing declaration for navigation.", GENERATION, PRODUCER,
                Map.of("artifact", label));
    }

    private String qualifiedName(TypeDeclaration<?> type) {
        return JavaCallLinkExtractor.qualifiedTypeName(type, packageName);
    }

    private String typeKind(TypeDeclaration<?> type) {
        if (type instanceof ClassOrInterfaceDeclaration declaration) {
            return declaration.isInterface() ? "java.interface" : "java.class";
        }
        if (type instanceof EnumDeclaration) {
            return "java.enum";
        }
        if (type instanceof RecordDeclaration) {
            return "java.record";
        }
        if (type instanceof AnnotationDeclaration) {
            return "java.annotation";
        }
        return "java.class";
    }

    private String visibility(Node node) {
        if (node instanceof NodeWithModifiers<?> modifiersNode) {
            if (modifiersNode.getModifiers().stream().anyMatch(modifier -> "public".equals(modifier.getKeyword().asString()))) {
                return "public";
            }
            if (modifiersNode.getModifiers().stream().anyMatch(modifier -> "protected".equals(modifier.getKeyword().asString()))) {
                return "protected";
            }
            if (modifiersNode.getModifiers().stream().anyMatch(modifier -> "private".equals(modifier.getKeyword().asString()))) {
                return "private";
            }
        }
        return "package-private";
    }

    private List<String> modifiers(Node node) {
        if (node instanceof NodeWithModifiers<?> modifiersNode) {
            return modifiersNode.getModifiers().stream().map(modifier -> modifier.getKeyword().asString().toLowerCase(Locale.ROOT)).toList();
        }
        return List.of();
    }

    private List<String> annotations(Node node) {
        if (node instanceof NodeWithAnnotations<?> annotationsNode) {
            return annotationsNode.getAnnotations().stream().map(annotation -> annotation.getName().asString()).toList();
        }
        return List.of();
    }

    private List<Map<String, String>> annotationValues(Node node) {
        if (!(node instanceof NodeWithAnnotations<?> annotationsNode)) {
            return List.of();
        }
        List<Map<String, String>> values = new ArrayList<>();
        for (AnnotationExpr annotation : annotationsNode.getAnnotations()) {
            if (annotation instanceof SingleMemberAnnotationExpr single) {
                values.add(sortedFieldMap(Map.of("annotation", annotation.getNameAsString(), "member", "value", "value", single.getMemberValue().toString())));
            } else if (annotation instanceof NormalAnnotationExpr normal) {
                for (MemberValuePair pair : normal.getPairs()) {
                    values.add(sortedFieldMap(Map.of("annotation", annotation.getNameAsString(), "member", pair.getNameAsString(), "value", pair.getValue().toString())));
                }
            } else {
                values.add(sortedFieldMap(Map.of("annotation", annotation.getNameAsString(), "member", "", "value", "")));
            }
        }
        return values;
    }

    private List<Map<String, Object>> typeParameters(Node node) {
        if (!(node instanceof NodeWithTypeParameters<?> typed)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (TypeParameter typeParameter : typed.getTypeParameters()) {
            result.add(sortedFieldMap(Map.of("name", typeParameter.getNameAsString(),
                    "bounds", typeParameter.getTypeBound().stream().map(type -> normalizeType(type.asString())).toList())));
        }
        return result;
    }

    private List<Map<String, Object>> parameters(NodeList<Parameter> parameters) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Parameter parameter : parameters) {
            result.add(sortedFieldMap(Map.of(
                    "name", parameter.getNameAsString(),
                    "type", normalizeType(parameter.getType().asString()),
                    "modifiers", modifiers(parameter),
                    "annotations", annotations(parameter),
                    "varargs", parameter.isVarArgs()
            )));
        }
        return result;
    }

    static String parameterTypeForSignature(Parameter parameter) {
        String type = normalizeType(parameter.getType().asString());
        return parameter.isVarArgs() ? type + "..." : type;
    }

    private String superclass(TypeDeclaration<?> type) {
        if (type instanceof ClassOrInterfaceDeclaration declaration && !declaration.isInterface()) {
            return declaration.getExtendedTypes().stream().findFirst().map(ClassOrInterfaceType::asString).map(JavaDeclarationArtifactFactory::normalizeType).orElse("");
        }
        return "";
    }

    private List<String> interfaces(TypeDeclaration<?> type) {
        if (type instanceof ClassOrInterfaceDeclaration declaration) {
            return declaration.isInterface()
                    ? declaration.getExtendedTypes().stream().map(ClassOrInterfaceType::asString).map(JavaDeclarationArtifactFactory::normalizeType).toList()
                    : declaration.getImplementedTypes().stream().map(ClassOrInterfaceType::asString).map(JavaDeclarationArtifactFactory::normalizeType).toList();
        }
        if (type instanceof EnumDeclaration declaration) {
            return declaration.getImplementedTypes().stream().map(ClassOrInterfaceType::asString).map(JavaDeclarationArtifactFactory::normalizeType).toList();
        }
        if (type instanceof RecordDeclaration declaration) {
            return declaration.getImplementedTypes().stream().map(ClassOrInterfaceType::asString).map(JavaDeclarationArtifactFactory::normalizeType).toList();
        }
        return List.of();
    }

    private Map<String, List<String>> importMap() {
        List<String> normal = new ArrayList<>();
        List<String> statics = new ArrayList<>();
        List<String> wildcards = new ArrayList<>();
        for (ImportDeclaration declaration : imports) {
            String name = declaration.getNameAsString() + (declaration.isAsterisk() ? ".*" : "");
            if (declaration.isAsterisk()) {
                wildcards.add((declaration.isStatic() ? "static " : "") + name);
            } else if (declaration.isStatic()) {
                statics.add(name);
            } else {
                normal.add(name);
            }
        }
        return sortedFieldMap(Map.of("normal", normal, "static", statics, "wildcard", wildcards));
    }

    /**
     * A field sub-map whose iteration order is its KEY order, and stays that way across the fact
     * cache.
     *
     * <p>Feature 347 moved the {@code searchableText} flatten from extraction to Lucene write. The
     * flatten emits map VALUES, and {@code SearchableText.orderedValues} sorts a map only when it is
     * NOT sequenced — an unordered {@code Map.of} is sorted, a {@code LinkedHashMap} is taken as
     * deliberate. That was fine while the flatten ran at extraction, where these sub-maps are always
     * {@code Map.of}. It stops being fine on the incremental path: {@code FileFactCache} serialises
     * with Jackson, which writes a {@code Map.of} in its hash-salted iteration order and reads it
     * back as a {@code LinkedHashMap} — sequenced, so the sort no longer applies, and the same
     * artifact flattens differently depending on whether it came from the cache. Measured directly:
     * {@code "… Override m v"} fresh versus {@code "… v Override m"} after a round trip.
     *
     * <p>A {@link TreeMap} is ordered by key on BOTH sides of that round trip, and its value sequence
     * equals what sorting a {@code Map.of} produced before 347 — so the written text is unchanged and
     * no longer depends on where the artifact came from.
     */
    private static <V> Map<String, V> sortedFieldMap(Map<String, V> entries) {
        return new java.util.TreeMap<>(entries);
    }

    static String normalizeType(String value) {
        // Feature 494: null-only guard kept on purpose. Unlike the index helper this one does not blank an
        // isBlank() input, so U+2003 alone stays U+2003 (research R2).
        return value == null ? "" : JavaCallProjectIndex.collapseWhitespace(value.trim());
    }

    private void rejectForbiddenFields(Map<String, Object> fields) {
        for (String field : fields.keySet()) {
            if (JavaArtifactFields.isForbiddenRawSourceField(field)) {
                throw new IllegalArgumentException("Forbidden raw source field: " + field);
            }
        }
    }
}
