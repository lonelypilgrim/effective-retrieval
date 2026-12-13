package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class SpringBeanIndex {
    private final Map<String, Artifact> beansById;
    private final Map<String, List<Artifact>> beansByName;
    private final Map<String, List<Artifact>> beansByQualifier;
    private final Map<String, List<Artifact>> beansByJavaType;
    // Feature 201: SUPPLEMENTAL supertype-FQCN -> bean(s) index. Kept SEPARATE from beansByJavaType (the
    // concrete map) so supertype resolution can be a concrete-MISS FALLBACK, never unioned (FR-006).
    private final Map<String, List<Artifact>> beansBySupertypeJavaType;
    private final Map<String, List<Artifact>> javaArtifactsByQualifiedName;
    private final Map<String, List<Artifact>> javaTypesBySimpleName;

    private SpringBeanIndex(
            Map<String, Artifact> beansById,
            Map<String, List<Artifact>> beansByName,
            Map<String, List<Artifact>> beansByQualifier,
            Map<String, List<Artifact>> beansByJavaType,
            Map<String, List<Artifact>> beansBySupertypeJavaType,
            Map<String, List<Artifact>> javaArtifactsByQualifiedName,
            Map<String, List<Artifact>> javaTypesBySimpleName
    ) {
        this.beansById = Map.copyOf(beansById);
        this.beansByName = copyListMap(beansByName);
        this.beansByQualifier = copyListMap(beansByQualifier);
        this.beansByJavaType = copyListMap(beansByJavaType);
        this.beansBySupertypeJavaType = copyListMap(beansBySupertypeJavaType);
        this.javaArtifactsByQualifiedName = copyListMap(javaArtifactsByQualifiedName);
        this.javaTypesBySimpleName = copyListMap(javaTypesBySimpleName);
    }

    static SpringBeanIndex from(List<Artifact> artifacts) {
        Map<String, Artifact> beansById = new LinkedHashMap<>();
        Map<String, List<Artifact>> beansByName = new LinkedHashMap<>();
        Map<String, List<Artifact>> beansByQualifier = new LinkedHashMap<>();
        Map<String, List<Artifact>> beansByJavaType = new LinkedHashMap<>();
        Map<String, List<Artifact>> beansBySupertypeJavaType = new LinkedHashMap<>();
        Map<String, List<Artifact>> javaArtifactsByQualifiedName = new LinkedHashMap<>();
        Map<String, List<Artifact>> javaTypesBySimpleName = new LinkedHashMap<>();
        List<Artifact> springBeans = new ArrayList<>();
        for (Artifact artifact : artifacts == null ? List.<Artifact>of() : artifacts) {
            if (artifact.kind().startsWith("java.")) {
                add(javaArtifactsByQualifiedName, artifact.qualifiedName(), artifact);
                if (isJavaType(artifact)) {
                    add(javaTypesBySimpleName, simpleName(artifact.qualifiedName()), artifact);
                }
            }
            if ("spring.bean".equals(artifact.kind())) {
                springBeans.add(artifact);
                beansById.put(artifact.id(), artifact);
                String beanName = stringField(artifact, "beanName").orElse(artifact.name());
                add(beansByName, beanName, artifact);
                add(beansByQualifier, beanName, artifact);
                for (String alias : stringListField(artifact, "aliases")) {
                    add(beansByQualifier, alias, artifact);
                }
                stringField(artifact, "targetJavaQualifiedName")
                        .filter(value -> !value.contains("#"))
                        .ifPresent(value -> add(beansByJavaType, value, artifact));
                stringField(artifact, "className")
                        .ifPresent(value -> add(beansByJavaType, value, artifact));
                stringField(artifact, "returnTypeQualifiedName")
                        .ifPresent(value -> add(beansByJavaType, value, artifact));
            }
        }
        // Feature 201: build the SUPPLEMENTAL supertype index from each bean's impl java.class artifact
        // AFTER the concrete pass (so the java-type set is complete). Each bean is keyed under the FQCN of
        // every DIRECT declared interface / superclass that (a) qualifies in the impl's own import/package
        // context and (b) is itself an indexed java type (the FR-003 soundness gate against false keys).
        for (Artifact bean : springBeans) {
            for (Artifact implType : implTypesFor(bean, javaArtifactsByQualifiedName)) {
                for (String supertypeFqcn : SpringSupertypeResolver.directSupertypeCandidates(implType)) {
                    if (javaArtifactsByQualifiedName.containsKey(supertypeFqcn)) {
                        add(beansBySupertypeJavaType, supertypeFqcn, bean);
                    }
                }
            }
        }
        sortValues(beansByName);
        sortValues(beansByQualifier);
        sortValues(beansByJavaType);
        dedupSortValues(beansBySupertypeJavaType);
        sortValues(javaArtifactsByQualifiedName);
        sortValues(javaTypesBySimpleName);
        return new SpringBeanIndex(beansById, beansByName, beansByQualifier, beansByJavaType,
                beansBySupertypeJavaType, javaArtifactsByQualifiedName, javaTypesBySimpleName);
    }

    /**
     * Feature 201: the indexed impl {@code java.class}/type artifact(s) backing a bean, looked up by the
     * bean's concrete target FQCN ({@code targetJavaQualifiedName} or {@code className}). Bean-method beans
     * (targets containing {@code #}) are skipped — supertype resolution is for stereotype-class beans.
     */
    private static List<Artifact> implTypesFor(Artifact bean, Map<String, List<Artifact>> javaByQualifiedName) {
        List<Artifact> result = new ArrayList<>();
        for (String fieldName : List.of("targetJavaQualifiedName", "className")) {
            stringField(bean, fieldName)
                    .filter(value -> !value.contains("#"))
                    .ifPresent(fqcn -> javaByQualifiedName.getOrDefault(fqcn, List.of()).stream()
                            .filter(SpringBeanIndex::isJavaType)
                            .forEach(result::add));
        }
        return result;
    }

    List<Artifact> beans() {
        return beansById.values().stream().sorted(Comparator.comparing(Artifact::id)).toList();
    }

    Optional<Artifact> beanByDeclaringClass(String qualifiedClassName) {
        return beans().stream()
                .filter(bean -> stringField(bean, "declaringClass").filter(qualifiedClassName::equals).isPresent())
                .findFirst();
    }

    Optional<Artifact> javaTargetFor(Artifact bean) {
        Optional<String> target = stringField(bean, "targetJavaQualifiedName");
        if (target.isEmpty()) {
            target = stringField(bean, "className");
        }
        if (target.isPresent()) {
            List<Artifact> exact = javaArtifactsByQualifiedName.getOrDefault(target.get(), List.of());
            if (exact.size() == 1) {
                return Optional.of(exact.getFirst());
            }
        }
        Optional<String> declaringClass = stringField(bean, "declaringClass");
        Optional<String> factoryMethod = stringField(bean, "factoryMethod");
        if (declaringClass.isPresent() && factoryMethod.isPresent()) {
            List<Artifact> methods = javaArtifactsByQualifiedName.values().stream()
                    .flatMap(List::stream)
                    .filter(artifact -> "java.method".equals(artifact.kind()))
                    .filter(artifact -> artifact.qualifiedName().startsWith(declaringClass.get() + "#" + factoryMethod.get() + "("))
                    .sorted(Comparator.comparing(Artifact::id))
                    .toList();
            if (methods.size() == 1) {
                return Optional.of(methods.getFirst());
            }
        }
        return Optional.empty();
    }

    /**
     * Feature 150 (gate-3 I1) — the {@code java.method} artifacts declared on {@code declaringTypeFqcn}
     * whose method name is {@code methodName}, deterministically sorted by id. Used by the
     * {@code spring.endpoint → java.method} resolution (a handler method may be overloaded — the caller
     * decides EXACT-when-unique vs INFERRED fallback). {@code javaTargetFor(...)} is bean-definition-specific
     * (it reads bean target fields), so the endpoint linker needs this generic FQCN+name lookup.
     */
    List<Artifact> methodsFor(String declaringTypeFqcn, String methodName) {
        if (declaringTypeFqcn == null || declaringTypeFqcn.isBlank()
                || methodName == null || methodName.isBlank()) {
            return List.of();
        }
        String prefix = declaringTypeFqcn + "#" + methodName + "(";
        return javaArtifactsByQualifiedName.values().stream()
                .flatMap(List::stream)
                .filter(artifact -> "java.method".equals(artifact.kind()))
                .filter(artifact -> artifact.qualifiedName().startsWith(prefix))
                .sorted(Comparator.comparing(Artifact::id))
                .toList();
    }

    /**
     * Feature 150 (gate-3 I1) — the indexed {@code java.class}/interface/enum/record artifact for an exact
     * FQCN, when present and unique. Used for the INFERRED {@code spring.endpoint → java.class} fallback when
     * a handler-method signature cannot be uniquely resolved.
     */
    Optional<Artifact> typeByQualifiedName(String fqcn) {
        if (fqcn == null || fqcn.isBlank()) {
            return Optional.empty();
        }
        List<Artifact> candidates = javaArtifactsByQualifiedName.getOrDefault(fqcn, List.of()).stream()
                .filter(SpringBeanIndex::isJavaType)
                .toList();
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    Resolution resolveQualifier(String qualifier) {
        return new Resolution(beansByQualifier.getOrDefault(qualifier, List.of()));
    }

    Resolution resolveType(String fullyQualifiedType) {
        return new Resolution(beansByJavaType.getOrDefault(fullyQualifiedType, List.of()));
    }

    /**
     * Feature 201: resolve an injection-point FQCN against the SUPPLEMENTAL supertype index — the beans whose
     * impl declares this FQCN as a DIRECT interface/superclass. Consulted ONLY as a concrete-MISS fallback by
     * the caller (never unioned into the concrete candidate set, FR-006).
     */
    Resolution resolveSupertype(String fullyQualifiedType) {
        return new Resolution(beansBySupertypeJavaType.getOrDefault(fullyQualifiedType, List.of()));
    }

    List<String> javaTypeCandidates(String sourceType, SpringJavaTypeResolver.FileContext fileContext) {
        List<String> candidates = new ArrayList<>();
        String normalized = SpringJavaTypeResolver.normalizeSourceType(sourceType);
        if (normalized.isBlank() || SpringJavaTypeResolver.isPrimitive(normalized)) {
            return List.of();
        }
        if (normalized.contains(".")) {
            if (javaArtifactsByQualifiedName.containsKey(normalized)) {
                candidates.add(normalized);
            }
            return List.copyOf(candidates);
        }
        fileContext.explicitImport(normalized)
                .filter(javaArtifactsByQualifiedName::containsKey)
                .ifPresent(candidates::add);
        String samePackage = fileContext.packageName().isBlank()
                ? normalized
                : fileContext.packageName() + "." + normalized;
        if (javaArtifactsByQualifiedName.containsKey(samePackage)) {
            candidates.add(samePackage);
        }
        for (String wildcardPackage : fileContext.wildcardImports()) {
            String imported = wildcardPackage + "." + normalized;
            if (javaArtifactsByQualifiedName.containsKey(imported)) {
                candidates.add(imported);
            }
        }
        for (Artifact artifact : javaTypesBySimpleName.getOrDefault(normalized, List.of())) {
            if (!candidates.contains(artifact.qualifiedName())) {
                candidates.add(artifact.qualifiedName());
            }
        }
        return List.copyOf(candidates);
    }

    static Optional<String> stringField(Artifact artifact, String fieldName) {
        Object value = artifact.fields().get(fieldName);
        return value instanceof String text && !text.isBlank() ? Optional.of(text) : Optional.empty();
    }

    @SuppressWarnings("unchecked")
    static List<String> stringListField(Artifact artifact, String fieldName) {
        Object value = artifact.fields().get(fieldName);
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .toList();
    }

    private static boolean isJavaType(Artifact artifact) {
        return List.of("java.class", "java.interface", "java.record", "java.enum").contains(artifact.kind());
    }

    private static void add(Map<String, List<Artifact>> map, String key, Artifact artifact) {
        if (key == null || key.isBlank()) {
            return;
        }
        map.computeIfAbsent(key, ignored -> new ArrayList<>()).add(artifact);
    }

    private static void sortValues(Map<String, List<Artifact>> map) {
        map.replaceAll((key, value) -> value.stream().sorted(Comparator.comparing(Artifact::id)).toList());
    }

    // Feature 201: a bean may declare the SAME supertype FQCN via more than one impl artifact (or duplicate
    // lookups); dedup by id so the supertype index never double-counts one bean into a false ambiguity.
    private static void dedupSortValues(Map<String, List<Artifact>> map) {
        map.replaceAll((key, value) -> {
            Map<String, Artifact> byId = new LinkedHashMap<>();
            value.forEach(artifact -> byId.putIfAbsent(artifact.id(), artifact));
            return byId.values().stream().sorted(Comparator.comparing(Artifact::id)).toList();
        });
    }

    private static Map<String, List<Artifact>> copyListMap(Map<String, List<Artifact>> input) {
        Map<String, List<Artifact>> output = new LinkedHashMap<>();
        input.forEach((key, value) -> output.put(key, List.copyOf(value)));
        return Map.copyOf(output);
    }

    private static String simpleName(String qualifiedName) {
        int dot = qualifiedName.lastIndexOf('.');
        return dot < 0 ? qualifiedName : qualifiedName.substring(dot + 1);
    }

    record Resolution(List<Artifact> candidates) {
        Resolution {
            candidates = List.copyOf(candidates == null ? List.of() : candidates);
        }

        List<String> candidateIds() {
            return candidates.stream().map(Artifact::id).toList();
        }

        Optional<Artifact> unique() {
            return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
        }
    }
}
