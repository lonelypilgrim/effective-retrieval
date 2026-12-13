package io.effective.retrieval.plugin.scheduling;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Feature 158 (FR-002/FR-004/FR-005, US1) — emits one {@code scheduling.scheduled_method}
 * {@code role.entry} artifact per Spring {@code @Scheduled} method (and per {@code @Scheduled} inside a
 * repeatable {@code @Schedules} container), by LITERAL annotation simple-name (the 150
 * {@code SpringEndpointArtifactExtractor} idiom — JavaParser, no symbol solver).
 *
 * <p>Carries the schedule fields {@code cronExpression}/{@code fixedRate}/{@code fixedDelay}/
 * {@code initialDelay} kept VERBATIM (incl. {@code ${...}} placeholders), the {@code scheduleKind}
 * precedence (cron &gt; fixedRate &gt; fixedDelay), an always-present bounded {@code schedules} list
 * (cap 8) for repeatable methods, {@code scheduleConfidence} (EXACT literal / INFERRED placeholder),
 * the {@code targetType}/{@code targetMethod}, and {@code role.entry}. One artifact per method
 * (overload-distinct ids; multi-schedule → fields on the single artifact, not new artifacts).
 *
 * <p>Meta-annotations and interface/super-inherited {@code @Scheduled} are OUT of v1 (literal
 * simple-names on the declaring method only) and MUST NOT crash — wrapped in
 * {@code catch (RuntimeException) { return List.of(); }}.
 */
public class ScheduledMethodArtifactExtractor {

    static final String PRODUCER = "scheduling";
    static final String KIND_SCHEDULED_METHOD = "scheduling.scheduled_method";
    static final String KIND_QUARTZ_JOB = "scheduling.quartz_job";
    static final String DEFAULT_GENERATION = "artifacts-1";

    private static final String SCHEDULED = "Scheduled";
    private static final String SCHEDULES = "Schedules";
    /**
     * Feature 347 (FR-025a): byte-scan needles are BARE IDENTIFIERS, not {@code @Annotation}
     * spellings. The recogniser below matches an annotation's last name segment, so a
     * fully-qualified usage is recognised while containing no {@code @Name} substring; a needle set
     * spelled with the {@code @} would drop those files silently. Bare identifiers also cover the
     * import line and the legal {@code @ Name} whitespace form. False positives cost one parse and
     * change no output.
     *
     * <p>{@code "Job"} is in the list for the same reason and it is the one that was missed:
     * {@code isConcreteQuartzJob} matches the LAST NAME SEGMENT {@code Job} of an implemented type
     * with no import requirement, so {@code class X implements Job} from ANY package mints a
     * {@code scheduling.quartz_job}. Measured on a corpus this feature does not use: dhis2-core has
     * <b>36</b> such files (they implement {@code org.hisp.dhis.scheduling.Job}) that contain none of
     * the other four needles, and every one of them would have been skipped. camel and nifi have
     * zero, which is exactly why the differential could not see it.
     */
    private static final String[] PARSE_NEEDLES = {
            "Scheduled", "Schedules", "QuartzJobBean", "org.quartz", "Job"
    };
    /** Bounded repeatable-schedule cap (FR-005, research D5). */
    static final int MAX_SCHEDULES = 8;

    static final String SCHEDULE_KIND_CRON = "cron";
    static final String SCHEDULE_KIND_FIXED_RATE = "fixedRate";
    static final String SCHEDULE_KIND_FIXED_DELAY = "fixedDelay";

    private final ParserConfiguration parserConfiguration;

    // Feature 241 (T023): when present, parsing is routed through the shared ParseService seam.
    // Null on the standalone/test path -> the local JAVA_17 parser is used, preserving fixed-level
    // parity. Sequential extraction loops make this transient field safe (set/cleared per extract call).
    private io.effective.retrieval.javaparse.ParseService parseService;

    public ScheduledMethodArtifactExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    ScheduledMethodArtifactExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    /** Convenience for tests: extract over the default source roots with an accept-all selector. */
    public List<Artifact> extract(Path projectRoot) {
        return extract(projectRoot, null, relativePath -> true);
    }

    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept) {
        return extract(projectRoot, profile, accept, diagnostic -> { });
    }

    /**
     * Feature 158 (FR-008, US3) — extraction with a diagnostic sink: a placeholder schedule
     * ({@code ${...}} in any cron/rate member, or a {@code *String} member) is kept verbatim, marked
     * {@code scheduleConfidence=INFERRED}, and reported once via {@code scheduling.cron_placeholder_unresolved}
     * (INFO) on the sink. The self {@code scheduling.runs} link is unaffected (it stays EXACT — the
     * placeholder affects the schedule fact only).
     */
    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept,
            Consumer<Diagnostic> diagnostics) {
        return extract(projectRoot, profile, accept, diagnostics, null);
    }

    /**
     * Feature 241 (T023) — extraction routed through the shared {@link io.effective.retrieval.javaparse.ParseService}
     * seam. A non-null {@code parseService} replaces the local {@link JavaParser} at the parse site; a null one
     * (standalone/test path) keeps the local JAVA_17 parser, preserving fixed-level parity.
     */
    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept,
            Consumer<Diagnostic> diagnostics, io.effective.retrieval.javaparse.ParseService parseService) {
        this.parseService = parseService;
        try {
            String generationId = generationId(profile);
            List<Artifact> artifacts = new ArrayList<>();
            for (Path file : javaFiles(projectRoot, projectRoot, accept)) {
                artifacts.addAll(extractFile(projectRoot, file, generationId, diagnostics));
            }
            return artifacts.stream().sorted(Comparator.comparing(Artifact::id)).toList();
        } finally {
            this.parseService = null;
        }
    }

    private List<Artifact> extractFile(Path projectRoot, Path file, String generationId,
            Consumer<Diagnostic> diagnostics) {
        try {
            if (parseService != null
                    && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
                return List.of();
            }
            CompilationUnit unit;
            if (parseService != null) {
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                // Feature 347 (FR-010): a size refusal is not a parse failure. This extractor already
                // returns empty for BOTH, so the guard changes no behaviour here — it is written so a
                // reader (and the next person to add a diagnostic to this branch) sees that a refusal
                // is a distinct outcome the seam has already reported once.
                if (parsed.skippedTooLarge()) {
                    return List.of();
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    return List.of();
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    return List.of();
                }
                unit = result.getResult().orElseThrow();
            }
            return extractUnit(projectRoot, file, unit, generationId, diagnostics);
        } catch (IOException ex) {
            return List.of();
        } catch (RuntimeException ex) {
            // Meta-annotations / interface-inherited @Scheduled / unusual AST shapes must NOT crash (D1).
            return List.of();
        }
    }

    private List<Artifact> extractUnit(Path projectRoot, Path file, CompilationUnit unit, String generationId,
            Consumer<Diagnostic> diagnostics) {
        String packageName = unit.getPackageDeclaration()
                .map(d -> d.getName().asString()).orElse("");
        String relativePath = relativize(projectRoot, file);
        List<Artifact> artifacts = new ArrayList<>();
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (type.isInterface() || type.isAnnotationDeclaration()) {
                // interface-declared @Scheduled is OUT of v1 (literal on declaring method only); an
                // interface/annotation is never a CONCRETE Quartz job either (FR-003 concrete-only).
                continue;
            }
            String typeFqn = qualifiedName(type, packageName);

            // FR-006 (US2): a CONCRETE class that implements org.quartz.Job / extends QuartzJobBean.
            if (isConcreteQuartzJob(type)) {
                artifacts.add(quartzJob(typeFqn, type, relativePath, generationId));
            }

            for (MethodDeclaration method : type.getMethods()) {
                List<Schedule> schedules = schedulesOf(method);
                if (schedules.isEmpty()) {
                    continue; // no @Scheduled on this method.
                }
                artifacts.add(scheduledMethod(typeFqn, method, schedules, relativePath, generationId,
                        diagnostics));
            }
        }
        return artifacts;
    }

    // ===== @Scheduled / @Schedules recognizer (literal simple-names; meta-annotations OUT) =====

    /** All {@code @Scheduled} schedules on a method, in SOURCE order ({@code @Schedules} container expanded). */
    private List<Schedule> schedulesOf(MethodDeclaration method) {
        List<Schedule> schedules = new ArrayList<>();
        for (AnnotationExpr annotation : method.getAnnotations()) {
            String simple = annotation.getName().getIdentifier();
            if (SCHEDULED.equals(simple)) {
                schedules.add(parseScheduled(annotation));
            } else if (SCHEDULES.equals(simple)) {
                schedules.addAll(parseSchedulesContainer(annotation));
            }
        }
        return schedules;
    }

    /** Expands a {@code @Schedules({@Scheduled(...), @Scheduled(...)})} container into its nested schedules. */
    private List<Schedule> parseSchedulesContainer(AnnotationExpr annotation) {
        List<Schedule> schedules = new ArrayList<>();
        Expression value = null;
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            value = single.getMemberValue();
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                if ("value".equals(pair.getNameAsString())) {
                    value = pair.getValue();
                }
            }
        }
        if (value instanceof ArrayInitializerExpr array) {
            for (Expression element : array.getValues()) {
                if (element instanceof AnnotationExpr nested
                        && SCHEDULED.equals(nested.getName().getIdentifier())) {
                    schedules.add(parseScheduled(nested));
                }
            }
        } else if (value instanceof AnnotationExpr nested
                && SCHEDULED.equals(nested.getName().getIdentifier())) {
            schedules.add(parseScheduled(nested));
        }
        return schedules;
    }

    /** Reads the {@code cron}/{@code fixedRate}/{@code fixedDelay}/{@code initialDelay} (+ {@code *String}). */
    private Schedule parseScheduled(AnnotationExpr annotation) {
        String cron = "";
        String fixedRate = "";
        String fixedDelay = "";
        String initialDelay = "";
        boolean placeholder = false;
        // @Scheduled has no value()/single-member shorthand (its members are all named: cron/fixedRate/
        // fixedDelay/initialDelay), so only the NormalAnnotationExpr form carries schedule facts; a bare
        // marker (or any other shape) falls through to the empty defaults below.
        if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                String key = pair.getNameAsString();
                String text = memberText(pair.getValue());
                boolean stringVariant = key.endsWith("String");
                placeholder = placeholder || stringVariant || text.contains("${");
                switch (baseMember(key)) {
                    case "cron" -> cron = text;
                    case "fixedRate" -> fixedRate = text;
                    case "fixedDelay" -> fixedDelay = text;
                    case "initialDelay" -> initialDelay = text;
                    default -> { /* zone / scheduler / other members are not schedule facts in v1. */ }
                }
            }
        }
        String scheduleKind;
        if (!cron.isBlank()) {
            scheduleKind = SCHEDULE_KIND_CRON;
        } else if (!fixedRate.isBlank()) {
            scheduleKind = SCHEDULE_KIND_FIXED_RATE;
        } else {
            scheduleKind = SCHEDULE_KIND_FIXED_DELAY;
        }
        return new Schedule(scheduleKind, cron, fixedRate, fixedDelay, initialDelay, placeholder);
    }

    /** Maps a {@code *String} placeholder member to its base member name. */
    private static String baseMember(String key) {
        return switch (key) {
            case "cron" -> "cron";
            case "fixedRate", "fixedRateString" -> "fixedRate";
            case "fixedDelay", "fixedDelayString" -> "fixedDelay";
            case "initialDelay", "initialDelayString" -> "initialDelay";
            default -> key;
        };
    }

    /**
     * Verbatim member text: a string literal is the raw text (incl. {@code ${...}}); a numeric / other
     * expression is its source text (e.g. {@code 5000}). Kept exactly as written (FR-004).
     */
    private static String memberText(Expression expr) {
        if (expr instanceof StringLiteralExpr literal) {
            return literal.asString();
        }
        return expr == null ? "" : expr.toString();
    }

    // ===== Quartz recognizer (literal implements org.quartz.Job / extends QuartzJobBean; concrete-only) =====

    private static final String QUARTZ_JOB_SIMPLE = "Job";
    private static final String QUARTZ_JOB_BEAN_SIMPLE = "QuartzJobBean";
    static final String EXECUTE_METHOD = "execute";
    static final String SCHEDULE_KIND_UNKNOWN = "unknown";

    /**
     * A class is a Quartz job iff it {@code implements org.quartz.Job} OR {@code extends QuartzJobBean} by
     * LITERAL simple-name (accepting an inline-FQ {@code org.quartz.Job} by its last segment) AND it is
     * CONCRETE — abstract classes and interfaces matching the literal are FILTERED OUT (FR-003, research D2),
     * so base types like {@code QuartzJobBean} subtype bases or {@code org.quartz.Job} itself never produce a
     * false scheduleless entrypoint. (Interfaces are already skipped by the caller; the {@code isAbstract()}
     * guard here is the explicit concrete-only filter.)
     */
    private static boolean isConcreteQuartzJob(ClassOrInterfaceDeclaration type) {
        if (type.isInterface() || type.isAbstract()) {
            return false;
        }
        boolean implementsJob = type.getImplementedTypes().stream()
                .anyMatch(t -> QUARTZ_JOB_SIMPLE.equals(lastSegment(t.getNameAsString())));
        boolean extendsBean = type.getExtendedTypes().stream()
                .anyMatch(t -> QUARTZ_JOB_BEAN_SIMPLE.equals(lastSegment(t.getNameAsString())));
        return implementsJob || extendsBean;
    }

    /** The last dotted segment of a (possibly inline-FQ) type name, e.g. {@code org.quartz.Job → Job}. */
    private static String lastSegment(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    /** One {@code scheduling.quartz_job} {@code role.entry} artifact for a concrete Quartz job class. */
    private Artifact quartzJob(String typeFqn, ClassOrInterfaceDeclaration type, String relativePath,
            String generationId) {
        String id = KIND_QUARTZ_JOB + ":" + typeFqn;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("jobClass", typeFqn);
        fields.put("executeMethod", EXECUTE_METHOD);
        fields.put("scheduleKind", SCHEDULE_KIND_UNKNOWN);
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);

        String searchable = String.join(" ", id, typeFqn, EXECUTE_METHOD, SCHEDULE_KIND_UNKNOWN);
        Evidence evidence = typeEvidence(type, relativePath);
        String summary = "Quartz job " + typeFqn;
        return new Artifact(id, KIND_QUARTZ_JOB, "root", typeFqn, typeFqn,
                summary, searchable, relativePath, fields, PRODUCER, generationId, List.of(evidence));
    }

    private Evidence typeEvidence(ClassOrInterfaceDeclaration type, String relativePath) {
        Optional<Range> range = type.getName().getRange().or(type::getRange);
        if (range.isEmpty()) {
            return new Evidence(PRODUCER, relativePath, null, null, "", "Quartz job class",
                    Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        return new Evidence(PRODUCER, relativePath, range.get().begin.line, range.get().end.line, "",
                "Quartz job class", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }

    private Artifact scheduledMethod(String typeFqn, MethodDeclaration method, List<Schedule> schedules,
            String relativePath, String generationId, Consumer<Diagnostic> diagnostics) {
        Schedule primary = schedules.get(0);
        String methodName = method.getNameAsString();
        String signature = methodSignature(method);
        String id = KIND_SCHEDULED_METHOD + ":" + typeFqn + "#" + signature;

        // The bounded, always-present additional-schedules list (cap 8, source order, deterministic drop).
        List<Map<String, Object>> additional = new ArrayList<>();
        for (int i = 1; i < schedules.size() && additional.size() < MAX_SCHEDULES; i++) {
            additional.add(schedules.get(i).asMap());
        }

        boolean placeholder = schedules.stream().anyMatch(Schedule::placeholder);

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("cronExpression", primary.cron());
        fields.put("fixedRate", primary.fixedRate());
        fields.put("fixedDelay", primary.fixedDelay());
        fields.put("initialDelay", primary.initialDelay());
        fields.put("scheduleKind", primary.scheduleKind());
        fields.put("scheduleConfidence", placeholder ? Confidence.INFERRED.name() : Confidence.EXACT.name());
        fields.put("targetType", typeFqn);
        fields.put("targetMethod", methodName);
        fields.put("schedules", List.copyOf(additional));
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);

        if (placeholder) {
            diagnostics.accept(cronPlaceholderUnresolved(id, primary, relativePath, method, generationId));
        }

        String name = typeFqn + "#" + methodName;
        String scheduleText = primary.render();
        String searchable = String.join(" ", id, name, primary.scheduleKind(), scheduleText, typeFqn, methodName);
        Evidence evidence = methodEvidence(method, relativePath);
        String summary = "Scheduled " + primary.scheduleKind() + " " + scheduleText + " → " + name;
        return new Artifact(id, KIND_SCHEDULED_METHOD, "root", name, typeFqn + "#" + signature,
                summary, searchable, relativePath, fields, PRODUCER, generationId, List.of(evidence));
    }

    /**
     * The budgeted {@code scheduling.cron_placeholder_unresolved} (INFO) for a verbatim-kept {@code ${...}} /
     * {@code *String} placeholder schedule. Details carry {@code entrypointId}/{@code member}/{@code value}.
     */
    private Diagnostic cronPlaceholderUnresolved(String entrypointId, Schedule primary, String relativePath,
            MethodDeclaration method, String generationId) {
        String member;
        String value;
        if (primary.cron().contains("${")) {
            member = "cron";
            value = primary.cron();
        } else if (!primary.fixedRate().isBlank()) {
            member = SCHEDULE_KIND_FIXED_RATE;
            value = primary.fixedRate();
        } else if (!primary.fixedDelay().isBlank()) {
            member = SCHEDULE_KIND_FIXED_DELAY;
            value = primary.fixedDelay();
        } else {
            member = primary.scheduleKind();
            value = primary.render();
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entrypointId", entrypointId);
        details.put("member", member);
        details.put("value", value);
        int line = method.getRange().map(r -> r.begin.line).orElse(1);
        return new Diagnostic(SchedulingDiagnosticCodes.CRON_PLACEHOLDER_UNRESOLVED,
                DiagnosticSeverity.INFO,
                "Scheduled entrypoint " + entrypointId + " uses a property-placeholder schedule ("
                        + member + "=" + value + "); the ${...} value is kept verbatim and NOT resolved.",
                List.of(entrypointId), relativePath, List.of(),
                "Resolve the placeholder externally; the schedule fact is INFERRED, not EXACT.",
                generationId, PRODUCER, details);
    }

    private Evidence methodEvidence(MethodDeclaration method, String relativePath) {
        Optional<Range> range = method.getRange();
        if (range.isEmpty()) {
            return new Evidence(PRODUCER, relativePath, null, null, "", "Scheduled method",
                    Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        return new Evidence(PRODUCER, relativePath, range.get().begin.line, range.get().end.line, "",
                "Scheduled method", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }

    // ===== shared helpers (the 150 shape) =====

    private List<Path> javaFiles(Path root, Path projectRoot, Predicate<String> accept) {
        if (root == null || !Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> accept.test(relativize(projectRoot, p)))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    /** The method signature {@code <name>(<paramType>,...)} mirroring the {@code java.method} id format. */
    private static String methodSignature(MethodDeclaration method) {
        StringBuilder sb = new StringBuilder(method.getNameAsString()).append('(');
        List<String> params = method.getParameters().stream()
                .map(p -> p.getType().asString()).toList();
        sb.append(String.join(",", params));
        return sb.append(')').toString();
    }

    private static String qualifiedName(ClassOrInterfaceDeclaration type, String packageName) {
        List<String> names = new ArrayList<>();
        Node current = type;
        while (current instanceof ClassOrInterfaceDeclaration declaration) {
            names.add(0, declaration.getNameAsString());
            Optional<Node> parent = declaration.getParentNode();
            if (parent.isEmpty() || !(parent.get() instanceof ClassOrInterfaceDeclaration)) {
                break;
            }
            current = parent.get();
        }
        String joined = String.join(".", names);
        return packageName.isBlank() ? joined : packageName + "." + joined;
    }

    private static String relativize(Path projectRoot, Path file) {
        Path absoluteRoot = projectRoot.toAbsolutePath().normalize();
        Path absolutePath = file.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString().replace('\\', '/');
        }
        return file.toString().replace('\\', '/');
    }

    private static String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }

    /** One parsed {@code @Scheduled} schedule (verbatim members + the resolved {@code scheduleKind}). */
    private record Schedule(String scheduleKind, String cron, String fixedRate, String fixedDelay,
            String initialDelay, boolean placeholder) {

        Map<String, Object> asMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("scheduleKind", scheduleKind);
            map.put("cronExpression", cron);
            map.put("fixedRate", fixedRate);
            map.put("fixedDelay", fixedDelay);
            map.put("initialDelay", initialDelay);
            return map;
        }

        /** The rendered schedule expression (cron text, else {@code fixedRate=<v>}/{@code fixedDelay=<v>}). */
        String render() {
            return switch (scheduleKind) {
                case SCHEDULE_KIND_CRON -> cron;
                case SCHEDULE_KIND_FIXED_RATE -> "fixedRate=" + fixedRate;
                default -> "fixedDelay=" + fixedDelay;
            };
        }
    }
}
