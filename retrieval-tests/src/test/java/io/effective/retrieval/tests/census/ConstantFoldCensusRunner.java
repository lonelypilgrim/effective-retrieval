package io.effective.retrieval.tests.census;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.runtime.index.MavenProjectRootDetector;
import io.effective.retrieval.core.runtime.index.ProjectProfileResolver;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.constant.FoldResult;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import io.effective.retrieval.javaparse.constant.JavaSourceRoots;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 517 (T010, plan "FR-012 census"): for each consumer's annotation sites in one corpus, counts literal,
 * name-free non-literal, foldable same-file, foldable cross-file and unfoldable-by-reason values, folding with
 * the shipped shared evaluator ({@link JavaConstantTable#folder}) over the indexer's own profile roots. Every
 * non-literal site is written out with its location and folded value (or refusal), so
 * {@code measurement/inventory517.py} can key expected base-vs-head changes by site.
 *
 * <p><b>Annotation sets.</b> The consumers keep their annotation names package-private, so the sets below are
 * written out here; each names the source it mirrors. A census site that no consumer reads only widens the
 * expected-change set (it can never hide collateral that lands elsewhere), and the readout reports realised
 * folds per consumer, which a stale set would show as a shortfall.
 *
 * <p>Run (host): {@code java -cp <retrieval-tests test classpath> ...ConstantFoldCensusRunner <corpus-root>
 * <corpus-name> <absolute-output.json>}.
 */
public final class ConstantFoldCensusRunner {

    /** {@code JaxrsAnnotations.PATH} / {@code APPLICATION_PATH}: the single {@code value}. */
    private static final Map<String, Set<String>> JAXRS = Map.of("Path", Set.of("value"),
            "ApplicationPath", Set.of("value"));
    /** {@code SpringEndpointArtifactExtractor.SHORTCUT_VERBS} + {@code REQUEST_MAPPING}: {@code value}/{@code path}. */
    private static final Map<String, Set<String>> SPRING = Map.of("RequestMapping", Set.of("value", "path"),
            "GetMapping", Set.of("value", "path"), "PostMapping", Set.of("value", "path"),
            "PutMapping", Set.of("value", "path"), "DeleteMapping", Set.of("value", "path"),
            "PatchMapping", Set.of("value", "path"));
    private static final Set<String> SPRING_CONTROLLERS = Set.of("Controller", "RestController");
    /** {@code JpaTableNameResolver} and {@code JpaColumnMetadataExtractor}: the attributes 517 folds. */
    private static final Map<String, Set<String>> JPA = Map.of("Table", Set.of("name", "schema", "catalog"),
            "Entity", Set.of("name"), "Column", Set.of("name"), "OneToMany", Set.of("mappedBy"),
            "ManyToMany", Set.of("mappedBy"), "OneToOne", Set.of("mappedBy"));

    private ConstantFoldCensusRunner() {
    }

    public static void main(String[] args) throws IOException {
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        String corpus = args[1];
        Path out = Path.of(args[2]);
        ProjectProfile profile = profile(root);
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        JavaConstantTable.Folder folder = JavaConstantTable.folder(root, context);
        ParseService parser = ParseService.forRun(context);
        Map<String, Map<String, Set<String>>> consumers = new LinkedHashMap<>();
        consumers.put("jaxrs", JAXRS);
        consumers.put("spring", SPRING);
        consumers.put("jpa", JPA);
        consumers.put("entrypoint", entrypoints(profile));
        Census census = new Census(corpus);
        for (Path file : JavaSourceRoots.candidates(root, profile)) {
            CompilationUnit unit = parser.parse(file).compilationUnit().orElse(null);
            if (unit == null) {
                continue;
            }
            String relative = root.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
            for (AnnotationExpr annotation : unit.findAll(AnnotationExpr.class)) {
                String simple = annotation.getName().getIdentifier();
                consumers.forEach((consumer, annotations) -> {
                    Set<String> attributes = annotations.get(simple);
                    if (attributes != null && reads(consumer, annotation)) {
                        members(annotation).forEach((attribute, value) -> {
                            if (attributes.contains(attribute)) {
                                census.site(consumer, relative, annotation, attribute, value,
                                        expression -> folder.fold(expression, file));
                            }
                        });
                    }
                });
            }
        }
        ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        json.writeValue(out.toFile(), census.toJson(JavaConstantTable.built(context)));
    }

    /** Spring: server side only (a mapping on, or in, a non-interface controller); the Feign side never folds. */
    private static boolean reads(String consumer, AnnotationExpr annotation) {
        if (!consumer.equals("spring")) {
            return true;
        }
        TypeDeclaration<?> type = JavaConstantTable.declaringType(annotation);
        return type instanceof ClassOrInterfaceDeclaration declaration && !declaration.isInterface()
                && declaration.getAnnotations().stream()
                .anyMatch(a -> SPRING_CONTROLLERS.contains(a.getName().getIdentifier()));
    }

    /** The profile's configured entrypoint annotations (simple names) and their mapped attributes. */
    @SuppressWarnings("unchecked")
    private static Map<String, Set<String>> entrypoints(ProjectProfile profile) {
        Object block = profile.pluginSettings().get("annotation-entrypoint");
        if (!(block instanceof Map<?, ?> settings) || !(settings.get("annotations") instanceof List<?> names)
                || !(settings.get("attributeMapping") instanceof Map<?, ?> mapping)) {
            return Map.of();
        }
        Set<String> attributes = new java.util.TreeSet<>();
        mapping.keySet().forEach(key -> attributes.add(String.valueOf(key)));
        Map<String, Set<String>> out = new TreeMap<>();
        for (Object name : names) {
            String text = String.valueOf(name);
            out.put(text.substring(text.lastIndexOf('.') + 1), attributes);
        }
        return out;
    }

    private static ProjectProfile profile(Path root) {
        ProjectProfileLoader loader = new ProjectProfileLoader();
        ProjectProfileLoader.LoadedProfile loaded = loader.loadProfile(root, new ArrayList<>());
        ProjectProfile configured = new ProjectProfile("default", root, loaded.includePatterns(),
                loaded.excludePatterns(), loaded.pluginSettings(), loaded.manualLinks(), loaded.sourceRoots(),
                "census517");
        return new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(root, configured).profile();
    }

    private static Map<String, Expression> members(AnnotationExpr annotation) {
        Map<String, Expression> out = new LinkedHashMap<>();
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            out.put("value", single.getMemberValue());
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                out.put(pair.getNameAsString(), pair.getValue());
            }
        }
        return out;
    }

    /** Accumulates per-consumer counts and the non-literal sites. */
    private static final class Census {
        private final String corpus;
        private final Map<String, Map<String, Integer>> counts = new TreeMap<>();
        private final List<Map<String, Object>> sites = new ArrayList<>();

        Census(String corpus) {
            this.corpus = corpus;
        }

        void site(String consumer, String path, AnnotationExpr annotation, String attribute, Expression value,
                java.util.function.Function<Expression, FoldResult> fold) {
            List<Expression> elements = value instanceof ArrayInitializerExpr array ? array.getValues() : List.of(value);
            if (elements.stream().allMatch(StringLiteralExpr.class::isInstance)) {
                count(consumer, "literal");
                return;
            }
            boolean nameFree = value.findAll(com.github.javaparser.ast.expr.NameExpr.class).isEmpty()
                    && value.findAll(com.github.javaparser.ast.expr.FieldAccessExpr.class).isEmpty();
            List<String> values = new ArrayList<>();
            FoldResult refusal = null;
            boolean crossFile = false;
            for (Expression element : elements) {
                FoldResult folded = fold.apply(element).requireText();
                crossFile |= folded.crossFile();
                if (!folded.folded()) {
                    refusal = folded;
                    break;
                }
                values.add(folded.text());
            }
            String outcome = refusal != null ? "unfoldable:" + refusal.outcome().reason()
                    : nameFree ? "name_free" : crossFile ? "foldable_cross_file" : "foldable_same_file";
            count(consumer, outcome);
            Map<String, Object> site = new LinkedHashMap<>();
            site.put("consumer", consumer);
            site.put("path", path);
            site.put("line", annotation.getRange().map(r -> r.begin.line).orElse(0));
            site.put("endLine", annotation.getRange().map(r -> r.end.line).orElse(0));
            Node owner = annotation.getParentNode().orElse(null);
            TypeDeclaration<?> type = JavaConstantTable.declaringType(annotation);
            boolean typeLevel = owner instanceof TypeDeclaration<?>;
            site.put("type", type == null ? "" : type.getFullyQualifiedName().orElse(""));
            site.put("typeLevel", typeLevel);
            Node scope = owner;
            site.put("scopeStart", scope == null ? 0 : scope.getRange().map(r -> r.begin.line).orElse(0));
            site.put("scopeEnd", scope == null ? 0 : scope.getRange().map(r -> r.end.line).orElse(0));
            site.put("annotation", annotation.getName().getIdentifier());
            site.put("attribute", attribute);
            site.put("expression", value.toString());
            site.put("outcome", outcome);
            if (refusal == null) {
                site.put("values", values);
            } else {
                site.put("operand", refusal.operand());
            }
            sites.add(site);
        }

        private void count(String consumer, String outcome) {
            counts.computeIfAbsent(consumer, ignored -> new TreeMap<>()).merge(outcome, 1, Integer::sum);
        }

        Map<String, Object> toJson(boolean tableBuilt) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("corpus", corpus);
            out.put("tableBuilt", tableBuilt);
            out.put("counts", counts);
            out.put("sites", sites);
            return out;
        }
    }
}
