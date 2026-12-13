package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Feature 261 (D-1a-i, FR-004/FR-005, C11a) — the name→method scan that bridges each
 * {@code entrypoint.profile} to its Java handler via the plugin-OWNED, namespaced
 * {@code entrypoint.profile.handled_by} link (NEVER the shared {@code calls} edge — keeps reverse-{@code
 * calls} consumers clean per C11a/FR-010, mirroring annotation-entrypoint's {@code *.handled_by} bridge).
 *
 * <p>Unlike the annotation extractor (which prefix-swaps an exact {@code FQCN#sig}), the XML config gives a
 * class + method NAME with no signature. The scan therefore parses each indexed
 * {@code java.method:<FQCN>#<name>(<params>)} id, and matches when its FQCN equals the entrypoint's
 * {@code handlerType} AND its bare method name equals {@code handlerMethod} (signature ignored). It collects
 * the FULL candidate set (0/1/N) and mints one {@code handled_by} link per candidate — non-dangling because
 * every target is an indexed {@code java.method}. An entrypoint with no resolved handler fields (child-handler
 * miss) mints nothing → {@code entrypoint.unresolved_handler} at trace time.
 *
 * <p>Feature 510 (gap G4, FR-003–FR-005): the handler value may name a bean instead of a class. When it names
 * no indexed Java type (the class part of a {@code java.method} id, or a {@code java.class}/{@code java.interface}
 * /{@code java.enum}/{@code java.record}/{@code java.annotation}), it is looked up among {@code spring.bean} artifacts by {@code name}
 * and {@code aliases}. Each bean found gets one {@code entrypoint.profile.handler_bean} link, and, when the route
 * names a method, the scan above runs with the bean's class ({@link #beanClass}; a binary {@code $} name is
 * retried dotted). A value that is neither gives {@code entrypoint.profile.handler_ref_unresolved} (INFO); two or
 * more beans give {@code entrypoint.profile.handler_bean_ambiguous} (WARN) and every candidate is linked, as 261
 * fans out over overloads. A value that names an indexed type never reaches the bean tier, so every pre-510 link
 * is unchanged. No link ever targets anything outside the artifact set.
 */
public final class EntrypointXmlHandlerLinkExtractor {

    /** The suffix appended to an entrypoint artifact kind to form its terminal {@code handled_by} link type. */
    static final String HANDLED_BY_SUFFIX = ".handled_by";
    static final String LINK_TYPE = EntrypointXmlArtifactExtractor.KIND + HANDLED_BY_SUFFIX;
    // Feature 262: the service kind's terminal link type. The contract (FR-008, §5.1.1) requires the
    // service_route chain's hop-2 to EQUAL this constant; it is the suffix-derived <kind>.handled_by for the
    // entrypoint.profile.service kind, surfaced as a named constant so the registry declaration + the
    // chain-equality contract test reference one source of truth.
    static final String SERVICE_LINK_TYPE =
            EntrypointXmlArtifactExtractor.SERVICE_KIND + HANDLED_BY_SUFFIX;
    static final String PRODUCER = "entrypoint-xml";
    /** Feature 510: entrypoint → {@code spring.bean}, shared by both handler-bearing kinds. */
    static final String HANDLER_BEAN_LINK_TYPE = EntrypointXmlArtifactExtractor.KIND + ".handler_bean";
    static final String HANDLER_REF_UNRESOLVED_CODE = "entrypoint.profile.handler_ref_unresolved";
    /** The core stamps this on a dedup survivor: the number of declarations merged into it. */
    private static final String DUPLICATE_OCCURRENCES_FIELD = "duplicateOccurrenceCount";
    static final String HANDLER_BEAN_AMBIGUOUS_CODE = "entrypoint.profile.handler_bean_ambiguous";
    private static final String GENERATION_ID = "graph-1";
    private static final String JAVA_METHOD_PREFIX = "java.method:";
    private static final String SPRING_BEAN_KIND = "spring.bean";
    private static final Set<String> JAVA_TYPE_KINDS = Set.of("java.class", "java.interface", "java.enum",
            "java.record", "java.annotation");

    /** The pre-510 signature: the link pass's diagnostics are dropped. */
    public List<Link> extract(List<Artifact> artifacts) {
        return extract(artifacts, diagnostic -> { });
    }

    public List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> sink) {
        // Index indexed java.method ids by (FQCN, bareName) → the candidate id list.
        Map<String, List<String>> methodsByKey = new LinkedHashMap<>();
        // Feature 510: every indexed type name (class part of a java.method id, or a type artifact's name),
        // and every spring.bean by name and alias.
        Set<String> indexedTypes = new HashSet<>();
        Map<String, TreeMap<String, Artifact>> beansByName = new HashMap<>();
        // The link pass sees the raw, pre-dedup artifacts: one spring.bean per declaration, so an id declared
        // in several files arrives several times. Keep the occurrence the core keeps (least source location,
        // first on a tie) and count the declarations (final diff gate r2).
        Map<String, Artifact> beanById = new LinkedHashMap<>();
        Map<String, Integer> declarations = new HashMap<>();
        for (Artifact artifact : artifacts) {
            if (JAVA_TYPE_KINDS.contains(artifact.kind()) && artifact.qualifiedName() != null) {
                indexedTypes.add(artifact.qualifiedName());
                continue;
            }
            if (SPRING_BEAN_KIND.equals(artifact.kind())) {
                declarations.merge(artifact.id(), declarationCount(artifact), Integer::sum);
                beanById.merge(artifact.id(), artifact, EntrypointXmlHandlerLinkExtractor::keptOccurrence);
                continue;
            }
            if (!"java.method".equals(artifact.kind())) {
                continue;
            }
            String key = methodKey(artifact.id());
            if (key != null) {
                methodsByKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(artifact.id());
                indexedTypes.add(key.substring(0, key.lastIndexOf('#')));
            }
        }
        for (Artifact bean : beanById.values()) {
            indexBean(bean, beansByName);
        }
        List<Link> links = new ArrayList<>();
        // Bean-tier link ids already minted (510 output only; the class tier appends exactly as before).
        Set<String> beanTierIds = new HashSet<>();
        for (Artifact artifact : artifacts) {
            // Feature 262: the scan is kind-parameterized — it mints <artifact.kind>.handled_by for ANY
            // entrypoint-xml artifact carrying handler fields (entrypoint.profile direct-Java route +
            // entrypoint.profile.service java-engine def). A service_route artifact has NO handler fields →
            // it mints ZERO *.handled_by (its hop-1 is the join, not a terminal). Only entrypoint-xml-owned
            // kinds are considered (the producer guard).
            if (!PRODUCER.equals(artifact.producer())
                    || !artifact.kind().startsWith(EntrypointXmlArtifactExtractor.KIND)) {
                continue;
            }
            Object fqcn = artifact.fields().get("handlerType");
            if (!(fqcn instanceof String f) || f.isBlank()) {
                continue; // child-handler miss / no handler fields → no link (non-dangling, FR-006).
            }
            Object method = artifact.fields().get("handlerMethod");
            String m = method instanceof String value && !value.isBlank() ? value : null;
            String linkType = artifact.kind() + HANDLED_BY_SUFFIX;
            if (indexedTypes.contains(f)) {
                // Class tier (510 FR-003): exactly the pre-510 scan.
                if (m != null) {
                    for (String methodId : sorted(methodsByKey.getOrDefault(f + "#" + m, List.of()))) {
                        links.add(link(artifact, methodId, f, m, linkType, null));
                    }
                }
                continue;
            }
            // Bean tier (510 FR-004/FR-005).
            TreeMap<String, Artifact> beans = beansByName.getOrDefault(f, new TreeMap<>());
            if (beans.isEmpty()) {
                sink.accept(unresolved(artifact, f));
                continue;
            }
            // A name shared by several beans, or a bean id declared more than once (the core keeps the first
            // occurrence of a duplicate id and counts the rest), is one WARN per entrypoint: never a silent pick.
            Map<String, Integer> merged = mergedDuplicates(beans, declarations);
            if (beans.size() > 1 || !merged.isEmpty()) {
                sink.accept(ambiguous(artifact, f, List.copyOf(beans.keySet()), merged));
            }
            Set<String> beanClasses = new TreeSet<>();
            for (Artifact bean : beans.values()) {
                String beanClass = beanClass(bean);
                put(links, beanTierIds, beanLink(artifact, bean, beanClass, f));
                if (beanClass != null) {
                    beanClasses.add(beanClass);
                }
            }
            if (m == null) {
                continue;
            }
            for (String beanClass : beanClasses) {
                List<String> candidates = methodsByKey.getOrDefault(beanClass + "#" + m, List.of());
                String scanned = beanClass;
                if (candidates.isEmpty() && beanClass.indexOf('$') >= 0) {
                    scanned = beanClass.replace('$', '.');
                    candidates = methodsByKey.getOrDefault(scanned + "#" + m, List.of());
                }
                for (String methodId : sorted(candidates)) {
                    put(links, beanTierIds, link(artifact, methodId, scanned, m, linkType, f));
                }
            }
        }
        return List.copyOf(links);
    }

    /**
     * Bean tier only: the first link per id wins, so a method reached through a '$' and a dotted spelling of
     * one class, or a method id the raw (pre-dedup) artifacts carry twice, is one link. The class tier does not
     * come here: it appends one link per raw method id, exactly as before 510 (final diff gate r3), since the
     * link pass runs before the core drops duplicate artifact ids.
     */
    private static void put(List<Link> links, Set<String> beanTierIds, Link link) {
        if (beanTierIds.add(link.id())) {
            links.add(link);
        }
    }

    private static List<String> sorted(List<String> ids) {
        List<String> ordered = new ArrayList<>(ids);
        ordered.sort(Comparator.naturalOrder());
        return ordered;
    }

    /** Indexes a bean under its name and each alias; a bean named twice (name = alias) is listed once. */
    private static void indexBean(Artifact bean, Map<String, TreeMap<String, Artifact>> beansByName) {
        Set<String> names = new LinkedHashSet<>();
        if (bean.name() != null && !bean.name().isBlank()) {
            names.add(bean.name());
        }
        if (bean.fields().get("aliases") instanceof List<?> aliases) {
            for (Object alias : aliases) {
                if (alias instanceof String a && !a.isBlank()) {
                    names.add(a);
                }
            }
        }
        for (String name : names) {
            beansByName.computeIfAbsent(name, ignored -> new TreeMap<>()).put(bean.id(), bean);
        }
    }

    /** Parse {@code java.method:<FQCN>#<name>(<params>)} → {@code <FQCN>#<name>} (signature ignored). */
    private static String methodKey(String javaMethodId) {
        if (!javaMethodId.startsWith(JAVA_METHOD_PREFIX)) {
            return null;
        }
        String body = javaMethodId.substring(JAVA_METHOD_PREFIX.length());
        int hash = body.indexOf('#');
        if (hash < 0) {
            return null;
        }
        String fqcn = body.substring(0, hash);
        String afterHash = body.substring(hash + 1);
        int paren = afterHash.indexOf('(');
        String bareName = paren < 0 ? afterHash : afterHash.substring(0, paren);
        return fqcn + "#" + bareName;
    }

    private Link link(Artifact entrypoint, String methodId, String fqcn, String method, String linkType,
            String beanRef) {
        String reason = beanRef == null
                ? "XML-config entrypoint handler " + fqcn + "#" + method + " (" + methodId + ")"
                : "XML-config entrypoint handler bean " + beanRef + " (" + fqcn + ") " + fqcn + "#" + method
                        + " (" + methodId + ")";
        String id = entrypoint.id() + ":" + linkType + ":" + methodId;
        return new Link(id, entrypoint.id(), methodId, linkType, Confidence.INFERRED, reason, Map.of(),
                PRODUCER, GENERATION_ID, List.of(handlerEvidence(entrypoint, reason)));
    }

    /**
     * Feature 510 (FR-004): the bean's class — an XML bean's {@code className}, else a {@code @Bean} method's
     * {@code returnTypeQualifiedName} (its {@code qualifiedName} is {@code Config#method()}), else a
     * {@code qualifiedName} that is a class name (a stereotype class). Null when none is.
     */
    static String beanClass(Artifact bean) {
        for (Object candidate : new Object[] {bean.fields().get("className"),
                bean.fields().get("returnTypeQualifiedName")}) {
            if (candidate instanceof String c && !c.isBlank()) {
                return c.trim();
            }
        }
        String qualifiedName = bean.qualifiedName();
        return qualifiedName == null || qualifiedName.isBlank() || qualifiedName.indexOf('#') >= 0 ? null
                : qualifiedName.trim();
    }

    /** Feature 510 (FR-004): entrypoint → bean, carrying the bean's class name when it has one. */
    private Link beanLink(Artifact entrypoint, Artifact bean, String className, String beanRef) {
        String reason = "XML-config entrypoint handler bean " + beanRef + " (" + bean.id() + ")"
                + (className == null ? "" : " of class " + className);
        String id = entrypoint.id() + ":" + HANDLER_BEAN_LINK_TYPE + ":" + bean.id();
        return new Link(id, entrypoint.id(), bean.id(), HANDLER_BEAN_LINK_TYPE, Confidence.INFERRED, reason,
                className == null ? Map.of() : Map.of("className", className), PRODUCER, GENERATION_ID,
                List.of(handlerEvidence(entrypoint, reason)));
    }

    private static Diagnostic unresolved(Artifact entrypoint, String handlerRef) {
        String path = sourcePath(entrypoint);
        Integer line = handlerLine(entrypoint);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entrypointId", entrypoint.id());
        details.put("handlerRef", handlerRef);
        details.put("path", path);
        if (line != null) {
            details.put("line", line);
        }
        String message = "XML-config entrypoint " + entrypoint.id() + " names handler '" + handlerRef
                + "', which is no indexed Java type and no spring.bean name or alias.";
        return new Diagnostic(HANDLER_REF_UNRESOLVED_CODE, DiagnosticSeverity.INFO, message,
                List.of(entrypoint.id()), path, List.of(), "Index the handler's class or the bean that declares "
                + "it, or correct the reference.", GENERATION_ID, PRODUCER, details);
    }

    /**
     * How many declarations one spring.bean artifact stands for: its {@code duplicateOccurrenceCount} when
     * the core already merged it (artifact contract only), else 1.
     */
    private static int declarationCount(Artifact bean) {
        Integer count = intField(bean, DUPLICATE_OCCURRENCES_FIELD);
        return count != null && count > 1 ? count : 1;
    }

    /** The core's survivor rule for a duplicate id: the least source location wins, the first on a tie. */
    private static Artifact keptOccurrence(Artifact kept, Artifact other) {
        String a = kept.sourceLocation();
        String b = other.sourceLocation();
        if (a == null) {
            return kept;
        }
        return b == null || b.compareTo(a) < 0 ? other : kept;
    }

    /** Bean artifact id → declaration count, for every candidate declared more than once. */
    private static Map<String, Integer> mergedDuplicates(TreeMap<String, Artifact> beans,
            Map<String, Integer> declarations) {
        Map<String, Integer> merged = new TreeMap<>();
        for (String beanId : beans.keySet()) {
            int count = declarations.getOrDefault(beanId, 1);
            if (count > 1) {
                merged.put(beanId, count);
            }
        }
        return merged;
    }

    private static Diagnostic ambiguous(Artifact entrypoint, String handlerRef, List<String> candidates,
            Map<String, Integer> merged) {
        String path = sourcePath(entrypoint);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entrypointId", entrypoint.id());
        details.put("handlerRef", handlerRef);
        details.put("candidateBeanIds", candidates);
        if (!merged.isEmpty()) {
            details.put("duplicateDeclarations", merged);
        }
        String message = "XML-config entrypoint " + entrypoint.id() + " names handler bean '" + handlerRef
                + "', which " + (candidates.size() > 1 ? candidates.size() + " spring.bean artifacts share"
                        : "is declared " + merged.values().iterator().next() + " times")
                + "; every candidate is linked"
                + (merged.isEmpty() ? "." : ", and a bean id declared more than once is linked through the declaration"
                        + " the index keeps (least source location) only.");
        return new Diagnostic(HANDLER_BEAN_AMBIGUOUS_CODE, DiagnosticSeverity.WARN, message,
                List.of(entrypoint.id()), path, List.of(), "Rename or alias the beans so the reference names one.",
                GENERATION_ID, PRODUCER, details);
    }

    private static String sourcePath(Artifact entrypoint) {
        Evidence source = entrypoint.evidence().isEmpty() ? null : entrypoint.evidence().get(0);
        return source != null && source.sourcePath() != null && !source.sourcePath().isBlank()
                ? source.sourcePath() : entrypoint.sourceLocation();
    }

    private static Integer handlerLine(Artifact entrypoint) {
        Integer line = intField(entrypoint, "handlerLineStart");
        if (line != null) {
            return line;
        }
        Evidence source = entrypoint.evidence().isEmpty() ? null : entrypoint.evidence().get(0);
        return source == null ? null : source.lineStart();
    }

    private static Evidence handlerEvidence(Artifact entrypoint, String reason) {
        Evidence source = entrypoint.evidence().isEmpty() ? null : entrypoint.evidence().get(0);
        String sourcePath = sourcePath(entrypoint);
        // FR-017 / constitution III: the link points at the HANDLER element, so its evidence carries the
        // handler element's TRUE start..end range (self-closing <event/> → end == start), captured at
        // indexing time by the matcher and carried on the artifact. We NEVER fabricate an end line; when the
        // handler range is unavailable (defensive) we fall back to lineEnd=null (approximate per FR-017).
        Integer handlerLineStart = intField(entrypoint, "handlerLineStart");
        Integer handlerLineEnd = intField(entrypoint, "handlerLineEnd");
        // Feature 338 (FR-003): the two regimes are SPLIT into two constructions with two LITERAL
        // precisions rather than one construction choosing between them. The producer knows which
        // regime it is in from the field's presence — not from the line arguments' nullity — and a
        // single site selecting `handlerLineStart != null ? EXACT_RANGE : PARTIAL_LINE` would be
        // textually indistinguishable from the nullity derivation the feature exists to remove.
        Evidence evidence;
        if (handlerLineStart != null) {
            // Both endpoints came from the handler element's TRUE StAX range (self-closing → end == start).
            evidence = new Evidence(PRODUCER, sourcePath, handlerLineStart, handlerLineEnd, "", reason,
                    Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        } else {
            // No reliable handler end line → approximate (NOT fabricated as start): the matched
            // element's start line is a NEAREST line for a handler that begins at or after it.
            evidence = new Evidence(PRODUCER, sourcePath, source != null ? source.lineStart() : null, null,
                    "", reason, Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE);
        }
        return evidence;
    }

    /** Reads an Integer-valued artifact field, tolerating Integer/Long/Number representations. */
    private static Integer intField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value instanceof Number n ? n.intValue() : null;
    }
}
