package io.effective.retrieval.plugin.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.Name;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.plugin.java.JavaTypeNames;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Feature 344 (ROADMAP #167, US1/P1) — the client side of the HTTP hop: mints the plugin-owned
 * {@code spring.http.invokes} link from the enclosing {@code java.method} of a recognised Spring HTTP
 * client call site to every {@code spring.endpoint} whose stored {@code urlPatterns} contains a
 * character-equal entry for the compile-time-recoverable client path.
 *
 * <p>Shape (A1): a {@link LinkExtractor} that parses Java itself, copying
 * {@link SpringInjectionLinkExtractor}'s control flow — {@code ParseService.forRun(context)} into a
 * transient per-run field cleared in a {@code finally}, a {@code javaFiles(...)} walk over the profile's
 * Java source roots, and a {@link SpringBeanIndex} built from {@code context.artifacts()} (which carries
 * EVERY plugin's artifacts, A2). It is NOT an {@code ArtifactExtractor} and adds no artifact kind.
 *
 * <p>Recognised client sites, all detected by LITERAL simple name (FR-012 — this plugin has no
 * {@code org.springframework} dependency and no symbol solver):
 * <ul>
 *   <li><b>{@code RestTemplate}</b> (P1) — the IMMEDIATE receiver's declared-type simple name, on the closed
 *       method list of FR-013. Path recovery covers FR-004 rows S1 (a same-compilation-unit
 *       {@code static final String} / {@code final String} constant with a String literal initializer,
 *       consumed as {@code expr + CONST} — the PRIMARY mechanism), S2, S3, S4, S6, S12, S13, S16
 *       and S17.</li>
 *   <li><b>S18</b> (FR-022) — the URI argument is a LOCAL assigned exactly once in the same method from a
 *       recoverable initializer. Added after SC-011 measured that Witness A is NOT the direct
 *       concatenation the facts pack described: dhis2's {@code SyncUtils} assigns
 *       {@code base + PING_PATH} to a local and passes the LOCAL to {@code exchange} fourteen lines
 *       later. It applies wherever there is a URI argument (RestTemplate and {@code WebClient}), never to
 *       Feign, which declares its path in an annotation.</li>
 *   <li><b>Spring {@code WebClient}</b> (P3, S7/S8/S10) — matched at the CHAIN ROOT, never at the immediate
 *       receiver (FR-012a), plus the compilation-unit-wide htmlunit refusal.</li>
 *   <li><b>{@code @FeignClient}</b> (P3, S9) — a declaration, not an invocation: the client path is
 *       {@code composePaths(class-level Feign path, method mapping path)} through the SAME widened helpers
 *       the server side composed {@code urlPatterns} with (D4).</li>
 * </ul>
 *
 * <p><b>Feign and Spring {@code WebClient} carry SYNTHETIC evidence only</b> (FR-010/FR-011): the
 * twelve-corpus census found zero {@code @FeignClient} files and zero real Spring {@code WebClient}
 * witnesses. They are kept because they are the idiomatic modern Spring HTTP clients, and they are never to
 * be reported as corpus-validated.
 *
 * <p>The link asserts <em>the same HTTP contract, reached over the wire</em> (FR-014). It does NOT assert
 * that the call is in-process, that two services communicate, that the request executes, or that HTTP
 * methods, host, port or authentication agree. Confidence is always {@link Confidence#INFERRED} (FR-004):
 * the relationship is a URI-string join, not a framework declaration parsed as the relationship itself.
 *
 * <p><b>Source selection is deliberate, not incidental.</b> {@link SpringBeanIndex#methodsFor} is a PREFIX
 * query returning every overload id-sorted, so {@code get(0)} would be the lowest-id collapse FR-016
 * forbids on the target side. The enclosing method is narrowed by comparing the same normalised
 * source-text parameter spelling {@code ArtifactIds.javaMethod} was built from. Zero or more than one
 * survivor mints NOTHING, and there is deliberately NO {@code java.class} fallback (RC-003): a
 * class-sourced hop would silently widen every reverse query.
 *
 * <p><b>The enclosing TYPE is the method's DIRECT PARENT, never an ancestor search (RC-003b).</b> A client
 * call inside an anonymous class body has no {@code java.method} artifact to be sourced at, so it mints
 * nothing; an {@code enum}, a {@code record} and a local class all DO have one and resolve. See
 * {@link #declaringType}.
 */
public class SpringHttpInvokesLinkExtractor implements LinkExtractor {

    /** Feature 344 (FR-002): the plugin-owned link type. NEVER {@code calls} (FINDING 6 / features 249, 261). */
    static final String LINK_TYPE = "spring.http.invokes";
    /** The link's recovered client path and matched endpoint pattern (529 serves both). */
    static final String FIELD_CLIENT_PATH = "clientPath";
    static final String FIELD_MATCHED_PATTERN = "matchedPattern";

    /**
     * Feature 344 (FR-016): WARN when one recovered client path exact-matches MORE THAN ONE
     * {@code spring.endpoint}. The links are still minted one-per-endpoint — two endpoints sharing a path
     * are two contracts, and collapsing to the id-sorted first (262's {@code name}-join rule) would hide a
     * real one. The diagnostic exists so the fan-out is visible rather than silent.
     */
    static final String DIAGNOSTIC_AMBIGUOUS = "spring.http.invokes_ambiguous";

    private static final String PRODUCER = "spring-beans";
    private static final String DEFAULT_GENERATION = "graph-1";
    private static final String URL_PATTERNS = "urlPatterns";

    /** FR-012: the receiver's declared-type SIMPLE NAME must be exactly this. */
    private static final String REST_TEMPLATE = "RestTemplate";

    /** FR-012a: the CHAIN ROOT's declared-type SIMPLE NAME for a Spring reactive client site. */
    private static final String WEB_CLIENT = "WebClient";

    /** S9/FR-012: the Feign client TYPE annotation, by literal simple name. */
    private static final String FEIGN_CLIENT = "FeignClient";

    /**
     * FR-011 / S10: any type name or import containing this token disqualifies the WHOLE compilation unit
     * from Spring {@code WebClient} matching. {@code org.htmlunit.WebClient} is keycloak's measured false
     * positive (3 of the census's 4 {@code WebClient} hits).
     */
    private static final String HTMLUNIT = "htmlunit";

    /**
     * FR-013: the closed list of {@code RestTemplate} method simple names whose FIRST argument is the URI.
     * Any other method simple name on a {@code RestTemplate} receiver is unmapped → no link (S11).
     */
    private static final Set<String> REST_TEMPLATE_URI_METHODS = Set.of(
            "getForObject", "getForEntity", "postForObject", "postForEntity", "postForLocation", "put",
            "patchForObject", "delete", "exchange", "execute", "headForHeaders", "optionsForAllow");

    /**
     * FR-013: the closed list of Spring {@code WebClient} chain methods that SUPPLY the URI. Deliberately a
     * single name: the verb methods ({@code get}, {@code post}, …) and {@code mutate} are unconstrained
     * INTERMEDIATE links in the chain (FR-012a), not URI sites.
     */
    private static final Set<String> WEB_CLIENT_URI_METHODS = Set.of("uri");

    /** S8: the URI-builder method whose compile-time String argument is the path inside a {@code uri} lambda. */
    private static final String URI_BUILDER_PATH = "path";

    /** S12: the single recognised wrapping constructor/factory simple names. Deeper wrapping is S5. */
    private static final Set<String> URI_WRAPPER_TYPES = Set.of("URI", "URL");

    private final ParserConfiguration parserConfiguration;
    // Feature 241 (T020) shape: the shared per-run ParseService; null on the standalone/test path (then the
    // local fixed-level parser is used). Sequential coordinator loops make a transient per-run field safe.
    private io.effective.retrieval.javaparse.ParseService parseService;

    /**
     * Feature 347 (FR-025a): byte-scan needles are BARE IDENTIFIERS, not {@code @Annotation}
     * spellings. The recogniser below matches an annotation's last name segment, so a
     * fully-qualified usage is recognised while containing no {@code @Name} substring; a needle set
     * spelled with the {@code @} would drop those files silently. Bare identifiers also cover the
     * import line and the legal {@code @ Name} whitespace form. False positives cost one parse and
     * change no output.
     */
    private static final String[] PARSE_NEEDLES = {
            "RestTemplate", "WebClient", "RestClient", "WebTestClient", "HttpServiceProxyFactory",
            "FeignClient", "HttpExchange"
    };

    public SpringHttpInvokesLinkExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    SpringHttpInvokesLinkExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    @Override
    public List<Link> extract(LinkContext context) {
        this.parseService = io.effective.retrieval.javaparse.ParseService.forRun(context);
        try {
            return extractLinks(context);
        } finally {
            this.parseService = null;
        }
    }

    private List<Link> extractLinks(LinkContext context) {
        ProjectProfile profile = context.projectProfile();
        Path projectRoot = profile.projectRoot().toAbsolutePath().normalize();
        String generationId = generationId(profile);
        List<Artifact> endpoints = context.artifacts().stream()
                .filter(artifact -> !SpringBeanIndex.stringListField(artifact, URL_PATTERNS).isEmpty())
                .sorted(Comparator.comparing(Artifact::id))
                .toList();
        SpringBeanIndex index = SpringBeanIndex.from(context.artifacts());
        List<Link> links = new ArrayList<>();
        for (Path sourceRoot : SpringSourceRoots.resolve(projectRoot, profile)) {
            for (Path file : javaFiles(sourceRoot, projectRoot, context::accepts)) {
                extractFile(projectRoot, file, endpoints, index, links, generationId, context);
            }
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    private void extractFile(Path projectRoot, Path file, List<Artifact> endpoints, SpringBeanIndex index,
            List<Link> links, String generationId, LinkContext context) {
        CompilationUnit unit;
        try {
            unit = parse(file);
        } catch (IOException | RuntimeException ex) {
            // SCOPE, stated exactly: this guard covers the PARSE CALL ONLY — an unreadable file, or a
            // JavaParser failure on input it cannot tokenise. It does NOT cover the walk below, and that is
            // deliberate rather than an oversight. RC-006 made evidence()'s missing-range case a THROW
            // precisely so a node without a source range is loud instead of quietly dropped; widening this
            // try over the walk would turn that assertion back into a silent per-file skip and re-create
            // the false-coverage shape RC-006 exists to refuse. SpringInjectionLinkExtractor, the sibling
            // this control flow is copied from, likewise lets a RuntimeException from its walk escape.
            // Parse-failure diagnostics are already emitted by those siblings over the same file set, so
            // this arm stays silent rather than double-reporting.
            return;
        }
        if (unit == null) {
            return;
        }
        String sourcePath = SpringBeanArtifactExtractor.relativize(projectRoot, file);
        String packageName = unit.getPackageDeclaration().map(d -> d.getName().asString()).orElse("");
        // FR-011 / S10: the htmlunit refusal is COMPILATION-UNIT-WIDE and computed once. A file importing
        // both clients mints zero Spring WebClient links — a knowing under-fire, chosen because per-receiver
        // disambiguation would need the import-aware type resolution this plugin deliberately does not have.
        boolean htmlunit = htmlunitCompilationUnit(unit);
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            clientCallLinks(call, unit, packageName, sourcePath, endpoints, index, generationId, context, htmlunit)
                    .forEach(links::add);
        }
        feignLinks(unit, packageName, sourcePath, endpoints, index, generationId, context).forEach(links::add);
    }

    private List<Link> clientCallLinks(MethodCallExpr call, CompilationUnit unit, String packageName,
            String sourcePath, List<Artifact> endpoints, SpringBeanIndex index, String generationId,
            LinkContext context, boolean htmlunit) {
        if (call.getArguments().isEmpty()) {
            return List.of(); // S11: no URI argument at all (this is also every `get()` / `post()` chain link).
        }
        Optional<MethodDeclaration> enclosingMethod = call.findAncestor(MethodDeclaration.class);
        if (enclosingMethod.isEmpty()) {
            return List.of(); // RC-003: the source is the enclosing java.method; there is no other source.
        }
        Optional<TypeDeclaration<?>> enclosingType = declaringType(enclosingMethod.get());
        if (enclosingType.isEmpty()) {
            return List.of(); // RC-003b: an anonymous class body declares no java.method — mint nothing.
        }
        Optional<RecoveredPath> recovered =
                recognisedClientSite(call, unit, enclosingMethod.get(), enclosingType.get(), htmlunit);
        if (recovered.isEmpty()) {
            return List.of(); // S5 / S6 / S10 / S11 / S16 / S17: not a site, or nothing recoverable.
        }
        Optional<String> sourceId = sourceMethodId(index, qualifiedName(enclosingType.get(), packageName),
                enclosingMethod.get());
        if (sourceId.isEmpty()) {
            return List.of(); // RC-003: 0 or >1 survivors → no link. NEVER fall back to java.class.
        }
        return rendezvous(sourceId.get(), recovered.get(), endpoints, sourcePath, generationId, context);
    }

    /**
     * <b>RC-003b</b> — the type that DECLARES {@code method}: its direct parent node, and only when that
     * parent is a {@link TypeDeclaration}. This is not an ancestor SEARCH, and the difference is the whole
     * point.
     *
     * <p>{@code findAncestor(ClassOrInterfaceDeclaration.class)} walks UP until something matches, so it
     * steps straight over an anonymous class body (a member list hanging off an {@code ObjectCreationExpr},
     * which is not a {@link TypeDeclaration} at all) and lands on the nearest enclosing named class. A client
     * call inside an anonymous {@code Runnable#run()} was therefore attributed to the OUTER class's
     * {@code run()} — a real, indexed {@code java.method} that contains no client call. Naming a specific
     * wrong sibling method is strictly worse than the {@code java.class} widening RC-003 forbids, so the
     * refusal is the point of this method.
     *
     * <p>The direct-parent rule is exactly {@code JavaSourceArtifactExtractor}'s own minting rule:
     * {@code java.method} artifacts are produced by walking {@code findAll(TypeDeclaration.class)} and
     * emitting one per {@code MethodDeclaration} MEMBER. So a type this returns is a type that really has
     * method artifacts, and a shape it refuses is a shape that really has none:
     * <ul>
     *   <li><b>anonymous class body</b> → parent is an {@code ObjectCreationExpr}; no {@code java.method}
     *       exists for its methods; refused, nothing minted.</li>
     *   <li><b>{@code enum} / {@code record}</b> → these ARE declared types and java-source DOES mint
     *       {@code java.method} for their methods, so they resolve. {@code ClassOrInterfaceDeclaration} does
     *       not match either one, which is why they previously mis-sourced (nested) or silently minted
     *       nothing (top-level).</li>
     *   <li><b>local class</b> → a real {@code TypeDeclaration}; resolves, and
     *       {@link #qualifiedName} reproduces java-source's spelling for it.</li>
     * </ul>
     */
    private static Optional<TypeDeclaration<?>> declaringType(MethodDeclaration method) {
        return method.getParentNode()
                .filter(TypeDeclaration.class::isInstance)
                .map(parent -> (TypeDeclaration<?>) parent);
    }

    /**
     * The recovered client path when {@code call} is a recognised client site, else empty. The two recognised
     * invocation forms differ in WHERE the type is read, and that difference is FR-012a: {@code RestTemplate}
     * types its IMMEDIATE receiver, Spring {@code WebClient} types the CHAIN ROOT.
     */
    private Optional<RecoveredPath> recognisedClientSite(MethodCallExpr call, CompilationUnit unit,
            MethodDeclaration enclosingMethod, TypeDeclaration<?> enclosingType, boolean htmlunit) {
        if (REST_TEMPLATE_URI_METHODS.contains(call.getNameAsString())
                && receiverIdentifier(call)
                        .flatMap(name -> declaredTypeOf(name, enclosingMethod, enclosingType))
                        .filter(type -> REST_TEMPLATE.equals(simpleTypeName(type)))
                        .isPresent()) {
            return recoverPath(call.getArgument(0), unit, enclosingMethod, 0);
        }
        if (!htmlunit
                && WEB_CLIENT_URI_METHODS.contains(call.getNameAsString())
                && chainRootIdentifier(call)
                        .flatMap(name -> declaredTypeOf(name, enclosingMethod, enclosingType))
                        .filter(type -> WEB_CLIENT.equals(simpleTypeName(type)))
                        .isPresent()) {
            return recoverWebClientPath(call.getArgument(0), unit, enclosingMethod);
        }
        return Optional.empty();
    }

    /**
     * FR-008/FR-016: one link per endpoint whose STORED {@code urlPatterns} contains a character-equal entry,
     * plus {@link #DIAGNOSTIC_AMBIGUOUS} when there is more than one. Zero matches mints nothing and emits
     * nothing (no empty-target edge, no diagnostic — the string-join precedent).
     */
    private List<Link> rendezvous(String sourceId, RecoveredPath recovered, List<Artifact> endpoints,
            String sourcePath, String generationId, LinkContext context) {
        List<Link> links = new ArrayList<>();
        List<Artifact> matches = new ArrayList<>();
        for (Artifact endpoint : endpoints) {
            matchedPattern(endpoint, recovered.path()).ifPresent(pattern -> {
                matches.add(endpoint);
                links.add(link(sourceId, endpoint, recovered, pattern, sourcePath, generationId));
            });
        }
        if (matches.size() > 1) {
            context.emit(ambiguous(sourceId, recovered.path(), matches, sourcePath, generationId));
        }
        return links;
    }

    // ===== receiver typing (A5/D5: same-compilation-unit, simple names only) =====

    /** The immediate receiver identifier for {@code x.m(...)} / {@code this.x.m(...)}; empty otherwise. */
    private static Optional<String> receiverIdentifier(MethodCallExpr call) {
        Optional<Expression> scope = call.getScope();
        if (scope.isEmpty()) {
            return Optional.empty();
        }
        Expression expression = scope.get();
        if (expression instanceof NameExpr name) {
            return Optional.of(name.getNameAsString());
        }
        if (expression instanceof FieldAccessExpr fieldAccess && fieldAccess.getScope() instanceof ThisExpr) {
            return Optional.of(fieldAccess.getNameAsString());
        }
        return Optional.empty();
    }

    /**
     * The declared type TEXT of {@code identifier} at the call site, resolved same-compilation-unit only:
     * enclosing-callable locals shadow parameters, which shadow the enclosing type's fields (D5). There is
     * no super-type field seeding and no cross-file resolution.
     *
     * <p><b>0 or &gt;1 distinct type texts at the winning level → empty</b>, so an ambiguous receiver mints
     * nothing rather than guessing.
     */
    private static Optional<String> declaredTypeOf(String identifier, MethodDeclaration enclosingMethod,
            TypeDeclaration<?> enclosingType) {
        Set<String> locals = new LinkedHashSet<>();
        for (VariableDeclarationExpr declaration : enclosingMethod.findAll(VariableDeclarationExpr.class)) {
            for (VariableDeclarator variable : declaration.getVariables()) {
                if (identifier.equals(variable.getNameAsString())) {
                    locals.add(variable.getType().asString());
                }
            }
        }
        if (!locals.isEmpty()) {
            return unique(locals);
        }
        Set<String> parameters = new LinkedHashSet<>();
        for (Parameter parameter : enclosingMethod.getParameters()) {
            if (identifier.equals(parameter.getNameAsString())) {
                parameters.add(parameter.getType().asString());
            }
        }
        if (!parameters.isEmpty()) {
            return unique(parameters);
        }
        Set<String> fields = new LinkedHashSet<>();
        for (FieldDeclaration field : enclosingType.getFields()) {
            for (VariableDeclarator variable : field.getVariables()) {
                if (identifier.equals(variable.getNameAsString())) {
                    fields.add(variable.getType().asString());
                }
            }
        }
        return unique(fields);
    }

    // ===== URI recovery (FR-004 rows S1–S6, S12, S13, S16, S17) =====

    /**
     * The URI-argument entry point: S18 (FR-022) is permitted here and ONLY here — see
     * {@link #fromSingleAssignmentLocal} for why that bound is load-bearing rather than timid.
     */
    private Optional<RecoveredPath> recoverPath(Expression argument, CompilationUnit unit,
            MethodDeclaration enclosingMethod, int unwrapDepth) {
        return recoverPath(argument, unit, enclosingMethod, unwrapDepth, true);
    }

    private Optional<RecoveredPath> recoverPath(Expression argument, CompilationUnit unit,
            MethodDeclaration enclosingMethod, int unwrapDepth, boolean allowLocal) {
        Optional<Expression> unwrapped = uriWrapperArgument(argument);
        if (unwrapped.isPresent()) {
            if (unwrapDepth > 0) {
                return Optional.empty(); // S12: deeper than one unwrap is unresolvable (S5).
            }
            // FR-022 stops at the ARGUMENT position: the unwrapped expression of `URI.create(x)` is not
            // itself "a URI argument that is a local variable", so S18 is switched off inside the unwrap.
            return recoverPath(unwrapped.get(), unit, enclosingMethod, unwrapDepth + 1, false)
                    .map(recovered -> new RecoveredPath(recovered.path(), "S12", recovered.evidenceNode()));
        }
        if (argument instanceof BinaryExpr binary && binary.getOperator() == BinaryExpr.Operator.PLUS) {
            // S13: only the RIGHTMOST operand of a '+' chain is considered; earlier operands are ignored.
            // S13a — that discard is sound ONLY because the discarded prefix is a runtime base this
            // extractor cannot see (`base + PING_PATH`). When the prefix is compile-time known AND
            // contributes path characters, the discard becomes a silent falsehood: `"/legacy" + PING_PATH`
            // requests /legacy/api/system/ping and would be minted against the /api/system/ping contract, a
            // DIFFERENT contract. Over-firing is FR-006's named principal risk, so refuse rather than mint.
            // A bare absolute base contributes no path characters and still mints — see the predicate.
            if (discardedCompileTimePrefix(binary.getLeft(), unit, enclosingMethod)) {
                return Optional.empty();
            }
            Expression right = binary.getRight();
            if (right instanceof StringLiteralExpr literal) {
                return fromLiteral(literal, "S2");
            }
            if (right instanceof NameExpr name) {
                // Deliberately fromConstant ONLY, never S18: a concat OPERAND is not the URI argument, and
                // `nonFinalLocalWithLiteralInitializer_mintsZeroLinks` is the standing test that says so.
                return fromConstant(name, unit, enclosingMethod, "S1");
            }
            return Optional.empty();
        }
        if (argument instanceof StringLiteralExpr literal) {
            return fromLiteral(literal, "S3");
        }
        if (argument instanceof NameExpr name) {
            Optional<RecoveredPath> constant = fromConstant(name, unit, enclosingMethod, "S4");
            if (constant.isPresent() || !allowLocal) {
                return constant;
            }
            return fromSingleAssignmentLocal(name, unit, enclosingMethod);
        }
        // S5 (variable/method call), S16 (String.format / formatted / MessageFormat), S17 (non-literal or
        // cross-compilation-unit constant): nothing is recovered and nothing is guessed (FR-006).
        return Optional.empty();
    }

    /**
     * <b>S13a</b> — true when S13's discarded left operand is a prefix this extractor CAN read at compile
     * time AND that prefix contributes characters to the request path, i.e. exactly when the discard
     * provably changes what was requested.
     *
     * <p>The gate is deliberately "is it compile-time known", not {@link #pathShaped}: {@code "/"} and
     * {@code "legacy"} are not path-shaped, yet {@code "/" + PING_PATH} requests {@code //api/system/ping}
     * and {@code "legacy" + PING_PATH} requests {@code legacy/api/system/ping} — both different contracts.
     * The empty carve-out is not a nicety either: {@code "" + PING_PATH} provably does NOT change the
     * requested path, so refusing it would be an under-fire with no defect behind it.
     *
     * <p><b>An absolute base is NOT refused</b>, and the carve-out is narrow. {@code "http://host"} folds,
     * but it contributes AUTHORITY characters, not path characters: the request it describes really does
     * have path {@code /api/system/ping}, on a host FR-014 explicitly declines to assert. Refusing it would
     * be an under-fire. So a folded prefix carrying {@code ://} is admitted <b>only when nothing follows
     * the authority</b> — {@code "http://host/legacy" + PING_PATH} really does request
     * {@code /legacy/api/system/ping} and is refused like any other path prefix.
     *
     * <p>That authority test is a REFUSAL predicate, not the scheme-stripping recovery FR-017a forbids: it
     * decides whether to mint nothing, and never contributes a character to a recovered path.
     *
     * <p>Folding the whole chain into {@code "/legacy/api/system/ping"} and matching THAT would be the
     * richer answer, and it is a deliberate non-choice: it is a new recovery row, not a refusal, and it
     * would need its own corpus evidence before being turned on.
     */
    private static boolean discardedCompileTimePrefix(Expression left, CompilationUnit unit,
            MethodDeclaration enclosingMethod) {
        return compileTimeString(left, unit, enclosingMethod)
                .filter(value -> !value.isEmpty())
                .filter(SpringHttpInvokesLinkExtractor::contributesPathCharacters)
                .isPresent();
    }

    /**
     * S13a — true when a non-empty folded prefix contributes characters to the REQUEST PATH. Everything
     * does, except a bare absolute base: for a value carrying {@code ://}, only what follows the authority
     * is path, so {@code "http://host"} contributes nothing and {@code "http://host/legacy"} contributes
     * {@code /legacy}.
     */
    private static boolean contributesPathCharacters(String folded) {
        int scheme = folded.indexOf("://");
        return scheme < 0 || folded.indexOf('/', scheme + 3) >= 0;
    }

    /**
     * S13a — the compile-time String value of {@code expression} when the WHOLE expression folds: a String
     * literal, a same-compilation-unit {@code final String} constant (FR-005's rule, reused rather than
     * re-implemented), or a {@code +} chain of those. Anything else — a method call, a parameter, a
     * non-final local — is a runtime value and folds to empty, which is what makes the S13 discard sound.
     */
    private static Optional<String> compileTimeString(Expression expression, CompilationUnit unit,
            MethodDeclaration enclosingMethod) {
        if (expression instanceof StringLiteralExpr literal) {
            return Optional.of(literal.asString());
        }
        if (expression instanceof NameExpr name) {
            return resolveConstant(name.getNameAsString(), unit, enclosingMethod);
        }
        if (expression instanceof BinaryExpr binary && binary.getOperator() == BinaryExpr.Operator.PLUS) {
            return compileTimeString(binary.getLeft(), unit, enclosingMethod)
                    .flatMap(prefix -> compileTimeString(binary.getRight(), unit, enclosingMethod)
                            .map(suffix -> prefix + suffix));
        }
        return Optional.empty();
    }

    /**
     * <b>FR-022 / S18</b> — the URI argument is a LOCAL VARIABLE assigned <b>exactly once</b>, in the
     * <b>same method</b> as the call site, from an initializer that is itself recoverable under S1–S4 /
     * S12 / S13. The recovered path is whatever that initializer recovers; the S-row reported on the
     * evidence is {@code S18} so a reader can tell this hop from a direct fold.
     *
     * <p><b>Why it exists.</b> SC-011's real witness is not the direct concatenation the facts pack
     * described. dhis2-core's {@code SyncUtils.java:284} writes
     * {@code String url = settings.getRemoteInstanceUrl() + PING_PATH;} and passes {@code url} to
     * {@code restTemplate.exchange(...)} fourteen lines later at {@code :298}. Without S18 the feature has
     * ZERO real-world witnesses across twelve corpora and is fixture-only.
     *
     * <p><b>Every clause of the refusal is a separate over-fire this closes:</b>
     * <ul>
     *   <li><b>Not a parameter.</b> The other three measured dhis2 client sites take the URL as a method
     *       parameter ({@code DefaultSynchronizationManager:191}, {@code SmsGateway:112},
     *       {@code HtmlPushAnalyticsJob:195}). Resolving those is inter-procedural and out of scope at any
     *       reasonable cost — a parameter's value is whatever some caller passed, which this extractor
     *       cannot see. Checked FIRST, because a parameter shadows nothing and would otherwise fall
     *       through the declaration scan as "declared zero times" only by accident.</li>
     *   <li><b>Declared exactly once inside this method.</b> A field, an enclosing-scope variable, or a
     *       name declared in two branches is not a single compile-time value. Zero declarations is the
     *       field / other-scope case; more than one is ambiguous. Both refuse.</li>
     *   <li><b>Never reassigned.</b> Single-assignment is measured across the WHOLE method body, not up to
     *       the call site: this extractor does no control-flow analysis, so it cannot know whether a
     *       textually-later {@code url = …} runs before the call on some path (a loop, a retry, a
     *       {@code goto}-shaped {@code while(true)}). Treating "assigned after the call" as safe would be
     *       a flow claim nothing here can justify. {@code +=} and the other compound operators count as
     *       assignments, because {@link AssignExpr} models all of them; see {@link #reassignedIn} for why
     *       {@code ++}/{@code --} are deliberately NOT checked.</li>
     *   <li><b>The initializer must recover WITHOUT S18.</b> Passing {@code allowLocal = false} into the
     *       initializer's recovery is what bounds this to ONE hop: a local initialized from another local
     *       recovers nothing, so there is no chain to walk, no cycle to detect ({@code String a = b;
     *       String b = a;}), and no depth budget to tune.</li>
     * </ul>
     *
     * <p>The declared TYPE is deliberately not constrained. {@code String}, {@code var} and {@code URI}
     * locals are all admissible because the gate is whether the INITIALIZER recovers — an {@code int}
     * local recovers nothing anyway, so a type check would only add a second, redundant vocabulary.
     *
     * <p>This applies to every recognised client family that has a URI ARGUMENT — {@code RestTemplate}
     * (FR-013's closed method list) and Spring {@code WebClient} (both the direct {@code .uri(url)} form
     * and the {@code .path(url)} call inside a URI-builder lambda), since all of them route through
     * {@link #recoverPath}. It cannot apply to Feign (S9), which is a DECLARATION: its path comes from a
     * mapping annotation and there is no argument expression to resolve.
     */
    private Optional<RecoveredPath> fromSingleAssignmentLocal(NameExpr name, CompilationUnit unit,
            MethodDeclaration enclosingMethod) {
        String identifier = name.getNameAsString();
        for (Parameter parameter : enclosingMethod.getParameters()) {
            if (identifier.equals(parameter.getNameAsString())) {
                return Optional.empty(); // inter-procedural; refused (FR-022).
            }
        }
        List<VariableDeclarator> declared = new ArrayList<>();
        for (VariableDeclarationExpr declaration : enclosingMethod.findAll(VariableDeclarationExpr.class)) {
            for (VariableDeclarator variable : declaration.getVariables()) {
                if (identifier.equals(variable.getNameAsString())) {
                    declared.add(variable);
                }
            }
        }
        if (declared.size() != 1 || reassignedIn(enclosingMethod, identifier)) {
            return Optional.empty();
        }
        return declared.getFirst().getInitializer()
                .flatMap(initializer -> recoverPath(initializer, unit, enclosingMethod, 0, false))
                .map(recovered -> new RecoveredPath(recovered.path(), "S18", recovered.evidenceNode()));
    }

    /**
     * FR-022: any assignment to {@code identifier} anywhere in the method. {@link AssignExpr} covers
     * {@code =} and every compound operator ({@code +=}, …), which is the whole reachable vocabulary here.
     *
     * <p>An {@code ++}/{@code --} arm was written and then DELETED (final review I4). It could not fire:
     * this predicate only decides anything for a local whose initializer goes on to recover a path-shaped
     * {@code String}, and {@code String url = "/api/x"; url++;} does not compile. An arm no fixture can turn
     * red is the false-coverage shape RC-006's missing-range branch was deleted for one screen up; keeping
     * it here while citing that rule there would have been the inconsistency, not the safety.
     */
    private static boolean reassignedIn(MethodDeclaration enclosingMethod, String identifier) {
        for (AssignExpr assign : enclosingMethod.findAll(AssignExpr.class)) {
            if (assign.getTarget() instanceof NameExpr target
                    && identifier.equals(target.getNameAsString())) {
                return true;
            }
        }
        return false;
    }

    /** S12: the single argument of {@code new URI(x)} / {@code new URL(x)} / {@code URI.create(x)}. */
    private static Optional<Expression> uriWrapperArgument(Expression expression) {
        if (expression instanceof ObjectCreationExpr creation
                && URI_WRAPPER_TYPES.contains(simpleTypeName(creation.getType().asString()))
                && creation.getArguments().size() == 1) {
            return Optional.of(creation.getArgument(0));
        }
        if (expression instanceof MethodCallExpr call
                && "create".equals(call.getNameAsString())
                && call.getArguments().size() == 1
                && call.getScope().filter(scope -> scope instanceof NameExpr name
                        && URI_WRAPPER_TYPES.contains(name.getNameAsString())).isPresent()) {
            return Optional.of(call.getArgument(0));
        }
        return Optional.empty();
    }

    private static Optional<RecoveredPath> fromLiteral(StringLiteralExpr literal, String shape) {
        return pathShaped(literal.asString()).map(path -> new RecoveredPath(path, shape, literal));
    }

    private static Optional<RecoveredPath> fromConstant(NameExpr name, CompilationUnit unit,
            MethodDeclaration enclosingMethod, String shape) {
        return resolveConstant(name.getNameAsString(), unit, enclosingMethod)
                .flatMap(SpringHttpInvokesLinkExtractor::pathShaped)
                .map(path -> new RecoveredPath(path, shape, name));
    }

    /**
     * FR-005: a constant is resolvable iff it is declared in the SAME compilation unit as the call site, is
     * {@code final} (fields: {@code static final}), is typed {@code String}, and its initializer is a String
     * literal. There is no symbol solver, so a cross-compilation-unit constant resolves to nothing (S17).
     * More than one distinct candidate value → empty.
     */
    private static Optional<String> resolveConstant(String identifier, CompilationUnit unit,
            MethodDeclaration enclosingMethod) {
        Set<String> values = new LinkedHashSet<>();
        for (FieldDeclaration field : unit.findAll(FieldDeclaration.class)) {
            if (!field.isFinal() || !field.isStatic()) {
                continue;
            }
            collectStringLiteralValues(field.getVariables(), identifier, values);
        }
        for (VariableDeclarationExpr declaration : enclosingMethod.findAll(VariableDeclarationExpr.class)) {
            if (!declaration.isFinal()) {
                continue;
            }
            collectStringLiteralValues(declaration.getVariables(), identifier, values);
        }
        return unique(values);
    }

    private static void collectStringLiteralValues(List<VariableDeclarator> variables, String identifier,
            Set<String> values) {
        for (VariableDeclarator variable : variables) {
            if (!identifier.equals(variable.getNameAsString())
                    || !"String".equals(simpleTypeName(variable.getType().asString()))) {
                continue;
            }
            variable.getInitializer()
                    .filter(Expression::isStringLiteralExpr)
                    .map(initializer -> initializer.asStringLiteralExpr().asString())
                    .ifPresent(values::add);
        }
    }

    /**
     * Client-side normalisation is {@code normalizeLeading} ONLY (FR-007) — the shared helper the server
     * side composed {@code urlPatterns} with (D4). An absolute URI ({@code ://}) recovers nothing rather
     * than having a path extracted from it (S6/FR-017a: no scheme stripping, no query/fragment stripping),
     * and an empty / bare-root / non-path-shaped string is refused.
     */
    private static Optional<String> pathShaped(String raw) {
        if (raw == null || raw.contains("://")) {
            return Optional.empty();
        }
        String normalized = SpringEndpointArtifactExtractor.normalizeLeading(raw);
        if (normalized.isEmpty() || "/".equals(normalized) || !normalized.startsWith("/")) {
            return Optional.empty();
        }
        return Optional.of(normalized);
    }

    // ===== Spring WebClient (P3, S7/S8/S10 — SYNTHETIC evidence only, FR-011) =====

    /**
     * FR-012a — <b>the chain ROOT, not the immediate receiver.</b> Idiomatic Spring is
     * {@code webClient.get().uri("/path")}, where {@code .uri(…)}'s immediate receiver is the
     * {@code RequestHeadersUriSpec} returned by {@code .get()} — NOT a {@code WebClient}. A rule requiring
     * the immediate receiver's simple name to be {@code WebClient} would therefore match no idiomatic call
     * site at all, while still matching {@code webClient.uri(…)}, a shape the framework does not offer.
     *
     * <p>So this walks LEFT down the method-call chain to its root expression and returns that root's
     * identifier. Intermediate method names ({@code get}, {@code post}, {@code put}, {@code patch},
     * {@code delete}, {@code method}, {@code mutate}, …) are deliberately unconstrained.
     */
    private static Optional<String> chainRootIdentifier(MethodCallExpr call) {
        Expression scope = call.getScope().orElse(null);
        while (scope instanceof MethodCallExpr inner) {
            scope = inner.getScope().orElse(null);
        }
        if (scope instanceof NameExpr name) {
            return Optional.of(name.getNameAsString());
        }
        if (scope instanceof FieldAccessExpr fieldAccess && fieldAccess.getScope() instanceof ThisExpr) {
            return Optional.of(fieldAccess.getNameAsString());
        }
        return Optional.empty();
    }

    /**
     * The {@code .uri(…)} argument: S8 when it is a URI-builder lambda carrying a compile-time
     * {@code .path("<literal>")} (or path constant), otherwise the S1–S6/S12 String recovery S7 delegates to.
     * The measured dhis2 shape {@code .uri(uriBuilder -> URI.create(targetUri))} has no {@code .path(…)} and
     * recovers nothing, which is S5.
     */
    private Optional<RecoveredPath> recoverWebClientPath(Expression argument, CompilationUnit unit,
            MethodDeclaration enclosingMethod) {
        if (!(argument instanceof LambdaExpr lambda)) {
            return recoverPath(argument, unit, enclosingMethod, 0);
        }
        List<RecoveredPath> candidates = new ArrayList<>();
        for (MethodCallExpr call : lambda.findAll(MethodCallExpr.class)) {
            if (!URI_BUILDER_PATH.equals(call.getNameAsString()) || call.getArguments().size() != 1) {
                continue;
            }
            recoverPath(call.getArgument(0), unit, enclosingMethod, 0)
                    .map(recovered -> new RecoveredPath(recovered.path(), "S8", recovered.evidenceNode()))
                    .ifPresent(candidates::add);
        }
        // More than one recoverable .path(...) in one builder is not a single compile-time path; refuse
        // rather than pick, the same way an ambiguous receiver type refuses.
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    /**
     * FR-011 / S10 — the htmlunit refusal, deliberately COMPILATION-UNIT-WIDE: true when the unit imports or
     * fully-qualifies any type whose name contains {@code htmlunit}. keycloak's three measured
     * {@code WebClient} hits are all {@code org.htmlunit.WebClient}; no measured corpus file imports both.
     */
    private static boolean htmlunitCompilationUnit(CompilationUnit unit) {
        for (ImportDeclaration declaration : unit.getImports()) {
            if (declaration.getNameAsString().contains(HTMLUNIT)) {
                return true;
            }
        }
        return unit.findAll(ClassOrInterfaceType.class).stream()
                        .anyMatch(type -> type.asString().contains(HTMLUNIT))
                || unit.findAll(Name.class).stream().anyMatch(name -> name.asString().contains(HTMLUNIT));
    }

    // ===== Feign (P3, S9 — SYNTHETIC evidence only, FR-010) =====

    /**
     * S9 — a {@code @FeignClient} type is a DECLARATION site, not an invocation site: each of its mapped
     * methods declares an HTTP request whose path is
     * {@code composePaths(class-level Feign path, method mapping path)}. Those are the SAME widened helpers
     * (D4) the server side stored {@code urlPatterns} with, called rather than re-implemented — two copies
     * of a join rule that must agree is the two-vocabulary defect shape.
     *
     * <p>The Feign interface is never itself a {@code spring.endpoint} (the endpoint extractor skips
     * interfaces); it is only ever a client source, and the source id is still the enclosing
     * {@code java.method} for the mapped method (RC-003).
     */
    private List<Link> feignLinks(CompilationUnit unit, String packageName, String sourcePath,
            List<Artifact> endpoints, SpringBeanIndex index, String generationId, LinkContext context) {
        List<Link> links = new ArrayList<>();
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            Optional<AnnotationExpr> feign = type.getAnnotations().stream()
                    .filter(annotation -> FEIGN_CLIENT.equals(annotation.getName().getIdentifier()))
                    .findFirst();
            if (feign.isEmpty()) {
                continue;
            }
            List<String> classPaths = feignClassPaths(feign.get());
            String typeFqn = qualifiedName(type, packageName);
            for (MethodDeclaration method : type.getMethods()) {
                feignMethodLinks(method, classPaths, typeFqn, sourcePath, endpoints, index, generationId,
                        context).forEach(links::add);
            }
        }
        return links;
    }

    private List<Link> feignMethodLinks(MethodDeclaration method, List<String> classPaths, String typeFqn,
            String sourcePath, List<Artifact> endpoints, SpringBeanIndex index, String generationId,
            LinkContext context) {
        for (AnnotationExpr annotation : method.getAnnotations()) {
            SpringEndpointArtifactExtractor.MappingAnnotation mapping =
                    SpringEndpointArtifactExtractor.parseMapping(annotation);
            if (mapping == null) {
                continue;
            }
            Optional<String> sourceId = sourceMethodId(index, typeFqn, method);
            if (sourceId.isEmpty()) {
                return List.of(); // RC-003 again: no java.method source, no link, no java.class fallback.
            }
            List<Link> links = new ArrayList<>();
            for (String composed : SpringEndpointArtifactExtractor.composePaths(classPaths, mapping.paths())) {
                pathShaped(composed)
                        .map(path -> new RecoveredPath(path, "S9", annotation))
                        .ifPresent(recovered -> links.addAll(rendezvous(sourceId.get(), recovered, endpoints,
                                sourcePath, generationId, context)));
            }
            return links; // the FIRST mapping annotation decides, mirroring methodLevelMapping.
        }
        return List.of(); // a mapping-less Feign method declares no request (the server-side rule, mirrored).
    }

    /**
     * The class-level Feign {@code path} attribute, when present. {@code @FeignClient("svc")} and
     * {@code @FeignClient(name = "svc")} name a SERVICE, not a path, and contribute no path segment — only
     * an explicit {@code path = "…"} does.
     */
    private static List<String> feignClassPaths(AnnotationExpr annotation) {
        if (!(annotation instanceof NormalAnnotationExpr normal)) {
            return List.of();
        }
        for (MemberValuePair pair : normal.getPairs()) {
            if ("path".equals(pair.getNameAsString())
                    && pair.getValue() instanceof StringLiteralExpr literal) {
                return List.of(literal.asString());
            }
        }
        return List.of();
    }

    // ===== rendezvous =====

    /** FR-008: character-for-character equality against a stored {@code urlPatterns} entry. Nothing else. */
    private static Optional<String> matchedPattern(Artifact endpoint, String clientPath) {
        return SpringBeanIndex.stringListField(endpoint, URL_PATTERNS).stream()
                .filter(clientPath::equals)
                .findFirst();
    }

    /**
     * RC-003: the enclosing {@code java.method} artifact id, looked up (never minted) through
     * {@link SpringBeanIndex#methodsFor} and then narrowed by the normalised source-text parameter
     * spelling {@code ArtifactIds.javaMethod} was built from. {@code methodsFor} is a PREFIX query that
     * returns every overload id-sorted, so taking the first element would source an arbitrary overload.
     */
    static Optional<String> sourceMethodId(SpringBeanIndex index, String typeFqn,
            MethodDeclaration method) {
        List<String> parameterTypes = method.getParameters().stream()
                .map(SpringHttpInvokesLinkExtractor::parameterTypeForSignature)
                .toList();
        String expected = typeFqn + "#" + method.getNameAsString()
                + "(" + String.join(",", parameterTypes) + ")";
        List<Artifact> survivors = index.methodsFor(typeFqn, method.getNameAsString()).stream()
                .filter(artifact -> expected.equals(artifact.qualifiedName()))
                .toList();
        return survivors.size() == 1 ? Optional.of(survivors.getFirst().id()) : Optional.empty();
    }

    private Link link(String sourceId, Artifact endpoint, RecoveredPath recovered, String matchedPattern,
            String sourcePath, String generationId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        // FR-017: exactly these two keys in v1. Never 343's invocationForm / targetResolution (those are
        // `calls` facets), never a clientMethod key (FR-015: matching is path-only).
        fields.put(FIELD_CLIENT_PATH, recovered.path());
        fields.put(FIELD_MATCHED_PATTERN, matchedPattern);
        Evidence evidence = evidence(recovered, sourcePath);
        return new Link(sourceId + ":" + LINK_TYPE + ":" + endpoint.id(), sourceId, endpoint.id(), LINK_TYPE,
                Confidence.INFERRED,
                "Spring HTTP client path " + recovered.path() + " matches " + endpoint.kind()
                        + " urlPatterns",
                fields, PRODUCER, generationId, List.of(evidence));
    }

    /**
     * FR-016 — the ambiguity WARN. Copies {@code SpringEndpointLinkExtractor.ambiguous}'s SHAPE (WARN, the
     * affected ids, a details map) but NOT its resolution: that extractor picks the lexicographically
     * smallest handler overload because exactly one method handles an endpoint, whereas two endpoints
     * declaring one path are two live HTTP contracts and both are kept. Emitted through
     * {@code context.emit(...)} — the {@code LinkExtractor} SPI is {@code List<Link> extract(LinkContext)}
     * and has no {@code Consumer<Diagnostic>} parameter to copy.
     */
    private Diagnostic ambiguous(String sourceId, String clientPath, List<Artifact> matches, String sourcePath,
            String generationId) {
        List<String> endpointIds = matches.stream().map(Artifact::id).toList();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", sourceId);
        details.put("clientPath", clientPath);
        details.put("endpointIds", endpointIds);
        String kinds = String.join(", ", matches.stream().map(Artifact::kind).distinct().sorted().toList());
        String message = "Client path " + clientPath + " matches " + endpointIds.size()
                + " endpoint contracts (" + kinds + "); one spring.http.invokes link was minted per endpoint.";
        return new Diagnostic(DIAGNOSTIC_AMBIGUOUS, DiagnosticSeverity.WARN, message, endpointIds, sourcePath,
                List.of(), "Confirm which contract this client targets; these endpoints declare the same path.",
                generationId, PRODUCER, details);
    }

    /**
     * RC-006 / plan Q2: the range is ALWAYS present — {@code JavaParserBackend} never disables
     * {@code storeTokens}, so every node parsed from source under this plugin's only input path carries
     * one. A {@code FILE_LEVEL}+{@code HEURISTIC} fallback arm would be unreachable, and an unreachable
     * arm with no test is the false-coverage shape this repository has shipped before; the plan resolved
     * it as DELETE, so the absence is asserted rather than branched on.
     */
    private Evidence evidence(RecoveredPath recovered, String sourcePath) {
        Range range = recovered.evidenceNode().getRange().orElseThrow(
                () -> new IllegalStateException("recovered path node has no source range: " + recovered.path()));
        return new Evidence(PRODUCER, sourcePath, range.begin.line, range.end.line, "",
                "Spring HTTP client path recovered as " + recovered.shape(), Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE);
    }

    // ===== plumbing =====

    private CompilationUnit parse(Path file) throws IOException {
        if (parseService != null
                && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
            return null;
        }
        if (parseService != null) {
            io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
            return parsed.success() ? parsed.compilationUnit().orElse(null) : null;
        }
        ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
        return result.isSuccessful() ? result.getResult().orElse(null) : null;
    }

    static List<Path> javaFiles(Path root, Path projectRoot, Predicate<String> accept) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.toString().contains("/target/"))
                    .filter(path -> accept.test(SpringBeanArtifactExtractor.relativize(projectRoot, path)))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    /** {@code JavaDeclarationArtifactFactory}'s signature spelling: trimmed, whitespace-collapsed, varargs-marked. */
    private static String parameterTypeForSignature(Parameter parameter) {
        String type = parameter.getType().asString().trim().replaceAll("\\s+", " ");
        return parameter.isVarArgs() ? type + "..." : type;
    }

    /** The simple name of a declared-type TEXT: generics dropped, package qualifier dropped. */
    private static String simpleTypeName(String typeText) {
        String text = typeText == null ? "" : typeText.trim();
        int generic = text.indexOf('<');
        if (generic >= 0) {
            text = text.substring(0, generic).trim();
        }
        int dot = text.lastIndexOf('.');
        return dot < 0 ? text : text.substring(dot + 1);
    }

    private static Optional<String> unique(Set<String> values) {
        return values.size() == 1 ? Optional.of(values.iterator().next()) : Optional.empty();
    }

    /**
     * RC-003b — the declaring-type spelling {@code ArtifactIds.javaMethod} was built from. Feature 519: taken from
     * java-source's published rule ({@link JavaTypeNames}) rather than a mirrored copy. The copy stopped at the
     * first non-type parent, as java-source did then, and spelled a local class {@code <package>.Local}; when
     * java-source began storing it as {@code <package>.Outer.Local}, the copy's lookup found no method and the
     * link was silently dropped. Agreeing with the artifact ids is the requirement, so the rule is shared.
     */
    private static String qualifiedName(TypeDeclaration<?> type, String packageName) {
        return JavaTypeNames.qualifiedName(type, packageName);
    }

    static String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }

    /** The compile-time-recovered client path, the FR-004 row it came from, and the node proving it. */
    private record RecoveredPath(String path, String shape, Node evidenceNode) {
    }
}
