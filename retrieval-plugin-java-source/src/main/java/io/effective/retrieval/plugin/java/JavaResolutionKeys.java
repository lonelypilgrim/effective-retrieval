package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 163 (FR-002/FR-011/RISK-3): the SINGLE source of truth for the opaque resolution-key strings
 * shared by two callers:
 *
 * <ul>
 *   <li>the CAPTURE side ({@link JavaCallResolver}) — records EVERY index probe a call issues (hit or
 *       miss) so a file is pulled into the closure whenever a key it consulted changes cardinality;</li>
 *   <li>the DERIVE side ({@link JavaSourceResolutionKeyDeriver}) — maps a changed file's artifacts to the
 *       keys whose cardinality their presence affects.</li>
 * </ul>
 *
 * <p>Both mint keys through THESE static methods using the SAME {@link JavaCallProjectIndex}
 * normalization helpers ({@code simpleName}, {@code eraseGenericArguments}, {@code parameterCount},
 * {@code containingType}), so a captured key byte-matches a derived key (the parity guard, test (n)).
 */
final class JavaResolutionKeys {

    private JavaResolutionKeys() {
    }

    static String type(String fqn) {
        return "type:" + JavaCallProjectIndex.eraseGenericArguments(fqn);
    }

    static String selfType(String id) { return "self-type:" + id; }

    static String simpleName(String simple) {
        return "simpleName:" + simple;
    }

    // CG2 (Feature 274, FR-003): the `iface(...)` key minter was retired alongside the single-implementor
    // redirect — interface membership is no longer a call-resolution input (see keysAffectedBy above).

    /** A method key with an explicit DECLARED arity (mirrors {@code candidatesByArity} exact-arity). */
    static String method(String typeFqn, String methodName, int arity) {
        return "method:" + typeFqn + "#" + methodName + "#" + arity;
    }

    private static final Set<String> PRIMITIVES = Set.of(
            "boolean", "byte", "char", "short", "int", "long", "float", "double");

    static String publicSignature(String owner, String name, List<?> types) {
        return "publicSignature:" + owner + "#" + name + types;
    }

    static String staticSignature(String owner, String name, String primitive) {
        return "publicStaticSignature:" + owner + "#" + name + "(" + primitive + ")";
    }

    /** The all-arity fallback method key (captured when the exact-arity bucket was empty). */
    static String methodAllArity(String typeFqn, String methodName) {
        return "method:" + typeFqn + "#" + methodName + "#*";
    }

    /** A constructor key — ALL arities (a different-arity ctor flips a no-exact-arity call). */
    static String ctor(String typeFqn) {
        return "ctor:" + typeFqn + "#<init>";
    }

    /**
     * Feature 468 (FR-006, plan D3): the scope a declaring type resolves names in. A declared return or
     * field type is resolved in its declaring file's package and imports, so a file that resolved one
     * must re-link when that scope changes. The key carries the scope's digest: an import edit removes
     * the old key and adds a new one, and the count comparison pulls in every file that captured the old.
     */
    static String scope(JavaCallResolver.FileContext declaring) {
        List<String> lines = new ArrayList<>();
        // Each line names its list, so an import moving between the single-type and on-demand lists
        // (import z.X; vs import z.X.*;) changes the digest even where the sorted text would not.
        lines.add("package " + declaring.packageName());
        declaring.importsBySimpleName().values().stream().sorted().forEach(fqn -> lines.add("import " + fqn));
        declaring.wildcardImports().stream().sorted().forEach(pkg -> lines.add("import " + pkg + ".*"));
        return "scope:" + JavaCallProjectIndex.eraseGenericArguments(declaring.enclosingType()) + "="
                + digest(String.join("\n", lines));
    }

    /** The scope key of a type artifact, or empty when it records neither package nor imports. */
    static Optional<String> scope(Artifact type) {
        return JavaCallResolver.FileContext.ofDeclaringType(type).map(JavaResolutionKeys::scope);
    }

    static String fieldTypeShadow(String owner, String name) {
        return "field-type-shadow:" + owner + "#" + name;
    }

