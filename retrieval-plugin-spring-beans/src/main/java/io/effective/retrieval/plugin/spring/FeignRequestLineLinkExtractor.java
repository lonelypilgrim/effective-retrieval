package io.effective.retrieval.plugin.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 522 — native OpenFeign {@code @RequestLine} client methods link to the route endpoint they call (in
 * practice a JAX-RS resource method or a Spring handler mapping), as {@code feign.http.invokes}.
 *
 * <p><b>A distinct contract from {@code spring.http.invokes} (344), on purpose.</b> That join is a
 * character-for-character path match with no verb check over every artifact carrying {@code urlPatterns}
 * (367). This one:
 * <ul>
 *   <li>reads a declaration, not an invocation: an interface method's literal {@code VERB SP path} (FR-001);</li>
 *   <li>normalises both sides through {@link FeignPaths} (FR-002), so client and server may name a path variable
 *       differently, but a variable never equals a literal segment;</li>
 *   <li>checks the verb from the endpoint's documented fields, never its kind (FR-003, plan D5): the verb must
 *       be in {@code httpMethods} ∪ {@code derivedHttpMethods}, and an EMPTY {@code httpMethods} is an
 *       unconstrained route that accepts every verb. The JAX-RS producer never mints an endpoint with empty
 *       verbs (locators are not endpoints, 350 FR-015), so the empty case is a Spring mapping or a servlet-style
 *       route in practice;</li>
 *   <li>mints one link per matched endpoint, plus a {@link #DIAGNOSTIC_AMBIGUOUS} WARN when there are several.</li>
 * </ul>
 *
 * <p><b>Kind-agnostic, by 367's boundary (R-2, {@code SpringHttpInvokesBoundaryTest}).</b> The candidates are
 * every artifact carrying a non-empty {@code urlPatterns}, the same population 344 selects, and no endpoint-kind
 * string appears here: a two-kind allowlist is the closed-set defect 367 removed. Cross-plugin input goes only
 * through the documented route fields (Principle I); nothing here imports the jaxrs plugin.
 *
 * <p><b>Source selection is 344's rule (RC-003), shared, not copied.</b> The site's own {@code java.method}
 * artifact is looked up by {@link SpringHttpInvokesLinkExtractor#sourceMethodId}; no survivor mints nothing,
 * and there is no {@code java.class} fallback.
 *
 * <p>The link asserts the same HTTP route contract only, never host, port, base URL, authentication, or that
 * the call executes. Confidence is {@link Confidence#INFERRED}: the relationship is a path-string join.
 *
 * <p>Every link and both diagnostics are recomputed from the whole artifact set on each run, which is what
 * makes the incremental result equal a fresh index (FR-007, plan R2). The per-run {@code parseService} field
 * is the only state, and it is cleared after each run.
 */
public class FeignRequestLineLinkExtractor implements LinkExtractor {

    static final String LINK_TYPE = "feign.http.invokes";
    /** The link's request-line verb, client path and matched endpoint pattern (529 serves all three). */
    static final String FIELD_VERB = "verb";
    static final String FIELD_CLIENT_PATH = "clientPath";
    static final String FIELD_MATCHED_PATTERN = "matchedPattern";
    /** FR-003: one site matching more than one endpoint (WARN; every endpoint still gets its link). */
    static final String DIAGNOSTIC_AMBIGUOUS = "feign.http.invokes_ambiguous";
    /** FR-005: a {@code @RequestLine} whose value is not a string literal (INFO; no link, no folding). */
    static final String DIAGNOSTIC_NOT_LITERAL = "feign.request_line_not_literal";

    private static final String PRODUCER = "spring-beans";
    /** The route join field, pinned for this file by {@code SpringHttpInvokesBoundaryTest} T-bound-4. */
    private static final String URL_PATTERNS = "urlPatterns";
    private static final String ANNOTATION = "RequestLine";
    private static final String QUALIFIED_ANNOTATION = "feign.RequestLine";

    /** FR-001: Feign's verb set, case-sensitive; the path is the second whitespace-free token. */
    private static final Pattern REQUEST_LINE =
            Pattern.compile("^(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS|TRACE) (\\S+)(?: .*)?$", Pattern.DOTALL);

    /** The 347 rule: a bare identifier, so a qualified or whitespace annotation form still parses. */
    private static final String[] PARSE_NEEDLES = {ANNOTATION};

    private final ParserConfiguration parserConfiguration;
    private io.effective.retrieval.javaparse.ParseService parseService;

    public FeignRequestLineLinkExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    FeignRequestLineLinkExtractor(ParserConfiguration parserConfiguration) {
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
        String generationId = SpringHttpInvokesLinkExtractor.generationId(profile);
        Map<String, List<Target>> targets = targetIndex(context.artifacts());
        SpringBeanIndex index = SpringBeanIndex.from(context.artifacts());
        List<Link> links = new ArrayList<>();
        for (Path sourceRoot : SpringSourceRoots.resolve(projectRoot, profile)) {
            for (Path file : SpringHttpInvokesLinkExtractor.javaFiles(sourceRoot, projectRoot, context::accepts)) {
                extractFile(projectRoot, file, targets, index, links, generationId, context);
            }
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    // ===== the endpoint index (plan D3) =====

    /** An endpoint reachable under one normalised pattern, and the pattern exactly as it stored it. */
    private record Target(Artifact endpoint, String storedPattern) {
    }

    /**
     * Normalised pattern → targets, endpoints id-sorted. An endpoint appears once per normalised pattern, under
     * its first stored spelling in list order, so a site's lookup is one map read with no sites × endpoints scan.
     */
    private static Map<String, List<Target>> targetIndex(List<Artifact> artifacts) {
        Map<String, List<Target>> byPattern = new LinkedHashMap<>();
        // Every artifact carrying urlPatterns is a candidate (367 R-2: the field, never the kind).
        artifacts.stream()
                .filter(a -> !SpringBeanIndex.stringListField(a, URL_PATTERNS).isEmpty())
                .sorted(Comparator.comparing(Artifact::id))
                .forEach(endpoint -> {
                    for (String stored : SpringBeanIndex.stringListField(endpoint, URL_PATTERNS)) {
                        List<Target> list = byPattern.computeIfAbsent(FeignPaths.normalise(stored),
                                k -> new ArrayList<>());
                        if (list.stream().noneMatch(t -> t.endpoint().id().equals(endpoint.id()))) {
                            list.add(new Target(endpoint, stored));
                        }
                    }
                });
        return byPattern;
    }

    /**
     * FR-003 / plan D5: exact uppercase equality against {@code httpMethods} ∪ {@code derivedHttpMethods}; an empty
     * {@code httpMethods} is an unconstrained route. The endpoint's kind is never read.
     */
    private static boolean accepts(Artifact endpoint, String verb) {
        List<String> methods = SpringBeanIndex.stringListField(endpoint, "httpMethods");
        return methods.isEmpty() || methods.contains(verb)
                || SpringBeanIndex.stringListField(endpoint, "derivedHttpMethods").contains(verb);
    }

    // ===== sites (plan D2) =====

    private void extractFile(Path projectRoot, Path file, Map<String, List<Target>> targets, SpringBeanIndex index,
            List<Link> links, String generationId, LinkContext context) {
        CompilationUnit unit;
        try {
            unit = parse(file);
        } catch (IOException | RuntimeException ex) {
            // The parse call only, as in 344: the sibling extractors already report parse failures over the
            // same file set, and a failure inside the walk below must stay loud (RC-006).
            return;
        }
        if (unit == null) {
            return;
        }
        String sourcePath = SpringBeanArtifactExtractor.relativize(projectRoot, file);
        String packageName = unit.getPackageDeclaration().map(d -> d.getName().asString()).orElse("");
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (!type.isInterface()) {
                continue; // FR-001: Feign reads interfaces only.
            }
            String typeFqn = JavaTypeNames.qualifiedName(type, packageName);
            for (MethodDeclaration method : type.getMethods()) {
                firstRequestLine(method).ifPresent(annotation -> site(annotation, method, typeFqn, sourcePath,
                        targets, index, links, generationId, context));
            }
        }
    }

    /** TQ-006: the first {@code RequestLine} annotation in source order counts, and no other. */
    private static Optional<AnnotationExpr> firstRequestLine(MethodDeclaration method) {
        return method.getAnnotations().stream()
                .filter(a -> ANNOTATION.equals(a.getNameAsString()) || QUALIFIED_ANNOTATION.equals(a.getNameAsString()))
                .findFirst();
    }

    private void site(AnnotationExpr annotation, MethodDeclaration method, String typeFqn, String sourcePath,
            Map<String, List<Target>> targets, SpringBeanIndex index, List<Link> links, String generationId,
            LinkContext context) {
        Optional<String> sourceId = SpringHttpInvokesLinkExtractor.sourceMethodId(index, typeFqn, method);
        Optional<String> literal = literalValue(annotation);
        if (literal.isEmpty()) {
            context.emit(notLiteral(annotation, method, typeFqn, sourceId, sourcePath, generationId));
            return;
        }
        Matcher line = REQUEST_LINE.matcher(literal.get());
        if (!line.matches() || sourceId.isEmpty()) {
            return; // US2-4: a malformed literal is not a site; RC-003: no java.method, no link, no fallback.
        }
        String verb = line.group(1);
        String clientPath = line.group(2);
        List<Target> matched = targets.getOrDefault(FeignPaths.normalise(clientPath), List.of()).stream()
                .filter(target -> accepts(target.endpoint(), verb))
                .toList();
        for (Target target : matched) {
            links.add(link(sourceId.get(), target, verb, clientPath, annotation, sourcePath, generationId));
        }
        if (matched.size() > 1) {
            context.emit(ambiguous(sourceId.get(), verb, clientPath, matched, sourcePath, generationId));
        }
    }

    /** A string literal or a text block, read through its value; anything else (or no value) is non-literal. */
    private static Optional<String> literalValue(AnnotationExpr annotation) {
        Optional<Expression> value = Optional.empty();
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            value = Optional.of(single.getMemberValue());
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            value = normal.getPairs().stream()
                    .filter(pair -> "value".equals(pair.getNameAsString()))
                    .map(MemberValuePair::getValue)
                    .findFirst();
        }
        return value.flatMap(expression -> {
            if (expression instanceof StringLiteralExpr string) {
                return Optional.of(string.asString());
            }
            if (expression instanceof TextBlockLiteralExpr block) {
                return Optional.of(block.asString());
            }
            return Optional.empty();
        });
    }

    // ===== links and diagnostics (plan D6) =====

    private Link link(String sourceId, Target target, String verb, String clientPath, AnnotationExpr annotation,
            String sourcePath, String generationId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(FIELD_VERB, verb);
        fields.put(FIELD_CLIENT_PATH, clientPath);
        fields.put(FIELD_MATCHED_PATTERN, target.storedPattern());
        Artifact endpoint = target.endpoint();
        return new Link(sourceId + ":" + LINK_TYPE + ":" + endpoint.id(), sourceId, endpoint.id(), LINK_TYPE,
                Confidence.INFERRED,
                "Feign request line " + verb + " " + clientPath + " matches " + endpoint.kind() + " urlPatterns",
                fields, PRODUCER, generationId, List.of(evidence(annotation, verb, clientPath, sourcePath)));
    }

    /** RC-006: every node parsed from source carries a range, so a missing one is a loud failure, not a skip. */
    private static Evidence evidence(AnnotationExpr annotation, String verb, String clientPath, String sourcePath) {
        Range range = annotation.getRange().orElseThrow(
                () -> new IllegalStateException("@RequestLine node has no source range: " + clientPath));
        return new Evidence(PRODUCER, sourcePath, range.begin.line, range.end.line, "",
                "Feign request line " + verb + " " + clientPath, Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }

    private static Diagnostic ambiguous(String sourceId, String verb, String clientPath, List<Target> matched,
            String sourcePath, String generationId) {
        List<String> endpointIds = matched.stream().map(t -> t.endpoint().id()).toList();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", sourceId);
        details.put("verb", verb);
        details.put("clientPath", clientPath);
        details.put("endpointIds", endpointIds);
        String message = "Feign request line " + verb + " " + clientPath + " matches " + endpointIds.size()
                + " endpoint contracts; one " + LINK_TYPE + " link was minted per endpoint.";
        return new Diagnostic(DIAGNOSTIC_AMBIGUOUS, DiagnosticSeverity.WARN, message, endpointIds, sourcePath,
                List.of(), "Confirm which contract this client targets; these endpoints declare the same route.",
                generationId, PRODUCER, details);
    }

    private static Diagnostic notLiteral(AnnotationExpr annotation, MethodDeclaration method, String typeFqn,
            Optional<String> sourceId, String sourcePath, String generationId) {
        int line = annotation.getRange().map(r -> r.begin.line).orElse(0);
        String methodName = typeFqn + "#" + method.getNameAsString();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("method", methodName);
        details.put("line", line);
        return new Diagnostic(DIAGNOSTIC_NOT_LITERAL, DiagnosticSeverity.INFO,
                "@RequestLine on " + methodName + " is not a string literal; no " + LINK_TYPE + " link.",
                sourceId.map(List::of).orElse(List.of()), sourcePath, List.of(),
                "Write the request line as a literal to link this client method to its endpoint.",
                generationId, PRODUCER, details);
    }

    // ===== plumbing =====

    private CompilationUnit parse(Path file) throws IOException {
        if (parseService != null && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file,
                parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
            return null;
        }
        if (parseService != null) {
            io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
            return parsed.success() ? parsed.compilationUnit().orElse(null) : null;
        }
        ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
        return result.isSuccessful() ? result.getResult().orElse(null) : null;
    }
}
