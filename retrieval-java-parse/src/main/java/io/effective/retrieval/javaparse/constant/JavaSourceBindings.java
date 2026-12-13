package io.effective.retrieval.javaparse.constant;

import com.github.javaparser.Position;
import com.github.javaparser.ast.AccessSpecifier;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.Modifier.Keyword;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/** Source-only name bindings (JLS 6.5) for annotation values and constant owners. */
public final class JavaSourceBindings {
    private static final String OBJECT = "java.lang.Object";
    private static final String JAVA_LANG = "java.lang";
    private static final int LOOKUP_LIMIT = 512;
    private static final int INHERITANCE_DEPTH = 16;

    private final Map<String, List<Type>> declarations = new HashMap<>();
    private final Set<String> packages = new HashSet<>();
    private final Set<String> knownNames;
    private final Set<String> knownPackages;
    private final boolean compilableOnDemandImports;

    public JavaSourceBindings(Set<String> knownNames, Set<String> knownPackages) {
        this(knownNames, knownPackages, false);
    }

    /**
     * Feature 517: with {@code compilableOnDemandImports}, a simple name that exactly one on-demand source
     * (the implicit {@code java.lang}, a type- or static-import-on-demand) supplies definitely binds to it even
     * when another on-demand import names a library package or type the binder cannot see. In source that
     * compiles, a used name supplied by two on-demand imports is a compile-time error (JLS 6.5.5.1, 7.5.2,
     * 7.5.4), so the library cannot also supply it. Only external unknowns yield: an unknown a project file
     * could later fill keeps the miss. Shadowing (an inherited member type or field from a library supertype)
     * is no on-demand import and still refuses. The same mode also proves a JDK supertype's members from the
     * running JDK ({@link JdkMembers}): a JDK supertype that declares no member of the looked-up name is no
     * longer an unknown, while a third-party library supertype still refuses as external. The shared constant
     * table turns this on; MyBatis's own instance keeps its binding unchanged (FR-010).
     */
    public JavaSourceBindings(Set<String> knownNames, Set<String> knownPackages, boolean compilableOnDemandImports) {
        this.knownNames = knownNames;
        this.knownPackages = knownPackages;
        this.compilableOnDemandImports = compilableOnDemandImports;
    }

    public void add(CompilationUnit unit, String path) {
        String packageName = unit.getPackageDeclaration().map(declaration -> declaration.getNameAsString()).orElse("");
        List<Import> imports = unit.getImports().stream().map(declaration -> new Import(
                declaration.getNameAsString(), declaration.isStatic(), declaration.isAsterisk(),
                declaration.isModule())).toList();
        Source source = new Source(packageName, path, imports);
        packages.add(packageName);
        unit.getTypes().forEach(type -> add(type, source, null));
    }

    private void add(TypeDeclaration<?> declaration, Source source, Type enclosing) {
        Type type = new Type(declaration, source, enclosing);
        declarations.computeIfAbsent(type.name, ignored -> new ArrayList<>()).add(type);
        if (enclosing != null) {
            enclosing.members.computeIfAbsent(type.simpleName, ignored -> new ArrayList<>()).add(type);
        }
        for (var field : declaration.getFields()) {
            boolean staticFinal = type.isInterface || field.isStatic() && field.isFinal();
            AccessSpecifier access = type.isInterface ? AccessSpecifier.PUBLIC : field.getAccessSpecifier();
            for (var variable : field.getVariables()) {
                String declaredType = variable.getType().asString();
                Expression initializer = staticFinal && (declaredType.equals("boolean")
                        || declaredType.equals("String") || declaredType.equals("java.lang.String"))
                        ? variable.getInitializer().map(JavaConstantEvaluator::snapshot).orElse(null) : null;
                Field entry = new Field(type, declaredType, initializer, access, variable.getBegin().orElse(null),
                        field.isStatic() || type.isInterface);
                type.fields.computeIfAbsent(variable.getNameAsString(), ignored -> new ArrayList<>()).add(entry);
            }
        }
        declaration.getMembers().stream().filter(TypeDeclaration.class::isInstance)
                .map(member -> (TypeDeclaration<?>) member)
                .forEach(member -> add(member, source, type));
    }

