package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Feature 469 (plan D2): the name → declared-type map a call's receiver is typed from, with where each
 * name came from. The layers are put in feature 277's order, inherited fields first (farthest supertype
 * first), then own fields, parameters and locals, so a later put wins.
 *
 * <p>An inherited field is declared in another file, so a lookup that the inherited layer can decide
 * records the resolution keys of what it depends on: whether each walked supertype declares the name, the
 * field's visibility and declaring kind where it does, and the walk's supertype lists. A name an own field,
 * parameter or local declares cannot be changed by another file, so its lookup records nothing (plan R3).
 */
final class JavaVisibleVariables {

    private final JavaCallProjectIndex index;
    private final Map<String, String> types = new LinkedHashMap<>();
    private final Set<String> declared = new HashSet<>();
    private final Set<String> inheritedNames = new HashSet<>();
    private final List<String> walked = new ArrayList<>();
    private final List<String> walkKeys = new ArrayList<>();
    private boolean walkKeysRecorded;
    private final Set<String> genericFields = new HashSet<>();
    private boolean unresolvedParent;

    void unresolvedParent() { unresolvedParent = true; }
    void genericField(String name) { genericFields.add(name); }
    boolean mayNeedBinding(String name) { return unresolvedParent || genericFields.contains(name); }
    boolean knownFormal(String name) { return genericFields.contains(name); }

    JavaVisibleVariables(JavaCallProjectIndex index) {
        this.index = index;
    }

    /** The seed walked {@code typeArtifact}'s supertype list; its keys are recorded on the first inherited lookup. */
    void walkedSupertypesOf(Artifact typeArtifact) {
        walkKeys.add(JavaResolutionKeys.supertypes(typeArtifact));
        walkKeys.addAll(JavaResolutionKeys.supertypeNameProbes(typeArtifact));
    }

    /** A supertype the seed walked, in walk order (nearest first). */
    void walked(String supertypeFqn) {
        walked.add(supertypeFqn);
    }

    /** Feature 476: a visible inherited field, typed or not; its name shadows a type (JLS §6.5.2). */
    void inheritedName(String name) {
        inheritedNames.add(name);
        // The nearer declaration shadows the previous type even if its own type is unresolved.
        types.remove(name);
    }

    void seedInherited(String name, String type) {
        types.put(name, type);
    }

    void putDeclared(String name, String type) {
        declared.add(name);
        types.put(name, type);
    }

    /** An untyped {@code var}: the name stays declared, so it still shadows an inherited field. */
    void removeDeclared(String name) {
        declared.add(name);
        types.remove(name);
    }

    /** The declared type of {@code name}, recording the inherited-field keys this answer depends on. */
    Optional<String> lookup(String name, Consumer<String> keySink) {
        if (!declared.contains(name)) {
            recordInheritedInputs(name, keySink);
        }
        return Optional.ofNullable(types.get(name));
    }

    /**
     * Feature 476: whether {@code name} is a variable in scope, typed or not. An untyped {@code var}, or an
     * inherited field whose type is external or ambiguous, has no type to look up, yet it still makes
     * {@code name.x} a field access (JLS §6.5.2). The lookup runs first, so an undeclared name records the
     * inherited-field keys this answer depends on.
     */
    boolean declared(String name) {
        return declared.contains(name);
    }

    boolean isVariable(String name, Consumer<String> keySink) {
        return lookup(name, keySink).isPresent() || declared.contains(name) || inheritedNames.contains(name);
    }

    private void recordInheritedInputs(String name, Consumer<String> keySink) {
        if (!walkKeysRecorded) {
            walkKeys.forEach(keySink);
            walkKeysRecorded = true;
        }
        for (String type : walked) {
            recordFieldProbe(index, type, name, keySink);
        }
    }

    /**
     * The keys of one {@code fieldsOf(type).get(name)} probe, shared by both field walks: presence, hit or
     * miss; then, for a declared field, its declared visibility and its declaring type's kind (an interface's
     * fields are implicitly public).
     */
    static void recordFieldProbe(JavaCallProjectIndex index, String type, String name, Consumer<String> keySink) {
        keySink.accept(JavaResolutionKeys.fieldPresence(type, name));
        JavaCallProjectIndex.FieldInfo info = index.fieldsOf(type).get(name);
        if (info != null) {
            keySink.accept(JavaResolutionKeys.fieldVisibility(type, name, info.visibility()));
            index.type(type).ifPresent(artifact -> keySink.accept(JavaResolutionKeys.kind(artifact)));
        }
    }
}
