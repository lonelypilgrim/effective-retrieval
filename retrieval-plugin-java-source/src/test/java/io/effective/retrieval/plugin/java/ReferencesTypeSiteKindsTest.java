package io.effective.retrieval.plugin.java;

import static io.effective.retrieval.plugin.java.ReferencesTypeFixtures.TARGET;
import static io.effective.retrieval.plugin.java.ReferencesTypeFixtures.lineOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T014, FR-003, research R2): one dependent per site kind and per construct mapping, each asserted
 * exactly — source, target, sites, count, confidence and the evidence line. Every link the run emits is listed,
 * so a stray site anywhere fails the test.
 *
 * <p>Feature 492: links are per type, so each construct sits in its own class ({@code K<Name>}, generated from
 * {@link #CONSTRUCTS}) and still maps to exactly one expected row, now with its member and {@code leaf}. A second
 * test puts every construct into one class, {@code Uses}, and checks that its links are exactly the fold of the
 * per-construct rows: union of kinds, summed counts, every member, evidence at the first site.
 */
class ReferencesTypeSiteKindsTest {

    private static final String IMPORTS = """
            package t;

            import java.util.List;
            import java.util.Map;
            import java.util.function.Supplier;

            """;

    /** The first member line of a generated class (the class header is line 7). */
    private static final int FIRST_MEMBER_LINE = 8;

    /** One expected link of a construct: target, sorted kinds, site count. */
    private record Expect(String target, String sites, int count) {
    }

    /** A member line, the member's artifact kind and id suffix, any helper line, and the links it must emit. */
    private record Construct(String name, String member, String kind, String suffix, String helper,
            List<Expect> expects) {
        String className() {
            return "K" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        }

        String memberId(String type) {
            return kind + ":t." + type + suffix;
        }

        String source() {
            return IMPORTS + "public class " + className() + " {\n    " + member + "\n"
                    + (helper == null ? "" : "    " + helper + "\n") + "}\n";
        }
    }

    private static Construct c(String name, String member, String kind, String suffix, Expect... expects) {
        return new Construct(name, member, kind, suffix, null, List.of(expects));
    }

    private static Expect e(String target, String sites, int count) {
        return new Expect(target, sites, count);
    }

    private static final String F = "java.field";
    private static final String M = "java.method";
    private static final String EXC = "java.class:t.TargetException";

    private static final List<Construct> CONSTRUCTS = List.of(
            c("field", "Target field;", F, "#field", e(TARGET, "[field]", 1)),
            c("array", "Target[][] array;", F, "#array", e(TARGET, "[field]", 1)),
            c("wildcard", "List<? extends Target> wildcard;", F, "#wildcard", e(TARGET, "[generic-arg]", 1)),
            c("nested", "Map<String, List<Target>> nested;", F, "#nested", e(TARGET, "[generic-arg]", 1)),
            c("parameter", "void parameter(Target p) { }", M, "#parameter(Target)", e(TARGET, "[parameter]", 1)),
            c("varargs", "void varargs(Target... ps) { }", M, "#varargs(Target...)", e(TARGET, "[parameter]", 1)),
            c("returned", "Target returned() { return null; }", M, "#returned()", e(TARGET, "[return]", 1)),
            c("thrower", "void thrower() throws TargetException { }", M, "#thrower()", e(EXC, "[throws]", 1)),
            c("local", "void local() { Target t = null; }", M, "#local()", e(TARGET, "[local]", 1)),
            // `var` writes no type name; the initializer's Target.of() is the only site.
            c("inferred", "void inferred() { var t = Target.of(); }", M, "#inferred()",
                    e(TARGET, "[static-member]", 1)),
            c("cast", "void cast(Object o) { Object c = (Target) o; }", M, "#cast(Object)", e(TARGET, "[cast]", 1)),
            c("test", "boolean test(Object o) { return o instanceof Target; }", M, "#test(Object)",
                    e(TARGET, "[instanceof]", 1)),
            // One written name, one site: the pattern binding is the instanceof type.
            c("pattern", "boolean pattern(Object o) { return o instanceof Target t && t != null; }", M,
                    "#pattern(Object)", e(TARGET, "[instanceof]", 1)),
            c("create", "Object create() { return new Target(); }", M, "#create()", e(TARGET, "[new]", 1)),
            // An anonymous class's site climbs to the enclosing member.
            c("anonymous", "Object anonymous() { return new Target() { }; }", M, "#anonymous()",
                    e(TARGET, "[new]", 1)),
            c("newArray", "Object newArray() { return new Target[3]; }", M, "#newArray()", e(TARGET, "[new]", 1)),
            c("literal", "Object literal() { return Target.class; }", M, "#literal()",
                    e(TARGET, "[class-literal]", 1)),
            c("constant", "int constant() { return Target.CONST; }", M, "#constant()",
                    e(TARGET, "[static-member]", 1)),
            c("ref", "Supplier<Target> ref() { return Target::of; }", M, "#ref()",
                    e(TARGET, "[generic-arg, static-member]", 2)),
            c("ctorRef", "Supplier<Target> ctorRef() { return Target::new; }", M, "#ctorRef()",
                    e(TARGET, "[generic-arg, new]", 2)),
            // An explicitly typed lambda parameter is a site; an implicit one (implicitLambda) is not.
            c("lambda", "void lambda() { java.util.function.Function<Target, Object> f = (Target x) -> x; }", M,
                    "#lambda()", e(TARGET, "[generic-arg, parameter]", 2)),
            c("implicitLambda", "void implicitLambda() { java.util.function.Consumer<String> f = x -> { }; }", M,
                    "#implicitLambda()"),
            c("tryWith", "void tryWith() throws Exception { try (Res r = new Res()) { } }", M, "#tryWith()",
                    e("java.class:t.Res", "[local, new]", 2)),
            c("annotated", "@Mark(n = Target.CONST) void annotated() { }", M, "#annotated()",
                    e("java.annotation:t.Mark", "[annotation]", 1), e(TARGET, "[static-member]", 1)),
            // An array return type keeps the position's kind.
            c("many", "Target[] many() { return null; }", M, "#many()", e(TARGET, "[return]", 1)),
            // count is the number of sites, not of distinct kinds.
            c("two", "void two(Target a, Target b) { }", M, "#two(Target,Target)", e(TARGET, "[parameter]", 2)),
            // A multi-catch parameter's union: each in-repo alternative is a parameter site.
            c("multi", "void multi() { try { } catch (TargetException | RuntimeException e) { } }", M, "#multi()",
                    e(EXC, "[parameter]", 1)),
            // An intersection cast: each in-repo element is a cast site.
            c("both", "Object both(Object o) { return (Target & java.io.Serializable) o; }", M, "#both(Object)",
                    e(TARGET, "[cast]", 1)),
            // Gen<Target>.Inner: the member type is the field's type, the scope's argument a generic-arg.
            c("inner", "Gen<Target>.Inner inner;", F, "#inner", e("java.class:t.Gen.Inner", "[field]", 1),
                    e(TARGET, "[generic-arg]", 1)),
            // Explicit type arguments on a call and on a method reference.
            c("empty", "Object empty() { return java.util.Collections.<Target>emptyList(); }", M, "#empty()",
                    e(TARGET, "[generic-arg]", 1)),
            new Construct("same", "Object same(Object o) { java.util.function.UnaryOperator<Object> f = "
                    + "this::<Target>id; return f; }", M, "#same(Object)", "<X> Object id(Object o) { return o; }",
                    List.of(e(TARGET, "[generic-arg]", 1))),
            // A method reference whose scope is a name chain: its type prefix is a static-member site.
            c("registry", "Object registry() { Supplier<String> s = Registry.INSTANCE::toString; return s; }", M,
                    "#registry()", e("java.class:t.Registry", "[static-member]", 1)));

    /** Every construct in one class, one member per line from {@link #FIRST_MEMBER_LINE}, helpers last. */
    private static final String USES = IMPORTS + "public class Uses {\n"
            + CONSTRUCTS.stream().map(construct -> "    " + construct.member() + "\n").collect(Collectors.joining())
            + CONSTRUCTS.stream().filter(construct -> construct.helper() != null)
                    .map(construct -> "    " + construct.helper() + "\n").collect(Collectors.joining())
            + "}\n";

    private static final String REC = """
            package t;

            public record Rec(Target t, int n) { // @rec
            }
            """;

    private static final String COLOR = """
            package t;

            public enum Color {
                RED(Target.CONST), // @red
                BLUE(0);

                Color(int value) {
                }
            }
            """;

    private static final String ANNOTATED = """
            package t;

            @Mark(Target.class) // @annotatedType
            public class AnnotatedType {
            }
            """;

    private static final String INIT = """
            package t;

            public class Init {
                static int value;

                static {
                    value = Target.CONST; // @init
                }
            }
            """;

    private static final String OUTER = """
            package t;

            public class Outer {
                public static class In {
                    Target held; // @held
                }
            }
            """;

    static ReferencesTypeFixtures.Result fixture(Path project) throws Exception {
        List<String> constructs = new ArrayList<>();
        for (Construct construct : CONSTRUCTS) {
            constructs.add("t/" + construct.className() + ".java");
            constructs.add(construct.source());
        }
        return fixture(project, constructs.toArray(String[]::new));
    }

    private static ReferencesTypeFixtures.Result fixture(Path project, String... extra) throws Exception {
        List<String> all = new ArrayList<>(List.of(SHARED));
        all.addAll(List.of(extra));
        return ReferencesTypeFixtures.on(project, all.toArray(String[]::new));
    }

    private static final String[] SHARED = {
                "t/TargetException.java", "package t;\n\npublic class TargetException extends Exception {\n}\n",
                "t/Mark.java", "package t;\n\npublic @interface Mark {\n    Class<?> value() default Object.class;\n\n"
                        + "    int n() default 0;\n}\n",
                "t/Base.java", "package t;\n\npublic class Base<X> {\n}\n",
                "t/Res.java", "package t;\n\npublic class Res implements AutoCloseable {\n    @Override\n"
                        + "    public void close() {\n    }\n}\n",
                "t/Rec.java", REC,
                "t/Color.java", COLOR,
                "t/AnnotatedType.java", ANNOTATED,
                "t/SuperArg.java", "package t;\n\npublic class SuperArg extends Base<Target> {\n}\n",
                "t/Bound.java", "package t;\n\npublic class Bound<X extends Target> {\n}\n",
                "t/Init.java", INIT,
                "t/Outer.java", OUTER,
                "t/Gen.java", "package t;\n\npublic class Gen<X> {\n    public class Inner {\n    }\n}\n",
                "t/Registry.java", "package t;\n\npublic class Registry {\n    public static final Object INSTANCE = null;\n}\n",
                "t/Holder.java", "package t;\n\npublic interface Holder<X> {\n}\n",
                "t/Pair.java", "package t;\n\npublic record Pair(int n) implements Holder<Target> {\n}\n",
                "t/Kind.java", "package t;\n\npublic enum Kind implements Holder<Target> {\n    A\n}\n",
                "t/Level.java", "package t;\n\npublic enum Level {\n    LOW\n}\n",
                "t/Graded.java", "package t;\n\npublic @interface Graded {\n    Level level();\n}\n",
                // A type variable named like an in-repo type shadows it (JLS 6.4.1): no link.
                "t/Box.java", "package t;\n\npublic class Box<Target> {\n    Target held;\n}\n"};

    private static String row(String source, String target, String sites, int count, int line, String members) {
        return source + " -> " + target + " " + sites + " n=" + count + " EXACT @" + line + " m=" + members + " leaf";
    }

    private static String row(String source, String target, String sites, int count, String file, String marker,
            String members) {
        return row(source, target, sites, count, lineOf(file, marker), members);
    }

    @Test
    void everySiteKindAndConstructMapsToExactlyOneExpectedLink(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);
        List<String> expected = new ArrayList<>();
        for (Construct construct : CONSTRUCTS) {
            String type = construct.className();
            for (Expect expect : construct.expects()) {
                expected.add(row("java.class:t." + type, expect.target(), expect.sites(), expect.count(),
                        FIRST_MEMBER_LINE, "[" + construct.memberId(type) + "]"));
            }
        }
        expected.addAll(List.of(
                row("java.record:t.Rec", TARGET, "[field]", 1, REC, "@rec", "[java.record_component:t.Rec#t]"),
                row("java.enum:t.Color", TARGET, "[static-member]", 1, COLOR, "@red",
                        "[java.enum_constant:t.Color#RED]"),
                // Header sites are the type's own: no member.
                row("java.class:t.AnnotatedType", "java.annotation:t.Mark", "[annotation]", 1, ANNOTATED,
                        "@annotatedType", "[]"),
                row("java.class:t.AnnotatedType", TARGET, "[class-literal]", 1, ANNOTATED, "@annotatedType", "[]"),
                // extends Base<Target>: the type argument is a site, Base itself is not (FR-003).
                row("java.class:t.SuperArg", TARGET, "[supertype-arg]", 1, 3, "[]"),
                row("java.class:t.Bound", TARGET, "[type-bound]", 1, 3, "[]"),
                // An initializer block has no artifact: the declaring type is the source, with no member.
                row("java.class:t.Init", TARGET, "[static-member]", 1, INIT, "@init", "[]"),
                // A nested named type is its own source, not the outer type.
                row("java.class:t.Outer.In", TARGET, "[field]", 1, OUTER, "@held", "[java.field:t.Outer.In#held]"),
                // implements Holder<Target> on a record and an enum; an annotation member's return type.
                row("java.record:t.Pair", TARGET, "[supertype-arg]", 1, 3, "[]"),
                row("java.enum:t.Kind", TARGET, "[supertype-arg]", 1, 3, "[]"),
                row("java.annotation:t.Graded", "java.enum:t.Level", "[return]", 1, 4,
                        "[java.annotation_member:t.Graded#level()]")));
        // Box<Target> declares a type variable that shadows t.Target: its field links nowhere. KImplicitLambda
        // writes no type name: no link.

        assertThat(result.lines()).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void oneTypeHoldingEveryConstructFoldsThemIntoOneLinkPerTarget(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project, "t/Uses.java", USES);

        // The expected fold, computed from the per-construct table: kinds united, counts summed, every member
        // (in artifact-id order), and the evidence at the first member line holding the target.
        Map<String, TreeSet<String>> sites = new TreeMap<>();
        Map<String, Integer> counts = new TreeMap<>();
        Map<String, TreeSet<String>> members = new TreeMap<>();
        Map<String, Integer> first = new TreeMap<>();
        for (int i = 0; i < CONSTRUCTS.size(); i++) {
            Construct construct = CONSTRUCTS.get(i);
            for (Expect expect : construct.expects()) {
                String target = expect.target();
                sites.computeIfAbsent(target, ignored -> new TreeSet<>())
                        .addAll(List.of(expect.sites().substring(1, expect.sites().length() - 1).split(", ")));
                counts.merge(target, expect.count(), Integer::sum);
                members.computeIfAbsent(target, ignored -> new TreeSet<>()).add(construct.memberId("Uses"));
                first.putIfAbsent(target, FIRST_MEMBER_LINE + i);
            }
        }
        List<String> expected = sites.keySet().stream().map(target -> row("java.class:t.Uses", target,
                sites.get(target).toString(), counts.get(target), first.get(target),
                members.get(target).toString())).toList();

        assertThat(expected).hasSize(6);
        assertThat(result.lines()).filteredOn(line -> line.startsWith("java.class:t.Uses "))
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void everyEmittedSiteKindIsInTheClosedVocabulary(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);
        assertThat(result.rows()).allSatisfy(row ->
                assertThat(JavaTypeReferenceSites.KINDS).containsAll(row.sites()));
        assertThat(JavaTypeReferenceSites.KINDS).containsExactly("annotation", "cast", "class-literal", "field",
                "generic-arg", "import-unused", "import-used", "instanceof", "local", "new", "parameter", "return",
                "static-member", "supertype-arg", "throws", "type-bound");
    }

    @Test
    void theLinkCarriesTheContractShape(@TempDir Path project) throws Exception {
        var link = fixture(project).link("java.class:t.KRef", TARGET);
        assertThat(link.id()).isEqualTo("java.class:t.KRef:references_type:" + TARGET);
        assertThat(link.type()).isEqualTo("references_type");
        assertThat(link.reason()).isEqualTo("java-source:references_type");
        assertThat(link.producer()).isEqualTo("java-source");
        assertThat(link.fields()).containsOnlyKeys("sites", "count", "importOnly", "members", "defaultWalk")
                .containsEntry("members", List.of("java.method:t.KRef#ref()")).containsEntry("defaultWalk", "leaf");
        var evidence = link.evidence().getFirst();
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/t/KRef.java");
        assertThat(evidence.lineStart()).isEqualTo(evidence.lineEnd()).isEqualTo(FIRST_MEMBER_LINE);
        assertThat(evidence.snippet()).isEqualTo("Supplier<Target> ref() { return Target::of; }");
        assertThat(evidence.precision()).isEqualTo(io.effective.retrieval.core.api.model.EvidencePrecision.EXACT_RANGE);
        // The evidence names the first site's kind: the return type's argument precedes the method reference.
        assertThat(evidence.reason()).isEqualTo("java-source:references_type:generic-arg");
    }

    private static final String PATTERNS = """
            package u;

            import t.Target;

            public class Patterns {
                int kind(Object o) {
                    return switch (o) {
                        case Target t -> 1; // @switch
                        default -> 0;
                    };
                }

                boolean nested(Object o) {
                    return o instanceof Wrap(Target t); // @record
                }
            }
            """;

    @Test
    void aSwitchTypePatternAndARecordPatternComponentAreLocalSitesFromJava21(@TempDir Path project)
            throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.onAtLevel(project, 21,
                "u/Wrap.java", "package u;\n\npublic record Wrap(Object value) {\n}\n",
                "u/Patterns.java", PATTERNS);

        // Neither pattern is an instanceof type, so each is a local site (mutant S15).
        // Feature 492: both methods fold into Patterns' link; the import counts once, so n = 2 + 1, and an
        // instanceof from either site would add the kind.
        assertThat(result.lines()).filteredOn(line -> line.contains("u.Patterns")).containsExactlyInAnyOrder(
                row("java.class:u.Patterns", TARGET, "[import-used, local]", 3, PATTERNS, "@switch",
                        "[java.method:u.Patterns#kind(Object), java.method:u.Patterns#nested(Object)]"),
                row("java.class:u.Patterns", "java.record:u.Wrap", "[instanceof]", 1, PATTERNS, "@record",
                        "[java.method:u.Patterns#nested(Object)]"));
    }
}