    /**
     * Feature 517: the scope an annotation written on {@code owner}'s own declaration is read in (JLS 6.3: a
     * member's scope is the class body, and the annotations on a class declaration lie outside its body). A
     * nested type's declaration is read in its enclosing type; a top-level type's in its compilation unit: the
     * file's imports, its package and {@code java.lang}, with no member of {@code owner} in scope and none of
     * {@code owner}'s private members accessible. Null for a null owner.
     */
    public Type declarationScope(Type owner) {
        return owner == null ? null : owner.enclosing != null ? owner.enclosing : new Type(owner.source);
    }

    public boolean isUniqueSourceType(Type type) {
        for (Type scope = type; scope != null; scope = scope.enclosing) {
            var declarationsForName = declarations.getOrDefault(scope.name, List.of());
            if (declarationsForName.size() != 1 || declarationsForName.getFirst() != scope) {
                return false;
            }
        }
        return true;
    }

    public Type owner(String canonicalName, String path) {
        List<Type> candidates = declarations.getOrDefault(canonicalName, List.of()).stream()
                .filter(type -> type.source.path.equals(path)).toList();
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    public Candidates<NamedType> type(Type owner, String written, Set<String> methodParameters) {
        return type(owner, written, methodParameters, new Lookup());
    }

    public ResolvedType typeWithInputs(Type owner, String written, Set<String> methodParameters) {
        Lookup lookup = new Lookup();
        var candidates = type(owner, written, methodParameters, lookup);
        return new ResolvedType(candidates, List.copyOf(lookup.consultedPaths));
    }

    private Candidates<NamedType> type(Type owner, String written, Set<String> methodParameters, Lookup lookup) {
        if (methodParameters.contains(first(written))) {
            return Candidates.unknown();
        }
        return type(owner, owner, written, lookup);
    }

    public ResolvedField field(Type owner, String written, Set<String> methodParameters) {
        Lookup lookup = new Lookup();
        Field field = field(owner, written, methodParameters, lookup).one();
        return field == null ? null : new ResolvedField(field, Set.copyOf(lookup.consultedPaths));
    }

    /**
     * Feature 517: the same lookup as {@link #field}, but it keeps the consulted paths on a miss too and
     * says why nothing was bound. Never changes what {@link #field} binds.
     */
    public FieldLookup lookupField(Type owner, String written, Set<String> methodParameters) {
        Lookup lookup = new Lookup();
        Candidates<Field> candidates = field(owner, written, methodParameters, lookup);
        Field field = candidates.one();
        Miss miss = field != null ? null : lookup.remaining < 0 ? Miss.LIMIT
                : candidates.values.size() > 1 ? Miss.AMBIGUOUS : candidates.cause();
        return new FieldLookup(field, miss, Set.copyOf(lookup.consultedPaths),
                miss == Miss.EXTERNAL && lookup.onDemand);
    }

    /** Resolves a declared type like {@link #typeWithInputs}, for the fold's consulted-path roster. */
    public ResolvedType typeWithInputs(Type owner, String written) {
        return typeWithInputs(owner, written, Set.of());
    }

    private Candidates<Field> field(Type owner, String written, Set<String> methodParameters, Lookup lookup) {
        int dot = written.lastIndexOf('.');
        if (dot < 0) {
            return simpleField(owner, written, lookup);
        }
        String qualifier = written.substring(0, dot);
        // Java first classifies a value named like the qualifier as an expression.
        if (methodParameters.contains(first(qualifier))) {
            return Candidates.unknown();
        }
        Candidates<Field> shadow = simpleField(owner, first(qualifier), lookup);
        if (shadow.encountered()) {
            // Only a field a library supertype might declare keeps the miss external.
            return Candidates.unknown(shadow.values.isEmpty() ? shadow.cause() : Miss.UNBOUND);
        }
        Candidates<NamedType> targets = type(owner, owner, qualifier, lookup);
        NamedType target = targets.one();
        if (target == null) {
            return Candidates.unknown(targets.values.size() > 1 ? Miss.AMBIGUOUS : targets.cause());
        }
        if (target.declaration == null) {
            return Candidates.unknown(Miss.EXTERNAL);
        }
        return staticFields(target.declaration, written.substring(dot + 1), owner, lookup);
    }

    public boolean hasPotentialField(Type owner, String name) {
        return simpleField(owner, name, new Lookup()).encountered();
    }

    private Candidates<Field> simpleField(Type owner, String simple, Lookup lookup) {
        for (Type scope = owner; scope != null; scope = scope.enclosing) {
            Candidates<Field> members = members(scope, lookup, type -> type.fields.getOrDefault(simple, List.of()),
                    simple, true, 0);
            if (members.encountered()) {
                return members.require(field -> field.isStatic, Miss.NOT_STATIC)
                        .require(field -> accessible(field.access, field.owner, owner));
            }
        }
        Candidates<Field> explicit = new Candidates<>();
        for (Import imported : owner.source.imports) {
            if (!lookup.step()) {
                return Candidates.unknown();
            }
            if (imported.isStatic && !imported.wildcard && last(imported.name).equals(simple)) {
                explicit.addAll(importedFields(prefix(imported.name), simple, owner, lookup));
            }
        }
        if (explicit.encountered()) {
            return explicit;
        }
        Candidates<Field> wildcard = new Candidates<>();
        for (Import imported : owner.source.imports) {
            if (!lookup.step()) {
                return Candidates.unknown();
            }
            if (imported.isStatic && imported.wildcard) {
                wildcard.addAll(importedFields(imported.name, simple, owner, lookup));
            }
        }
        return compilableOnDemandImports ? wildcard.uniqueAmongOnDemand() : wildcard;
    }

    private Candidates<Field> importedFields(String canonicalOwner, String simple, Type owner, Lookup lookup) {
        NamedType target = canonical(canonicalOwner, owner, false).one();
        if (target != null && target.declaration == null) {
            return Candidates.unknown(Miss.EXTERNAL);
        }
        if (target == null && !declarations.containsKey(canonicalOwner) && !packages.contains(prefix(canonicalOwner))) {
            // A static import of a type no project file declares, from a package no project file uses.
            return Candidates.unknown(Miss.EXTERNAL);
        }
        return target == null ? Candidates.unknown() : staticFields(target.declaration, simple, owner, lookup);
    }

    private Candidates<Field> staticFields(Type target, String simple, Type owner, Lookup lookup) {
        return members(target, lookup, type -> type.fields.getOrDefault(simple, List.of()), simple, true, 0)
                .require(field -> field.isStatic, Miss.NOT_STATIC)
                .require(field -> accessible(field.access, field.owner, owner));
    }

    private Candidates<NamedType> type(Type site, Type lexical, String written, Lookup lookup) {
        if (!lookup.step()) {
            return Candidates.unknown();
        }
        int dot = written.indexOf('.');
        if (dot < 0) {
            return simpleType(site, lexical, written, lookup);
        }
        Candidates<NamedType> candidates = simpleType(site, lexical, written.substring(0, dot), lookup);
        if (!candidates.encountered()) {
            // No type in scope is named like the first segment, so the name is package-qualified (JLS 6.5.2).
            // In the shared table's mode a top-level platform class of that canonical name exists, as in
            // `implements java.io.Serializable` written without an import (feature 517); any further segment
            // below it stays unknown here.
            return compilableOnDemandImports && !declarations.containsKey(written) && platformClass(written)
                    ? Candidates.of(new NamedType(written, null)) : canonical(written, site, false);
        }
        NamedType root = candidates.one();
        if (root == null) {
            return Candidates.unknown();
        }
        for (String segment : written.substring(dot + 1).split("\\.")) {
            candidates = root.declaration == null
                    ? canonical(root.name + "." + segment, site, false)
                    : memberTypes(root.declaration, segment, site, lookup, false);
            root = candidates.one();
            if (root == null) {
                return Candidates.unknown();
            }
        }
        return candidates;
    }

    private Candidates<NamedType> simpleType(Type site, Type lexical, String simple, Lookup lookup) {
        for (Type scope = lexical; scope != null; scope = scope.enclosing) {
            if (scope.simpleName.equals(simple)) {
                return Candidates.of(new NamedType(scope.name, scope));
            }
            if (scope.typeParameters.contains(simple)) {
                return Candidates.unknown();
            }
            Candidates<NamedType> members = memberTypes(scope, simple, site, lookup, false);
            if (members.encountered()) {
                return members;
            }
        }
        Candidates<NamedType> explicit = new Candidates<>();
        for (Import imported : site.source.imports) {
            if (!lookup.step()) {
                return Candidates.unknown();
            }
            if (!imported.wildcard && !imported.module && last(imported.name).equals(simple)) {
                if (imported.isStatic) {
                    explicit.addAll(importedTypes(prefix(imported.name), simple, site, lookup, true));
                } else {
                    explicit.addAll(canonical(imported.name, site, true));
                }
            }
        }
        String localName = qualified(site.source.packageName, simple);
        Candidates<NamedType> localPackage = canonical(localName, site, false);
        if (explicit.encountered()) {
            NamedType imported = explicit.one();
            if (imported != null && !imported.name.equals(localName)
                    && declarations.getOrDefault(localName, List.of()).stream()
                            .anyMatch(type -> type.source == site.source)) {
                return Candidates.unknown();
            }
            return explicit;
        }
        if (localPackage.encountered()) {
            return localPackage;
        }
        // Only on-demand imports are left, and they never shadow (JLS 6.4.1): a top-level type a project file
        // later declares in the site's package would win, so an external answer from here is not final.
        lookup.onDemand = true;
        Candidates<NamedType> wildcard = canonical(JAVA_LANG + "." + simple, site, false);
        boolean moduleImport = false;
        for (Import imported : site.source.imports) {
            if (!lookup.step()) {
                return Candidates.unknown();
            }
            moduleImport |= imported.module;
            if (imported.wildcard) {
                wildcard.addAll(importedTypes(imported.name, simple, site, lookup, imported.isStatic));
            }
        }
        if (compilableOnDemandImports) {
            wildcard = wildcard.uniqueAmongOnDemand();
        }
        return !wildcard.encountered() && moduleImport ? Candidates.unknown() : wildcard;
    }

    private Candidates<NamedType> importedTypes(String scope, String simple, Type site, Lookup lookup,
            boolean staticOnly) {
        Candidates<NamedType> target = canonical(scope, site, false);
        if (target.encountered()) {
            NamedType selected = target.one();
            if (selected == null) {
                return Candidates.unknown();
            }
            if (selected.declaration != null) {
                return memberTypes(selected.declaration, simple, site, lookup, staticOnly);
            }
            return canonical(scope + "." + simple, site, false);
        }
        if (!staticOnly && (packages.contains(scope) || knownPackages.contains(scope) || scope.equals(JAVA_LANG))) {
            return canonical(scope + "." + simple, site, false);
        }
        // Feature 517: an on-demand import of a package (or type) no project file declares names library
        // members only; the miss is external, never a name a project file could later supply.
        return Candidates.unknown(declarations.containsKey(scope) || packages.contains(scope)
                ? Miss.UNBOUND : Miss.EXTERNAL);
    }

    private Candidates<NamedType> memberTypes(Type target, String simple, Type site, Lookup lookup, boolean staticOnly) {
        return members(target, lookup, type -> type.members.getOrDefault(simple, List.of()), simple, false, 0)
                .require(type -> accessible(type, site) && (!staticOnly || type.isStatic))
                .map(type -> new NamedType(type.name, type));
    }

    /**
     * The {@code simple}-named members ({@code field}s or member types) {@code type} declares or inherits. A
     * supertype outside the project leaves the lookup unresolved (external), unless it is {@code Object} or, in
     * the shared table's mode, a JDK type the running JDK proves declares no member of that name.
     */
    private <T> Candidates<T> members(Type type, Lookup lookup, Function<Type, List<T>> direct, String simple,
            boolean field, int depth) {
        if (depth > INHERITANCE_DEPTH || !lookup.step()) {
            return Candidates.unknown();
        }
        // An empty member lookup is also a binding input. A later declaration on an
        // intermediate supertype can shadow the field that currently supplies the value.
        lookup.consultedPaths.add(type.sourcePath());
        List<T> declarationsHere = direct.apply(type);
        if (!declarationsHere.isEmpty()) {
            return Candidates.ofAll(declarationsHere);
        }
        Candidates<T> inherited = new Candidates<>();
        for (String parent : type.parents) {
            NamedType bound = type(type, type.enclosing, parent, lookup).one();
            if (bound == null || bound.declaration == null) {
                boolean provablyAbsent = bound != null && (bound.name.equals(OBJECT)
                        || compilableOnDemandImports && JdkMembers.lacks(bound.name, simple, field));
                if (!provablyAbsent) {
                    inherited.unresolved = true;
                    inherited.causes.add(bound == null ? Miss.UNBOUND : Miss.EXTERNAL);
                }
            } else {
                inherited.addAll(members(bound.declaration, lookup, direct, simple, field, depth + 1));
            }
        }
        return inherited;
    }

    private Candidates<NamedType> canonical(String name, Type site, boolean explicit) {
        List<Type> candidates = declarations.get(name);
        if (candidates != null) {
            return Candidates.ofAll(candidates).require(candidate -> accessible(candidate, site))
                    .map(candidate -> new NamedType(name, candidate));
        }
        if (explicit || knownNames.contains(name) || name.startsWith(JAVA_LANG + ".") && platformClass(name)) {
            return Candidates.of(new NamedType(name, null));
        }
        return new Candidates<>();
    }

    private static boolean platformClass(String canonicalName) {
        return ClassLoader.getPlatformClassLoader().getResource(canonicalName.replace('.', '/') + ".class") != null;
    }

    private static boolean accessible(Type target, Type site) {
        for (Type cursor = target; cursor != null; cursor = cursor.enclosing) {
            if (!accessible(cursor.access, cursor, site)) {
                return false;
            }
        }
        return true;
    }

    private static boolean accessible(AccessSpecifier access, Type target, Type site) {
        return switch (access) {
            case PUBLIC -> true;
            case PRIVATE -> target.topLevel().equals(site.topLevel());
            case PROTECTED, NONE -> target.source.packageName.equals(site.source.packageName);
        };
    }

    public static String first(String name) {
        int dot = name.indexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    public static String last(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private static String prefix(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(0, dot);
    }

    public static String qualified(String scope, String name) {
        return scope.isEmpty() ? name : scope + "." + name;
    }

    private record Source(String packageName, String path, List<Import> imports) {}
    private record Import(String name, boolean isStatic, boolean wildcard, boolean module) {}
    public record NamedType(String name, Type declaration) {}
    public record ResolvedType(Candidates<NamedType> candidates, List<String> consultedPaths) {}
    public record Field(Type owner, String declaredType, Expression initializer, AccessSpecifier access,
            Position begin, boolean isStatic) {}
    public record ResolvedField(Field declaration, Set<String> consultedPaths) {}

    /** Feature 517: a field lookup that also reports its consulted paths and, on a miss, the cause. */
    /**
     * A field lookup's answer. {@code onDemandExternal}: the miss is external only because an on-demand import
     * might supply the name, so a project file that gains a top-level type of that name changes it.
     */
    public record FieldLookup(Field field, Miss miss, Set<String> consultedPaths, boolean onDemandExternal) {}

    /** Why a name lookup bound nothing. */
    public enum Miss {
        /** Nothing in scope declares the name, or a step on the way was not bound. */
        UNBOUND,
        /** Bound only through a type outside the project source tree. */
        EXTERNAL,
        /** Two or more declarations compete; the binder never picks one. */
        AMBIGUOUS,
        /** The name is an instance field: never a constant variable in a static context. */
        NOT_STATIC,
        /** The lookup step budget ran out. */
        LIMIT
    }

    public static final class Type {
        public final String name;
        public final String binaryName;
        public final boolean annotation;
        private final Source source;
        private final Type enclosing;
        private final String simpleName;
        private final boolean isInterface;
        private final boolean isStatic;
        private final AccessSpecifier access;
        private final List<String> parents;
        private final Set<String> typeParameters;
        private final Map<String, List<Type>> members = new HashMap<>();
        private final Map<String, List<Field>> fields = new HashMap<>();

        private Type(TypeDeclaration<?> declaration, Source source, Type enclosing) {
            this.source = source;
            this.enclosing = enclosing;
            simpleName = declaration.getNameAsString();
            name = qualified(enclosing == null ? source.packageName : enclosing.name, simpleName);
            binaryName = enclosing == null ? name : enclosing.binaryName + "$" + simpleName;
            annotation = declaration.isAnnotationDeclaration();
            isInterface = annotation || declaration instanceof ClassOrInterfaceDeclaration classOrInterface
                    && classOrInterface.isInterface();
            isStatic = declaration.hasModifier(Keyword.STATIC) || isInterface || declaration.isEnumDeclaration()
                    || declaration.isRecordDeclaration() || enclosing != null && enclosing.isInterface;
            access = enclosing != null && enclosing.isInterface ? AccessSpecifier.PUBLIC : declaration.getAccessSpecifier();
            List<String> inherited = new ArrayList<>();
            if (declaration instanceof ClassOrInterfaceDeclaration classOrInterface) {
                classOrInterface.getExtendedTypes().forEach(type -> inherited.add(type.getNameWithScope()));
                classOrInterface.getImplementedTypes().forEach(type -> inherited.add(type.getNameWithScope()));
            } else if (declaration.isEnumDeclaration()) {
                declaration.asEnumDeclaration().getImplementedTypes().forEach(type -> inherited.add(type.getNameWithScope()));
            } else if (declaration.isRecordDeclaration()) {
                declaration.asRecordDeclaration().getImplementedTypes().forEach(type -> inherited.add(type.getNameWithScope()));
            }
            parents = List.copyOf(inherited);
            typeParameters = declaration instanceof NodeWithTypeParameters<?> withParameters
                    ? withParameters.getTypeParameters().stream().map(parameter -> parameter.getNameAsString())
                            .collect(java.util.stream.Collectors.toUnmodifiableSet()) : Set.of();
        }

        /** A compilation unit's scope: no name, members, fields or supertypes; it is its own top level. */
        private Type(Source source) {
            this.source = source;
            enclosing = null;
            simpleName = "";
            name = "<compilation unit " + source.path + ">";
            binaryName = name;
            annotation = false;
            isInterface = false;
            isStatic = true;
            access = AccessSpecifier.PUBLIC;
            parents = List.of();
            typeParameters = Set.of();
        }

        private Type topLevel() {
            return enclosing == null ? this : enclosing.topLevel();
        }

        public String sourcePath() {
            return source.path;
        }

        public boolean isPublic() {
            return access == AccessSpecifier.PUBLIC;
        }

        public TypeDeclaration<?> sourceDeclaration(CompilationUnit unit) {
            Stream<? extends Node> scope = enclosing == null ? unit.getTypes().stream()
                    : Stream.ofNullable(enclosing.sourceDeclaration(unit)).flatMap(type -> type.getMembers().stream());
            var matching = scope.filter(TypeDeclaration.class::isInstance)
                    .map(node -> (TypeDeclaration<?>) node)
                    .filter(type -> simpleName.equals(type.getNameAsString())).limit(2).toList();
            return matching.size() == 1 ? matching.getFirst() : null;
        }
    }

    public static final class Candidates<T> {
        private final Set<T> values = new LinkedHashSet<>();
        private boolean unresolved;
        private final java.util.EnumSet<Miss> causes = java.util.EnumSet.noneOf(Miss.class);

        static <T> Candidates<T> unknown() {
            return unknown(Miss.UNBOUND);
        }

        static <T> Candidates<T> unknown(Miss cause) {
            Candidates<T> result = new Candidates<>();
            result.unresolved = true;
            result.causes.add(cause);
            return result;
        }

        /**
         * The most conservative cause recorded: any unbound or ambiguous step makes the whole miss
         * unbound (a project edit could supply it); otherwise external, then an instance field.
         */
        public Miss cause() {
            if (causes.isEmpty() || causes.contains(Miss.UNBOUND)) {
                return Miss.UNBOUND;
            }
            if (causes.contains(Miss.AMBIGUOUS)) {
                return Miss.AMBIGUOUS;
            }
            return causes.contains(Miss.EXTERNAL) ? Miss.EXTERNAL : Miss.NOT_STATIC;
        }

        /**
         * The single definite candidate when every other on-demand contribution was an external unknown
         * (see the {@code compilableOnDemandImports} constructor); otherwise this.
         */
        Candidates<T> uniqueAmongOnDemand() {
            return unresolved && values.size() == 1 && causes.equals(java.util.EnumSet.of(Miss.EXTERNAL))
                    ? ofAll(List.copyOf(values)) : this;
        }

        static <T> Candidates<T> of(T value) {
            return ofAll(List.of(value));
        }

        static <T> Candidates<T> ofAll(List<T> values) {
            Candidates<T> result = new Candidates<>();
            result.values.addAll(values);
            return result;
        }

        void addAll(Candidates<T> other) {
            values.addAll(other.values);
            unresolved |= other.unresolved;
            causes.addAll(other.causes);
        }

        Candidates<T> require(java.util.function.Predicate<T> allowed) {
            return require(allowed, Miss.UNBOUND);
        }

        Candidates<T> require(java.util.function.Predicate<T> allowed, Miss cause) {
            if (values.removeIf(allowed.negate())) {
                unresolved = true;
                causes.add(cause);
            }
            return this;
        }

        <U> Candidates<U> map(Function<T, U> convert) {
            Candidates<U> result = new Candidates<>();
            values.forEach(value -> result.values.add(convert.apply(value)));
            result.unresolved = unresolved;
            result.causes.addAll(causes);
            return result;
        }

        public T one() {
            return !unresolved && values.size() == 1 ? values.iterator().next() : null;
        }

        public boolean encountered() {
            return unresolved || !values.isEmpty();
        }
    }

    private static final class Lookup {
        private int remaining = LOOKUP_LIMIT;
        private final Set<String> consultedPaths = new LinkedHashSet<>();
        private boolean onDemand;

        boolean step() {
            return remaining-- > 0;
        }
    }
}
