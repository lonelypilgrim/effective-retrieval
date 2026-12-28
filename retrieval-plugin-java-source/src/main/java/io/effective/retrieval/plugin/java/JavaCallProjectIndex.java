package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

final class JavaCallProjectIndex {
    /** The pattern {@code String.replaceAll("\\s+", ...)} compiles on every call (feature 494). */
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation"
    );

    private final Map<String, Artifact> typesByQualifiedName;
    private final Map<String, List<Artifact>> typesBySimpleName;
    private final Map<String, List<Artifact>> methodsByTypeAndName;
    private final Map<String, List<Artifact>> constructorsByType;
    private final List<String> packagePrefixes;
    // CG5 (Feature 277, D1): additive read-only per-type field index built from `java.field` artifacts
    // (NOT indexed before CG5). typeFQN -> fieldName -> FieldInfo. Consumed only by the inherited-field
    // walk + the field-access scope typer; existing maps/behavior unchanged (FR-009/FR-011).
    private final Map<String, Map<String, FieldInfo>> fieldsByType;

    /**
     * CG5 (Feature 277, E1): a declared field's type + visibility metadata, sourced verbatim from its
     * {@code java.field} artifact. {@code isStatic} does not change the name→type mapping but is carried
     * for completeness; {@code packageName} drives cross-package package-private visibility (D3).
     */
    record FieldInfo(String fieldType, String visibility, boolean isStatic, String packageName, boolean duplicate) {
        FieldInfo(String fieldType, String visibility, boolean isStatic, String packageName) {
            this(fieldType, visibility, isStatic, packageName, false);
        }
    }

    private JavaCallProjectIndex(
            Map<String, Artifact> typesByQualifiedName,
            Map<String, List<Artifact>> typesBySimpleName,
            Map<String, List<Artifact>> methodsByTypeAndName,
            Map<String, List<Artifact>> constructorsByType,
            List<String> packagePrefixes,
            Map<String, Map<String, FieldInfo>> fieldsByType
    ) {
        this.typesByQualifiedName = Map.copyOf(typesByQualifiedName);
        this.typesBySimpleName = copyLists(typesBySimpleName);
        this.methodsByTypeAndName = copyLists(methodsByTypeAndName);
        this.constructorsByType = copyLists(constructorsByType);
        this.packagePrefixes = List.copyOf(packagePrefixes);
        Map<String, Map<String, FieldInfo>> fieldsCopy = new LinkedHashMap<>();
        fieldsByType.forEach((type, fields) -> fieldsCopy.put(type, Map.copyOf(fields)));
        this.fieldsByType = Map.copyOf(fieldsCopy);
    }

    static JavaCallProjectIndex from(List<Artifact> artifacts) {
        Map<String, Artifact> typesByQualifiedName = new LinkedHashMap<>();
        Map<String, List<Artifact>> typesBySimpleName = new LinkedHashMap<>();
        Map<String, List<Artifact>> methodsByTypeAndName = new LinkedHashMap<>();
        Map<String, List<Artifact>> constructorsByType = new LinkedHashMap<>();
        Map<String, Map<String, FieldInfo>> fieldsByType = new LinkedHashMap<>();
        TreeSet<String> packagePrefixes = new TreeSet<>();

        // CG2 (Feature 274, FR-003): the Feature-064 implementorsByInterfaceSimpleName index existed ONLY
        // to power the single-implementor redirect (now retired). It is removed; `interfaceNames`/
        // `typesBySimpleName` are KEPT (Feature-242 supertype walk + CG1 TypeResolver still use them).
        for (Artifact artifact : artifacts == null ? List.<Artifact>of() : artifacts) {
            if (TYPE_KINDS.contains(artifact.kind())) {
                String qualifiedName = artifact.qualifiedName();
                typesByQualifiedName.put(qualifiedName, artifact);
                typesBySimpleName.computeIfAbsent(simpleName(qualifiedName), ignored -> new ArrayList<>()).add(artifact);
                packageName(qualifiedName).ifPresent(packagePrefixes::add);
            } else if ("java.method".equals(artifact.kind())) {
                String typeName = containingType(artifact).orElse(typeFromMemberQualifiedName(artifact.qualifiedName()));
                String methodName = memberName(artifact);
                methodsByTypeAndName.computeIfAbsent(typeName + "#" + methodName, ignored -> new ArrayList<>()).add(artifact);
            } else if ("java.constructor".equals(artifact.kind())) {
                String typeName = containingType(artifact).orElse(typeFromMemberQualifiedName(artifact.qualifiedName()));
                constructorsByType.computeIfAbsent(typeName, ignored -> new ArrayList<>()).add(artifact);
            } else if ("java.field".equals(artifact.kind())) {
                // CG5 (Feature 277, D1): index the declared field's type + visibility keyed on the
                // declaring type FQN (CONTAINING_TYPE) then the field name (from the `<FQN>#<name>` id).
                String typeName = containingType(artifact).orElse(typeFromMemberQualifiedName(artifact.qualifiedName()));
                String fieldName = memberName(artifact);
                fieldsByType.computeIfAbsent(typeName, ignored -> new LinkedHashMap<>())
                        .merge(fieldName, fieldInfo(artifact), (old, next) -> new FieldInfo(next.fieldType(),
                                next.visibility(), next.isStatic(), next.packageName(), true));
            }
        }

        sortValues(typesBySimpleName);
        sortValues(methodsByTypeAndName);
        sortValues(constructorsByType);
        return new JavaCallProjectIndex(typesByQualifiedName, typesBySimpleName, methodsByTypeAndName,
                constructorsByType, new ArrayList<>(packagePrefixes), fieldsByType);
    }

    Optional<Artifact> type(String qualifiedName) {
        return Optional.ofNullable(typesByQualifiedName.get(qualifiedName));
    }

    /** CG5 (Feature 277, D1): the declaring type's declared fields (name → FieldInfo); empty on miss. */
    Map<String, FieldInfo> fieldsOf(String typeFqn) {
        return fieldsByType.getOrDefault(typeFqn, Map.of());
    }

    /**
     * Feature 468: the supertype names exactly as {@link #supertypeFqns} reads them (superclass first,
     * then interfaces), unresolved. The {@code supers:} resolution key digests this list.
     */
    static List<String> supertypeNames(Artifact typeArtifact) {
        List<String> out = new ArrayList<>();
        superclassName(typeArtifact).ifPresent(out::add);
        out.addAll(allInterfaceNames(typeArtifact));
        return out;
    }

    /**
     * CG5 (Feature 277, D2): the DIRECT supertype FQNs of {@code typeArtifact} resolved to project-local
     * types — superclass first (absolute precedence), then interfaces in declared order — reusing the
     * SAME supertype data + resolution as the Feature-242 walk ({@code superclassName}/{@code
     * allInterfaceNames}/{@code resolveProjectTypeFqn}). Non-project-local (external) supertypes are
     * dropped (their fields are unreachable). Used by the inherited-field walk; CG1-reuse, no re-derive.
     */
    List<String> supertypeFqns(Artifact typeArtifact) {
        List<String> out = new ArrayList<>();
        superclassName(typeArtifact).flatMap(this::resolveProjectTypeFqn).ifPresent(out::add);
        for (String iface : allInterfaceNames(typeArtifact)) {
            resolveProjectTypeFqn(iface).ifPresent(fqn -> {
                if (!out.contains(fqn)) {
                    out.add(fqn);
                }
            });
        }
        return out;
    }

    private static FieldInfo fieldInfo(Artifact artifact) {
        String fieldType = stringField(artifact, JavaArtifactFields.FIELD_TYPE);
        String visibility = stringField(artifact, JavaArtifactFields.VISIBILITY);
        boolean isStatic = artifact.fields().get(JavaArtifactFields.STATIC) instanceof Boolean b && b;
        String packageName = stringField(artifact, JavaArtifactFields.PACKAGE_NAME);
        return new FieldInfo(fieldType, visibility, isStatic, packageName, artifact.fields().containsKey("duplicateOccurrenceCount"));
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value == null ? "" : String.valueOf(value);
    }

    List<Artifact> typesBySimpleName(String simpleName) {
        return typesBySimpleName.getOrDefault(simpleName, List.of());
    }

    List<Artifact> methodCandidates(String typeName, String methodName) {
        return methodsByTypeAndName.getOrDefault(typeName + "#" + methodName, List.of());
    }

    private static List<String> interfaceNames(Artifact artifact) {
        if (artifact.fields().get(JavaArtifactFields.INTERFACES) instanceof List<?> interfaces) {
            return interfaces.stream()
                    .map(String::valueOf)
                    .filter(name -> !name.isBlank())
                    .toList();
        }
        return List.of();
    }

    List<Artifact> constructorCandidates(String typeName) {
        return constructorsByType.getOrDefault(typeName, List.of());
    }

    boolean hasProjectPackagePrefix(String qualifiedName) {
        return packagePrefixes.stream().anyMatch(prefix -> qualifiedName.equals(prefix) || qualifiedName.startsWith(prefix + "."));
    }

    static int parameterCount(Artifact artifact) {
        Object parameters = artifact.fields().get(JavaArtifactFields.PARAMETERS);
        if (parameters instanceof List<?> list) {
            return list.size();
        }
        int open = artifact.id().lastIndexOf('(');
        int close = artifact.id().lastIndexOf(')');
        if (open < 0 || close <= open + 1) {
            return 0;
        }
        return artifact.id().substring(open + 1, close).split(",", -1).length;
    }

    static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return "";
        }
        return collapseWhitespace(type.trim());
    }

    /**
     * Feature 494: exactly {@code trimmed.replaceAll("\\s+", " ")}, without compiling a pattern per call.
     * Without {@code UNICODE_CHARACTER_CLASS}, {@code \s} is the six characters tested here, so a string
     * holding none of them is returned as is: {@code Matcher.replaceAll} would return an equal string.
     * Callers compare results with {@code equals} only.
     */
    static String collapseWhitespace(String trimmed) {
        for (int i = 0, n = trimmed.length(); i < n; i++) {
            char c = trimmed.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r') {
                return WHITESPACE_RUN.matcher(trimmed).replaceAll(" ");
            }
        }
        return trimmed;
    }

    static String simpleName(String qualifiedName) {
        String normalized = eraseGenericArguments(normalizeType(qualifiedName));
        int dot = normalized.lastIndexOf('.');
        return dot < 0 ? normalized : normalized.substring(dot + 1);
    }

    static String eraseGenericArguments(String type) {
        String normalized = normalizeType(type);
        StringBuilder result = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0) {
                result.append(ch);
            }
        }
        return result.toString().replace("[]", "").replace("...", "").trim();
    }

    private static Optional<String> containingType(Artifact artifact) {
        Object value = artifact.fields().get(JavaArtifactFields.CONTAINING_TYPE);
        return value instanceof String type && !type.isBlank() ? Optional.of(type) : Optional.empty();
    }

    // Feature 163: package-visible accessors so JavaResolutionKeys (the shared key-minting helper) can
    // mint a DERIVED key from an artifact through the SAME normalization the BUILD uses (RISK-3 parity).
    static boolean isTypeKind(String kind) {
        return TYPE_KINDS.contains(kind);
    }

    static Optional<String> containingTypeOf(Artifact artifact) {
        return containingType(artifact);
    }

    static String typeOfMember(Artifact artifact) {
        return typeFromMemberQualifiedName(artifact.qualifiedName());
    }

    static String memberNameOf(Artifact artifact) {
        return memberName(artifact);
    }

    // CG2 (Feature 274, FR-003): declaredInterfaceSimpleNames() (Feature-163) was retired with the
    // single-implementor redirect's iface-key closure — interface membership is no longer a resolution
    // input. `interfaceNames` is KEPT (Feature-242 allInterfaceNames supertype walk still uses it).

    private static String memberName(Artifact artifact) {
        String qualifiedName = artifact.qualifiedName();
        int hash = qualifiedName.indexOf('#');
        int paren = qualifiedName.indexOf('(', hash + 1);
        if (hash >= 0 && paren > hash) {
            return qualifiedName.substring(hash + 1, paren);
        }
        return artifact.name();
    }

    private static String typeFromMemberQualifiedName(String qualifiedName) {
        int hash = qualifiedName == null ? -1 : qualifiedName.indexOf('#');
        return hash < 0 ? "" : qualifiedName.substring(0, hash);
    }

    private static Optional<String> packageName(String qualifiedName) {
        int dot = qualifiedName.lastIndexOf('.');
        return dot <= 0 ? Optional.empty() : Optional.of(qualifiedName.substring(0, dot));
    }

    private static Map<String, List<Artifact>> copyLists(Map<String, List<Artifact>> input) {
        Map<String, List<Artifact>> copy = new LinkedHashMap<>();
        input.forEach((key, value) -> copy.put(key, List.copyOf(value)));
        return copy;
    }

    private static void sortValues(Map<String, List<Artifact>> values) {
        Comparator<Artifact> byId = Comparator.comparing(Artifact::id);
        values.replaceAll((key, artifacts) -> {
            artifacts.sort(byId);
            return artifacts;
        });
    }

    // ---- Feature 242: declaring-type resolution for ASM-confirmed call retargeting -------------------

    private static final int MAX_SUPERTYPE_WALK = 30;

    /**
     * Feature 242 (FR-002/FR-003, D8/D9): resolve a bytecode-confirmed call target to a project METHOD
     * artifact. The bytecode {@code ownerFqn} is the static receiver type; the method may be declared on a
     * supertype (inherited virtual call). Walk owner → superclass chain → interfaces (declared order,
     * depth-bounded, first match wins), matching by name + arity and refining same-arity overloads by the
     * JVM {@code descriptor}. Returns empty when no project type in the chain declares it (external/
     * unmapped → FR-017/FR-018) or a same-arity overload set cannot be disambiguated by descriptor.
     */
    Optional<Artifact> declaringMethod(String ownerFqn, String methodName, int arity, String descriptor) {
        return walkDeclaringMethod(ownerFqn, methodName, arity, descriptor, new java.util.HashSet<>(), 0);
    }

    private Optional<Artifact> walkDeclaringMethod(String typeFqn, String methodName, int arity,
            String descriptor, Set<String> visited, int depth) {
        if (typeFqn == null || depth > MAX_SUPERTYPE_WALK || !visited.add(typeFqn)) {
            return Optional.empty();
        }
        Optional<Artifact> typeArtifact = type(typeFqn);
        if (typeArtifact.isEmpty()) {
            // External/unknown type: cannot inspect its members or supertypes → stop this branch (FR-017).
            return Optional.empty();
        }
        List<Artifact> candidates = methodCandidates(typeFqn, methodName).stream()
                .filter(method -> parameterCount(method) == arity)
                .toList();
        if (candidates.size() == 1) {
            return Optional.of(candidates.get(0));
        }
        if (candidates.size() > 1) {
            // Same-arity overloads on this type: the descriptor must pick exactly one, else no retarget.
            return matchByDescriptor(candidates, descriptor);
        }
        // Superclass chain has ABSOLUTE precedence (a class method overrides interface defaults), so it is
        // tried first and short-circuits — this is NOT a diamond.
        Optional<String> superFqn = superclassName(typeArtifact.get()).flatMap(this::resolveProjectTypeFqn);
        if (superFqn.isPresent()) {
            Optional<Artifact> viaSuper = walkDeclaringMethod(superFqn.get(), methodName, arity, descriptor,
                    visited, depth + 1);
            if (viaSuper.isPresent()) {
                return viaSuper;
            }
        }
        // Interfaces: a genuine diamond (two interfaces declaring the same method with no overriding class
        // method) is ambiguous — REFUSE rather than guess a sibling (FR-003).
        java.util.Set<String> distinct = new java.util.LinkedHashSet<>();
        Artifact match = null;
        for (String iface : allInterfaceNames(typeArtifact.get())) {
            Optional<String> ifaceFqn = resolveProjectTypeFqn(iface);
            if (ifaceFqn.isEmpty()) {
                continue;
            }
            Optional<Artifact> found = walkDeclaringMethod(ifaceFqn.get(), methodName, arity, descriptor,
                    visited, depth + 1);
            if (found.isPresent() && distinct.add(found.get().id())) {
                match = found.get();
            }
        }
        return distinct.size() == 1 ? Optional.of(match) : Optional.empty();
    }

    /**
     * Feature 278 / CG6 (FR-002, R2): resolve a bytecode-confirmed {@code <init>} call to a project
     * CONSTRUCTOR artifact. Unlike {@link #declaringMethod}, constructors are NOT inherited, so this is a
     * DIRECT {@code constructorsByType.get(ownerFqn)} lookup with NO superclass/interface walk: a
     * {@code new Sub()} must resolve to {@code Sub}'s own declared constructor, never a parent's. Filter by
     * arity; on a same-arity overload tie, disambiguate by the bytecode {@code descriptor} parameter types
     * (the SAME {@link #matchByDescriptor} the method path uses). Returns empty when the owner is not
     * project-indexed (external or under a project package prefix but not indexed) or no declared
     * constructor uniquely matches.
     */
    Optional<Artifact> declaringConstructor(String ownerFqn, int arity, String descriptor) {
        if (ownerFqn == null) {
            return Optional.empty();
        }
        List<Artifact> candidates = constructorCandidates(ownerFqn).stream()
                .filter(ctor -> parameterCount(ctor) == arity)
                .toList();
        if (candidates.size() == 1) {
            return Optional.of(candidates.get(0));
        }
        if (candidates.size() > 1) {
            // Same-arity overloads: the bytecode descriptor must pick exactly one, else no retarget.
            return matchByDescriptor(candidates, descriptor);
        }
        return Optional.empty();
    }

    /** Prefer the bytecode-enriched supertype FQN (241), else the source-written {@code superclass}. */
    private static Optional<String> superclassName(Artifact artifact) {
        Object enriched = artifact.fields().get(JavaArtifactFields.ENRICHED_SUPER_TYPE);
        if (enriched instanceof String value && !value.isBlank()) {
            return Optional.of(value);
        }
        Object source = artifact.fields().get(JavaArtifactFields.SUPERCLASS);
        return source instanceof String value && !value.isBlank() ? Optional.of(value) : Optional.empty();
    }

    private static List<String> allInterfaceNames(Artifact artifact) {
        List<String> names = new ArrayList<>(interfaceNames(artifact));
        if (artifact.fields().get(JavaArtifactFields.ENRICHED_INTERFACES) instanceof List<?> enriched) {
            enriched.stream().map(String::valueOf).filter(name -> !name.isBlank()).forEach(names::add);
        }
        return names;
    }

    /** Resolve a (possibly simple, possibly qualified, possibly generic) type name to a project FQN. */
    private Optional<String> resolveProjectTypeFqn(String name) {
        String erased = eraseGenericArguments(normalizeType(name));
        if (erased.isEmpty()) {
            return Optional.empty();
        }
        if (typesByQualifiedName.containsKey(erased)) {
            return Optional.of(erased);
        }
        List<Artifact> bySimple = typesBySimpleName.getOrDefault(simpleName(erased), List.of());
        return bySimple.size() == 1 ? Optional.of(bySimple.get(0).qualifiedName()) : Optional.empty();
    }

    /** Among same-arity overloads, return the one whose erased parameter simple names match the descriptor. */
    private static Optional<Artifact> matchByDescriptor(List<Artifact> candidates, String descriptor) {
        List<String> wanted = descriptorParameterSimpleNames(descriptor);
        List<Artifact> matches = candidates.stream()
                .filter(candidate -> parameterSimpleNames(candidate).equals(wanted))
                .toList();
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    private static List<String> parameterSimpleNames(Artifact artifact) {
        if (artifact.fields().get(JavaArtifactFields.PARAMETERS) instanceof List<?> params) {
            return params.stream()
                    .map(param -> param instanceof Map<?, ?> map ? String.valueOf(map.get("type"))
                            : String.valueOf(param))
                    .map(type -> simpleName(eraseGenericArguments(type)))
                    .toList();
        }
        return List.of();
    }

    /** Parse a JVM method descriptor's parameter types into erased simple names (arrays/generics stripped). */
    static List<String> descriptorParameterSimpleNames(String descriptor) {
        if (descriptor == null || descriptor.indexOf('(') < 0) {
            return List.of();
        }
        String params = descriptor.substring(descriptor.indexOf('(') + 1, descriptor.lastIndexOf(')'));
        List<String> names = new ArrayList<>();
        int i = 0;
        while (i < params.length()) {
            while (i < params.length() && params.charAt(i) == '[') {
                i++; // strip array dimensions
            }
            char c = params.charAt(i);
            if (c == 'L') {
                int semi = params.indexOf(';', i);
                String internal = params.substring(i + 1, semi);
                names.add(simpleName(internal.replace('/', '.').replace('$', '.')));
                i = semi + 1;
            } else {
                names.add(PRIMITIVE_NAMES.getOrDefault(c, String.valueOf(c)));
                i++;
            }
        }
        return names;
    }

    private static final Map<Character, String> PRIMITIVE_NAMES = Map.of(
            'I', "int", 'J', "long", 'Z', "boolean", 'B', "byte",
            'C', "char", 'S', "short", 'F', "float", 'D', "double");
}