    /** The normal import map collapses collisions and excludes type parameters. */
    static Set<String> fieldTypeShadows(Artifact owner) {
        var shadows = new LinkedHashSet<String>();
        if (owner.fields().get(JavaArtifactFields.TYPE_PARAMETERS) instanceof List<?> params) {
            for (var param : params) {
                if (param instanceof Map<?, ?> entry && entry.get("name") instanceof String name)
                    shadows.add(fieldTypeShadow(owner.qualifiedName(), name));
            }
        }
        if (owner.fields().get(JavaArtifactFields.IMPORTS) instanceof Map<?, ?> imports
                && imports.get("normal") instanceof List<?> names) {
            var seen = new LinkedHashSet<String>();
            for (var imported : names) {
                String name = JavaCallProjectIndex.simpleName(imported.toString());
                if (!seen.add(name)) shadows.add(fieldTypeShadow(owner.qualifiedName(), name));
            }
        }
        return shadows;
    }

    // An explicit static import may name a nested interface instead of a same-package type.
    // Changing only that import leaves the normal file-scope digest unchanged.
    static String staticImport(Artifact owner, String simpleName) {
        return "static-import:" + owner.qualifiedName() + "#" + simpleName;
    }

    static Set<String> staticImports(Artifact owner) {
        if (!(owner.fields().get(JavaArtifactFields.IMPORTS) instanceof Map<?, ?> imports)) {
            return Set.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        if (imports.get("static") instanceof List<?> names) {
            for (Object name : names) {
                keys.add(staticImport(owner, JavaCallProjectIndex.simpleName(name.toString())));
            }
        }
        if (imports.get("wildcard") instanceof List<?> wildcards
                && wildcards.stream().anyMatch(name -> name.toString().startsWith("static "))) {
            keys.add(staticImport(owner, "*"));
        }
        return keys;
    }

    /** Feature 468 (FR-006): a method's declared return type, as {@code chainedReturnType} reads it. */
    static Optional<String> returnType(Artifact method) {
        return declaredType(method, JavaArtifactFields.RETURN_TYPE).map(erased -> "rtype:" + memberType(method)
                + "#" + JavaCallProjectIndex.memberNameOf(method) + "#" + JavaCallProjectIndex.parameterCount(method)
                + "=" + erased);
    }

    /** Feature 468 (FR-006): a field's declared type, as receiver typing reads it. */
    static Optional<String> fieldType(Artifact field) {
        Object declared = field == null ? null : field.fields().get(JavaArtifactFields.FIELD_TYPE);
        return declared == null ? Optional.empty()
                : fieldType(memberType(field), field.name(), String.valueOf(declared));
    }

    /** The capture-side form: the declaring type and name the index keys a field by, and its declared type. */
    static Optional<String> fieldType(String declaringType, String fieldName, String declaredType) {
        if (declaredType == null || declaredType.isBlank()) {
            return Optional.empty();
        }
        return Optional.of("ftype:" + declaringType + "#" + fieldName + "="
                + JavaCallProjectIndex.eraseGenericArguments(declaredType));
    }

    /**
     * Feature 469 (FR-001): whether a type declares a field of this name. Both field walks record it for
     * every type they consult, hit or miss, so adding, removing or renaming a field re-links the callers
     * that looked the name up on that type.
     */
    static String fieldPresence(String declaringType, String fieldName) {
        return "field:" + declaringType + "#" + fieldName;
    }

    /** The derive-side form: the declaring type and name the index keys a field by. */
    static String fieldPresence(Artifact field) {
        return fieldPresence(memberType(field), field.name());
    }

    /**
     * Feature 469 (FR-002): a field's DECLARED visibility as the artifact stores it (empty when absent, as
     * {@code JavaCallProjectIndex.FieldInfo} reads it). An interface constant's implicit publicness is not
     * folded in here; it comes from the declaring type's kind, keyed by {@link #kind}.
     */
    static String fieldVisibility(String declaringType, String fieldName, String visibility) {
        return "fvis:" + declaringType + "#" + fieldName + "=" + (visibility == null ? "" : visibility);
    }

    /** The derive-side form of {@link #fieldVisibility(String, String, String)}. */
    static String fieldVisibility(Artifact field) {
        Object visibility = field.fields().get(JavaArtifactFields.VISIBILITY);
        return fieldVisibility(memberType(field), field.name(), visibility == null ? "" : String.valueOf(visibility));
    }

    private static Optional<String> declaredType(Artifact member, String fieldName) {
        Object value = member == null ? null : member.fields().get(fieldName);
        if (value == null || String.valueOf(value).isBlank()) {
            return Optional.empty();
        }
        return Optional.of(JavaCallProjectIndex.eraseGenericArguments(String.valueOf(value)));
    }

    /**
     * Feature 468 (final review r1): a type's supertype names as written. The tier-1 walk over inherited
     * member types reads them in a file other than the caller's, so an {@code extends}/{@code implements}
     * edit there must re-link the caller. Minted for every type, with or without supertypes, so adding the
     * first supertype changes the key too.
     */
    static String supertypes(Artifact type) {
        return "supers:" + JavaCallProjectIndex.eraseGenericArguments(type.qualifiedName()) + "="
                + digest(String.join("\n", JavaCallProjectIndex.supertypeNames(type)));
    }

    /**
     * Feature 468 (final review r2): a type's declared visibility. Whether a member type is inherited
     * (JLS §8.5: not when private, and package-private only inside its package) is read in the
     * supertype's file, so a visibility-only edit there must re-link the subclass's callers.
     */
    static String visibility(Artifact type) {
        Object visibility = type.fields().get(JavaArtifactFields.VISIBILITY);
        return "tvis:" + JavaCallProjectIndex.eraseGenericArguments(type.qualifiedName()) + "="
                + (visibility == null ? "" : visibility);
    }

    /**
     * Feature 468 (final review r2): a type's kind. A member of an interface or annotation type is
     * implicitly public, so whether it is inherited depends on its declaring type's kind, read in that
     * type's file; a class-to-interface edit there must re-link the inheritor's callers.
     */
    static String kind(Artifact type) {
        return "tkind:" + JavaCallProjectIndex.eraseGenericArguments(type.qualifiedName()) + "=" + type.kind();
    }

    /**
     * The {@code type:}/{@code simpleName:} probes {@code JavaCallProjectIndex.supertypeFqns} makes to
     * resolve a type's supertype names (exact FQN, else a unique simple name).
     */
    static List<String> supertypeNameProbes(Artifact type) {
        List<String> keys = new ArrayList<>();
        for (String raw : JavaCallProjectIndex.supertypeNames(type)) {
            String erased = JavaCallProjectIndex.eraseGenericArguments(JavaCallProjectIndex.normalizeType(raw));
            if (!erased.isEmpty()) {
                keys.add(type(erased));
                keys.add(simpleName(JavaCallProjectIndex.simpleName(erased)));
            }
        }
        return keys;
    }

    private static String memberType(Artifact member) {
        return JavaCallProjectIndex.containingTypeOf(member).orElseGet(() -> JavaCallProjectIndex.typeOfMember(member));
    }

    private static String digest(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is a required JDK algorithm", impossible);
        }
    }

    static String genericHeader(Artifact type) {
        var fields = type.fields();
        return "generic-header:" + type.qualifiedName() + "=" + digest(fields.get(JavaArtifactFields.SUPERCLASS)
                + "|" + fields.get(JavaArtifactFields.TYPE_PARAMETERS) + "|" + fields.containsKey("duplicateOccurrenceCount"));
    }

    static String genericField(String owner, String name, String type, boolean isStatic, boolean duplicate) {
        return "generic-field:" + owner + "#" + name + "=" + digest(type + "|" + isStatic + "|" + duplicate);
    }

    static String genericMethod(Artifact method) {
        var fields = method.fields();
        return "generic-method:" + method.id() + "=" + digest(fields.get(JavaArtifactFields.VISIBILITY)
                + "|" + fields.get(JavaArtifactFields.MODIFIERS) + "|" + fields.get(JavaArtifactFields.TYPE_PARAMETERS)
                + "|" + fields.containsKey("duplicateOccurrenceCount"));
    }

    /**
     * The keys an artifact's PRESENCE contributes cardinality to (the DERIVE side; FR-002). A type
     * contributes its {@code type:<fqn>} + {@code simpleName:<simple>} (the {@code iface:<simple>} keys were
     * retired in CG2 — see the body comment); a method contributes its exact-arity bucket + the all-arity
     * bucket (so adding/removing
     * ANY overload re-checks both the exact-arity and the all-arity callers); a constructor contributes
     * the all-arity ctor key. Feature 468 adds a type's {@code scope:} key, a method's {@code rtype:} key and a
     * field's {@code ftype:} key: declared return and field types became resolution inputs with feature
     * 210 (chains) and 277 (field receivers), and feature 468 resolves them in the declaring file's scope.
     * Feature 469 adds a field's {@code field:} presence and {@code fvis:} visibility keys.
     */
    static Set<String> keysAffectedBy(Artifact artifact) {
        Set<String> keys = new LinkedHashSet<>();
        if (artifact == null) {
            return keys;
        }
        String kind = artifact.kind();
        if (SelfTypeOverload.eligible(artifact)) keys.add(selfType(artifact.id()));
        if (JavaCallProjectIndex.isTypeKind(kind)) {
            String fqn = JavaCallProjectIndex.eraseGenericArguments(artifact.qualifiedName());
            keys.add(type(fqn));
            keys.add(simpleName(JavaCallProjectIndex.simpleName(fqn)));
            // CG2 (Feature 274, FR-003): the `iface:<simple>` keys existed ONLY to drive the Feature-064
            // single-implementor redirect's bounded-relink closure (a class becoming/ceasing to be a
            // concrete implementor flipped the redirect). With the redirect retired, interface membership
            // is no longer a call-RESOLUTION input — call targets now attach to the static (interface)
            // method regardless of implementor cardinality — so the iface key is dead on BOTH the derive
            // and the resolve sides and is removed (no orphan key; the resolve side captures it nowhere).
            // Feature 468 (FR-006): the type's file scope, read by every name resolved in its body.
            scope(artifact).ifPresent(keys::add);
            keys.addAll(staticImports(artifact));
            keys.addAll(fieldTypeShadows(artifact));
            keys.add(supertypes(artifact));
            keys.add(genericHeader(artifact));
            keys.add(visibility(artifact));
            keys.add(kind(artifact));
        } else if ("java.method".equals(kind)) {
            Optional<String> typeName = JavaCallProjectIndex.containingTypeOf(artifact);
            String type = typeName.orElseGet(() -> JavaCallProjectIndex.typeOfMember(artifact));
            String name = JavaCallProjectIndex.memberNameOf(artifact);
            keys.add(method(type, name, JavaCallProjectIndex.parameterCount(artifact)));
            keys.add(methodAllArity(type, name));
            if (artifact.fields().containsKey(JavaArtifactFields.VISIBILITY)) keys.add(genericMethod(artifact));
            if ("public".equals(artifact.fields().get(JavaArtifactFields.VISIBILITY))
                    && artifact.fields().get(JavaArtifactFields.PARAMETER_TYPES) instanceof List<?> types
                    && !types.isEmpty() && PRIMITIVES.containsAll(types)) {
                keys.add(publicSignature(type, name, types));
                if (types.size() == 1 && artifact.fields().get(JavaArtifactFields.MODIFIERS) instanceof List<?> mods
                        && mods.contains("static")) {
                    keys.add(staticSignature(type, name, types.getFirst().toString()));
                }
            }
            returnType(artifact).ifPresent(keys::add);
        } else if ("java.field".equals(kind)) {
            fieldType(artifact).ifPresent(keys::add);
            // Feature 469 (FR-005): presence and declared visibility, read by both inherited-field walks.
            keys.add(fieldPresence(artifact));
            keys.add(genericField(memberType(artifact), artifact.name(),
                    String.valueOf(artifact.fields().get(JavaArtifactFields.FIELD_TYPE)),
                    Boolean.TRUE.equals(artifact.fields().get(JavaArtifactFields.STATIC)),
                    artifact.fields().containsKey("duplicateOccurrenceCount")));
            keys.add(fieldVisibility(artifact));
        } else if ("java.enum_constant".equals(kind)) {
            // Feature 490 (research R4): an enum constant is an implicitly static field (JLS 8.9.1). A
            // static on-demand import of the enum probes field:<enum>#<name>; adding the constant must re-link it.
            String type = JavaCallProjectIndex.containingTypeOf(artifact)
                    .orElseGet(() -> JavaCallProjectIndex.typeOfMember(artifact));
            keys.add(fieldPresence(type, JavaCallProjectIndex.memberNameOf(artifact)));
        } else if ("java.constructor".equals(kind)) {
            Optional<String> typeName = JavaCallProjectIndex.containingTypeOf(artifact);
            String type = typeName.orElseGet(() -> JavaCallProjectIndex.typeOfMember(artifact));
            keys.add(ctor(type));
        }
        return keys;
    }
}
