package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.BuilderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static io.effective.retrieval.plugin.mybatis.MyBatisProviderRefusalTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Feature 460 (ROADMAP #343): CharSequence returns, an unused ProviderContext and the default provideSql. */
class MyBatisProviderSignatureTest {
    private static final String CONTEXT = "org.apache.ibatis.builder.annotation.ProviderContext";

    @Test
    void aCharSequenceReturnOfAProvenStringIsProvenLikeAStringReturn(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Sequences.class, method = "literal") int literal();
                @SelectProvider(type = Sequences.class, method = "constant") int constant();
                @SelectProvider(type = Sequences.class, method = "string") int string();
                """);
        fixture.java("p.Sequences", """
                package p;
                public class Sequences {
                    static final String TABLE = "sequence_constant";
                    public static CharSequence literal() { return "SELECT * FROM sequence_literal"; }
                    public static java.lang.CharSequence constant() { return "SELECT * FROM " + TABLE; }
                    public static String string() { return "SELECT * FROM " + TABLE; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("literal", null)).isEqualTo("SELECT * FROM sequence_literal");
            assertThat(oracle.sql("constant", null)).isEqualTo("SELECT * FROM sequence_constant");
            assertThat(oracle.sql("string", null)).isEqualTo("SELECT * FROM sequence_constant");
        }

        Run run = fixture.index();
        String literal = proven(run, "literal", 6, "p.Sequences", "literal", "SELECT * FROM sequence_literal",
                "sequence_literal");
        assertCommon(link(run, literal, "reads", table("SEQUENCE_LITERAL")), Origin.line("p.Sequences", 4),
                source(MAPPER));
        String constant = proven(run, "constant", 7, "p.Sequences", "constant", "SELECT * FROM sequence_constant",
                "sequence_constant");
        String string = proven(run, "string", 8, "p.Sequences", "string", "SELECT * FROM sequence_constant",
                "sequence_constant");
        // The CharSequence return is witnessed exactly as the String twin with the same body.
        Link fromSequence = link(run, constant, "reads", table("SEQUENCE_CONSTANT"));
        Link fromString = link(run, string, "reads", table("SEQUENCE_CONSTANT"));
        assertThat(fromSequence.evidence()).isEqualTo(fromString.evidence());
        assertThat(fromSequence.fields()).isEqualTo(fromString.fields());
        assertThat(fromSequence.evidence()).isNotEmpty();
        assertThat(run.links()).hasSize(4);
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void aDefaultedBodyThatFailsToDecodeKeepsThePreviousMetadata(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Markup.class) int markup();
                @SelectProvider(type = BadScript.class) int badScript();
                @SelectProvider(type = Script.class) int script();
                """);
        fixture.java("p.Markup", """
                package p;
                public class Markup {
                    public static String provideSql() { return "<ignored>SELECT * FROM raw_markup</ignored>"; }
                }
                """);
        fixture.java("p.BadScript", """
                package p;
                public class BadScript {
                    public static String provideSql() { return "<script>SELECT * FROM malformed_xml"; }
                }
                """);
        fixture.java("p.Script", """
                package p;
                public class Script {
                    public static String provideSql() { return "<script>SELECT * FROM script_default</script>"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("markup", null)).isEqualTo("<ignored>SELECT * FROM raw_markup</ignored>");
            assertThatThrownBy(() -> oracle.sql("badScript", null)).isInstanceOf(BuilderException.class);
            assertThat(oracle.sql("script", null)).isEqualTo("SELECT * FROM script_default");
        }

        Run run = fixture.index();
        for (var failed : List.of(new Refusal("markup", 6, "p.Markup", null, "provider_sql_unresolved", ""),
                new Refusal("badScript", 7, "p.BadScript", null, "unsafe_annotation_script",
                        "<script>SELECT * FROM malformed_xml"))) {
            var artifact = run.artifact(failed.id());
            assertStatement(artifact, failed.sql(), "select", Origin.line(MAPPER, failed.line()));
            assertCoverage(artifact, "INCOMPLETE", failed.reason());
            assertThat(detail(artifact).get("providerType")).isEqualTo(failed.provider());
            assertThat(detail(artifact).keySet().stream().map(String::valueOf))
                    .doesNotContain("providerMethod", "providerMethodDefaulted");
            assertThat(run.linksFrom(failed.id())).isEmpty();
        }
        String script = statement(MAPPER, "script");
        var artifact = run.artifact(script);
        assertThat(artifact.fields()).containsEntry("tables", List.of("script_default"));
        assertCoverage(artifact, "COMPLETE");
        assertThat(detail(artifact).get("providerMethod")).isEqualTo("provideSql");
        assertThat(detail(artifact).get("providerMethodDefaulted")).isEqualTo(true);
        link(run, script, "reads", table("SCRIPT_DEFAULT"));
    }

    @Test
    void anInterfaceOverloadAndAnArrayContextAreRefused(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Overloaded.class) int overloaded();
                @SelectProvider(type = Arrays.class, method = "build") int array();
                """);
        fixture.java("p.Overloaded", """
                package p;
                public interface Overloaded {
                    static String provideSql() { return "SELECT * FROM static_overload"; }
                    default String provideSql(int id) { return "SELECT * FROM default_overload"; }
                }
                """);
        fixture.java("p.Arrays", """
                package p;
                import org.apache.ibatis.builder.annotation.ProviderContext;
                public class Arrays {
                    public static String build(ProviderContext context[]) { return "SELECT * FROM array_context"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            assertThatThrownBy(oracle::register).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("overload");
        }

        Run run = fixture.index();
        assertUndefaulted(run, List.of(refusal("overloaded", 6, "p.Overloaded", null)));
        var array = run.artifact(statement(MAPPER, "array"));
        assertCoverage(array, "INCOMPLETE", "provider_sql_unresolved");
        assertThat(detail(array).get("providerMethod")).isEqualTo("build");
        assertThat(run.linksFrom(statement(MAPPER, "array"))).isEmpty();
    }

    @Test
    void aWrittenContextNameWhoseRootIsASourceTypeIsRefused(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Rooted.class, method = "build") int rooted();
                """);
        fixture.java("p.Rooted", """
                package p;
                public class Rooted {
                    public static String build(%s context) { return "SELECT * FROM rooted_context"; }
                }
                """.formatted(CONTEXT));
        // A same-package type named like the first segment makes javac read the name as its member.
        fixture.java("p.org", "package p; public class org {}");

        fixture.compile().rejected(new CompileError("compiler.err.cant.resolve.location", source("p.Rooted"), 3));

        assertRefusals(fixture.index(), refusal("rooted", 6, "p.Rooted", "build"));
    }

    @Test
    void aStringBuilderReturnStaysOpaqueEvenThoughMyBatisRendersIt(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Builders.class, method = "builder") int builder();
                """);
        fixture.java("p.Builders", """
                package p;
                public class Builders {
                    public static StringBuilder builder() { return new StringBuilder("SELECT * FROM builder_return"); }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("builder", null)).isEqualTo("SELECT * FROM builder_return");
        }

        assertRefusals(fixture.index(), refusal("builder", 6, "p.Builders", "builder"));
    }

    @Test
    void anInsertProviderDefaultsAndTakesTheContextLikeASelectProvider(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(MAPPER, """
                package p;
                import org.apache.ibatis.annotations.InsertProvider;
                public interface Mapper {
                    @InsertProvider(type = Writes.class) int add(int id);
                }
                """);
        fixture.java("p.Writes", """
                package p;
                import org.apache.ibatis.builder.annotation.ProviderContext;
                public class Writes {
                    public static String provideSql(ProviderContext context) { return "INSERT INTO archived (id) VALUES (1)"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("add", 4)).isEqualTo("INSERT INTO archived (id) VALUES (1)");
        }

        Run run = fixture.index();
        String add = statement(MAPPER, "add");
        var artifact = run.artifact(add);
        assertStatement(artifact, "INSERT INTO archived (id) VALUES (1)", "insert", Origin.line(MAPPER, 4), "archived");
        assertCoverage(artifact, "COMPLETE");
        assertThat(detail(artifact).get("providerMethod")).isEqualTo("provideSql");
        assertThat(detail(artifact).get("providerMethodDefaulted")).isEqualTo(true);
        assertCommon(link(run, add, "writes", table("ARCHIVED")), Origin.line("p.Writes", 4), source(MAPPER));
        assertThat(run.links()).hasSize(1);
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void anObjectReturnIsNotAProviderMethodForMyBatis(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Returns.class, method = "object") int object();
                """);
        fixture.java("p.Returns", """
                package p;
                public class Returns {
                    public static Object object() { return "SELECT * FROM object_return"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            assertThatThrownBy(oracle::register).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("Method 'object' not found in SqlProvider 'p.Returns'");
        }

        assertRefusals(fixture.index(), refusal("object", 6, "p.Returns", "object"));
    }

    @Test
    void aSourceDeclaredCharSequenceCannotSupplyTheReturnType(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Sequences.class, method = "literal") int literal();
                """);
        fixture.java("p.Sequences", """
                package p;
                public class Sequences {
                    public static CharSequence literal() { return "SELECT * FROM sequence_literal"; }
                }
                """);
        String literal = statement(MAPPER, "literal");
        assertThat(fixture.index().artifact(literal).fields()).containsEntry("tables", List.of("sequence_literal"));

        // The source parser can see this declaration even though javac reserves java.lang to java.base.
        fixture.java("java.lang.CharSequence", "package java.lang; public interface CharSequence {}");
        assertRefusals(fixture.index(), refusal("literal", 6, "p.Sequences", "literal"));
    }

    @Test
    void aSoleProviderContextTheBodyNeverReadsIsProven(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Contexts.class, method = "imported") int imported();
                @SelectProvider(type = Contexts.class, method = "qualified") int qualified(int id);
                @SelectProvider(type = Contexts.class, method = "annotated")
                int annotated(@org.apache.ibatis.annotations.Param("a") int a,
                        @org.apache.ibatis.annotations.Param("b") int b);
                @SelectProvider(type = Contexts.class, method = "field") int field();
                """);
        fixture.java("p.Contexts", """
                package p;
                import org.apache.ibatis.annotations.Param;
                import org.apache.ibatis.builder.annotation.ProviderContext;
                public class Contexts {
                    public static String imported(ProviderContext context) { return "SELECT * FROM context_imported"; }
                    public static String qualified(final %s c) { return "SELECT * FROM context_qualified"; }
                    public static CharSequence annotated(@Param("ctx") ProviderContext ctx) {
                        return "SELECT * FROM context_annotated";
                    }
                    public static final String context = "SELECT * FROM context_field";
                    public static String field(ProviderContext context) { return Contexts.context; }
                }
                """.formatted(CONTEXT));

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("imported", null)).isEqualTo("SELECT * FROM context_imported");
            assertThat(oracle.sql("qualified", 4)).isEqualTo("SELECT * FROM context_qualified");
            assertThat(oracle.sql("annotated", new java.util.HashMap<>(Map.of("a", 1, "b", 2))))
                    .isEqualTo("SELECT * FROM context_annotated");
            assertThat(oracle.sql("field", null)).isEqualTo("SELECT * FROM context_field");
        }

        Run run = fixture.index();
        String imported = proven(run, "imported", 6, "p.Contexts", "imported", "SELECT * FROM context_imported",
                "context_imported");
        String qualified = proven(run, "qualified", 7, "p.Contexts", "qualified", "SELECT * FROM context_qualified",
                "context_qualified");
        String annotated = proven(run, "annotated", 8, 10, "p.Contexts", "annotated", false,
                "SELECT * FROM context_annotated", "context_annotated");
        assertCommon(link(run, imported, "reads", table("CONTEXT_IMPORTED")), Origin.line("p.Contexts", 5),
                source(MAPPER));
        assertCommon(link(run, qualified, "reads", table("CONTEXT_QUALIFIED")), Origin.line("p.Contexts", 6),
                source(MAPPER));
        assertCommon(link(run, annotated, "reads", table("CONTEXT_ANNOTATED")), Origin.line("p.Contexts", 8),
                source(MAPPER));
        // A qualified field access is not the parameter, even when the names match.
        String field = proven(run, "field", 11, "p.Contexts", "field", "SELECT * FROM context_field",
                "context_field");
        assertCommon(link(run, field, "reads", table("CONTEXT_FIELD")), Origin.line("p.Contexts", 10),
                source(MAPPER));
        assertThat(run.links()).hasSize(5);
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void aProviderContextTheBodyReadsOrAnyOtherParameterListIsRefused(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Used.class, method = "shadowed") int shadowed();
                @SelectProvider(type = Used.class, method = "called") int called();
                @SelectProvider(type = Used.class, method = "extra") int extra(String value);
                @SelectProvider(type = Used.class, method = "varargs") int varargs();
                @SelectProvider(type = Used.class, method = "local") int local();
                @SelectProvider(type = Spoof.class, method = "build") int spoof();
                """);
        fixture.java("p.Used", """
                package p;
                import org.apache.ibatis.builder.annotation.ProviderContext;
                public class Used {
                    static final String context = "shadowed_field";
                    public static String shadowed(ProviderContext context) { return "SELECT * FROM " + context; }
                    public static String called(ProviderContext context) {
                        return "SELECT * FROM " + context.getDatabaseId();
                    }
                    public static String extra(ProviderContext context, String value) {
                        return "SELECT * FROM extra_parameter";
                    }
                    public static String varargs(ProviderContext... context) { return "SELECT * FROM varargs_context"; }
                    public static String local(Local context) { return "SELECT * FROM local_context"; }
                    public static class Local {}
                }
                """);
        fixture.java("p.ProviderContext", "package p; public class ProviderContext {}");
        fixture.java("p.Spoof", """
                package p;
                public class Spoof {
                    public static String build(ProviderContext context) { return "SELECT * FROM spoofed_context"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("shadowed", null)).startsWith("SELECT * FROM " + CONTEXT + "@");
            assertThat(oracle.sql("called", null)).isEqualTo("SELECT * FROM null");
            assertThat(oracle.sql("extra", "any")).isEqualTo("SELECT * FROM extra_parameter");
            assertThat(oracle.sql("varargs", null)).isEqualTo("SELECT * FROM varargs_context");
            assertThat(oracle.sql("local", null)).isEqualTo("SELECT * FROM local_context");
            assertThat(oracle.sql("spoof", null)).isEqualTo("SELECT * FROM spoofed_context");
        }

        assertRefusals(fixture.index(),
                refusal("shadowed", 6, "p.Used", "shadowed"),
                refusal("called", 7, "p.Used", "called"),
                refusal("extra", 8, "p.Used", "extra"),
                refusal("varargs", 9, "p.Used", "varargs"),
                refusal("local", 10, "p.Used", "local"),
                refusal("spoof", 11, "p.Spoof", "build"));
    }

    @Test
    void aSourceDeclaredProviderContextCannotSupplyTheParameterType(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Qualified.class, method = "build") int qualified();
                """);
        fixture.java("p.Qualified", """
                package p;
                public class Qualified {
                    public static String build(%s context) { return "SELECT * FROM qualified_context"; }
                }
                """.formatted(CONTEXT));
        String qualified = statement(MAPPER, "qualified");
        assertThat(fixture.index().artifact(qualified).fields()).containsEntry("tables", List.of("qualified_context"));

        String declaration = "package org.apache.ibatis.builder.annotation; public class ProviderContext {}";
        fixture.java("left." + CONTEXT, declaration);
        assertRefusals(fixture.index(), refusal("qualified", 6, "p.Qualified", "build"));

        // Two declarations leave the name ambiguous; it is not the external type either.
        fixture.java("right." + CONTEXT, declaration);
        assertRefusals(fixture.index(), refusal("qualified", 6, "p.Qualified", "build"));
    }

    @Test
    void twoProviderContextsAreRejectedByMyBatisAndRefused(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Twice.class, method = "build") int twice();
                """);
        fixture.java("p.Twice", """
                package p;
                import org.apache.ibatis.builder.annotation.ProviderContext;
                public class Twice {
                    public static String build(ProviderContext first, ProviderContext second) {
                        return "SELECT * FROM two_contexts";
                    }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            assertThatThrownBy(oracle::register).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("ProviderContext");
        }

        assertRefusals(fixture.index(), refusal("twice", 6, "p.Twice", "build"));
    }

    @Test
    void aParameterizedProviderContextIsRefusedEvenThoughJavacRejectsIt(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Generic.class, method = "build") int generic();
                """);
        fixture.java("p.Generic", """
                package p;
                import org.apache.ibatis.builder.annotation.ProviderContext;
                public class Generic {
                    public static String build(ProviderContext<String> context) { return "SELECT * FROM generic"; }
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.type.doesnt.take.params", source("p.Generic"), 4));

        assertRefusals(fixture.index(), refusal("generic", 6, "p.Generic", "build"));
    }

    @Test
    void anAbsentOrEmptyMethodResolvesTheUniqueStaticProvideSql(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Defaults.class) int absent();
                @SelectProvider(type = Defaults.class, method = "") int empty();
                @SelectProvider(value = Defaults.class, method = Names.EMPTY) int constant();
                @SelectProvider(type = ContextDefaults.class) int context(int id);
                """);
        fixture.java("p.Defaults", """
                package p;
                public class Defaults {
                    public static String provideSql() { return "SELECT * FROM inferred_method"; }
                }
                """);
        fixture.java("p.ContextDefaults", """
                package p;
                import org.apache.ibatis.builder.annotation.ProviderContext;
                public interface ContextDefaults {
                    static CharSequence provideSql(ProviderContext context) { return "SELECT * FROM inferred_context"; }
                }
                """);
        fixture.java("p.Names", """
                package p;
                public interface Names {
                    String EMPTY = "";
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("absent", null)).isEqualTo("SELECT * FROM inferred_method");
            assertThat(oracle.sql("empty", null)).isEqualTo("SELECT * FROM inferred_method");
            assertThat(oracle.sql("constant", null)).isEqualTo("SELECT * FROM inferred_method");
            assertThat(oracle.sql("context", 4)).isEqualTo("SELECT * FROM inferred_context");
        }

        Run run = fixture.index();
        var ids = new ArrayList<String>();
        for (var method : List.of("absent", "empty", "constant")) {
            int line = 6 + ids.size();
            ids.add(proven(run, method, line, line, "p.Defaults", "provideSql", true,
                    "SELECT * FROM inferred_method", "inferred_method"));
            // The constant that proved the empty name is a consulted input.
            String[] inputs = method.equals("constant") ? new String[] {source(MAPPER), source("p.Names")}
                    : new String[] {source(MAPPER)};
            assertCommon(link(run, ids.getLast(), "reads", table("INFERRED_METHOD")), Origin.line("p.Defaults", 3),
                    inputs);
        }
        String context = proven(run, "context", 9, 9, "p.ContextDefaults", "provideSql", true,
                "SELECT * FROM inferred_context", "inferred_context");
        assertCommon(link(run, context, "reads", table("INFERRED_CONTEXT")), Origin.line("p.ContextDefaults", 4),
                source(MAPPER));
        assertThat(run.links()).hasSize(5);
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void aDefaultIsNeverTakenWhenTheSourceCannotProveMyBatisResolution(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Resolving.class) int resolver();
                @SelectProvider(type = Child.class) int inherited();
                @SelectProvider(type = Overloads.class) int overloaded();
                @SelectProvider(type = Instance.class) int instance();
                @SelectProvider(type = Defaults.class, method = "build") int named();
                @SelectProvider(type = Defaults.class, method = "provideSql") int explicit();
                """);
        fixture.java("p.Defaults", """
                package p;
                public class Defaults {
                    public static String provideSql() { return "SELECT * FROM inferred_method"; }
                    public static String build() { return "SELECT * FROM named_method"; }
                }
                """);
        fixture.java("p.Resolving", """
                package p;
                import org.apache.ibatis.builder.annotation.ProviderMethodResolver;
                public class Resolving implements ProviderMethodResolver {
                    public static String provideSql() { return "SELECT * FROM resolver_default"; }
                    public static String resolver() { return "SELECT * FROM resolver_named"; }
                }
                """);
        fixture.java("p.Base", """
                package p;
                public class Base {
                    public static String provideSql() { return "SELECT * FROM inherited_default"; }
                }
                """);
        fixture.java("p.Child", "package p; public class Child extends Base {}");
        fixture.java("p.Overloads", """
                package p;
                public class Overloads {
                    public static String provideSql() { return "SELECT * FROM overloaded_default"; }
                    public static int provideSql(String value) { return 0; }
                }
                """);
        fixture.java("p.Instance", """
                package p;
                public class Instance {
                    public String provideSql() { return "SELECT * FROM instance_default"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            // The resolver picks the method named after the mapper method, not provideSql.
            assertThat(oracle.sql("resolver", null)).isEqualTo("SELECT * FROM resolver_named");
            assertThat(oracle.sql("inherited", null)).isEqualTo("SELECT * FROM inherited_default");
            assertThat(oracle.sql("overloaded", null)).isEqualTo("SELECT * FROM overloaded_default");
            assertThat(oracle.sql("instance", null)).isEqualTo("SELECT * FROM instance_default");
            assertThat(oracle.sql("named", null)).isEqualTo("SELECT * FROM named_method");
            assertThat(oracle.sql("explicit", null)).isEqualTo("SELECT * FROM inferred_method");
        }

        Run run = fixture.index();
        String named = proven(run, "named", 10, "p.Defaults", "build", "SELECT * FROM named_method", "named_method");
        assertCommon(link(run, named, "reads", table("NAMED_METHOD")), Origin.line("p.Defaults", 4), source(MAPPER));
        // The explicit name is the 424 form: proven, but not marked as defaulted.
        String explicit = proven(run, "explicit", 11, "p.Defaults", "provideSql", "SELECT * FROM inferred_method",
                "inferred_method");
        assertCommon(link(run, explicit, "reads", table("INFERRED_METHOD")), Origin.line("p.Defaults", 3),
                source(MAPPER));
        assertUndefaulted(run, List.of(refusal("resolver", 6, "p.Resolving", null),
                refusal("inherited", 7, "p.Child", null), refusal("overloaded", 8, "p.Overloads", null),
                refusal("instance", 9, "p.Instance", null)));
        assertThat(run.links()).hasSize(3);
    }

    @Test
    void aRepeatedUnresolvedOrMissingMethodIsNotDefaulted(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Defaults.class, method = "", method = "") int repeated();
                @SelectProvider(type = Defaults.class, method = " ") int blank();
                @SelectProvider(type = Defaults.class, method = Names.UNKNOWN) int unresolved();
                @SelectProvider(type = Missing.class) int missing();
                @Lang(org.apache.ibatis.scripting.xmltags.XMLLanguageDriver.class) @SelectProvider(type = Defaults.class) int driver();
                """);
        fixture.java("p.Defaults", """
                package p;
                public class Defaults {
                    public static String provideSql() { return "SELECT * FROM inferred_method"; }
                }
                """);
        fixture.java("p.Names", """
                package p;
                public interface Names {
                    String UNKNOWN = System.getProperty("method", "");
                }
                """);
        fixture.java("p.Missing", """
                package p;
                public class Missing {
                    public static String build() { return "SELECT * FROM missing_default"; }
                }
                """);

        fixture.compile().rejected(
                new CompileError("compiler.err.duplicate.annotation.member.value", source(MAPPER), 6),
                new CompileError("compiler.err.attribute.value.must.be.constant", source(MAPPER), 8));

        Run run = fixture.index();
        String driver = proven(run, "driver", 10, 10, "p.Defaults", "provideSql", true,
                "SELECT * FROM inferred_method", "inferred_method");
        assertCommon(link(run, driver, "reads", table("INFERRED_METHOD")), Origin.line("p.Defaults", 3),
                source(MAPPER));
        assertUndefaulted(run, List.of(refusal("repeated", 6, "p.Defaults", null),
                refusal("blank", 7, "p.Defaults", null), refusal("unresolved", 8, "p.Defaults", null),
                refusal("missing", 9, "p.Missing", null)));
        assertThat(run.links()).hasSize(2);
    }

    private static void assertUndefaulted(Run run, List<Refusal> refusals) {
        for (var refused : refusals) {
            var artifact = run.artifact(refused.id());
            assertStatement(artifact, "", "select", Origin.line(MAPPER, refused.line()));
            assertCoverage(artifact, "INCOMPLETE", "provider_sql_unresolved");
            assertThat(detail(artifact).get("providerType")).isEqualTo(refused.provider());
            assertThat(detail(artifact).keySet().stream().map(String::valueOf)).doesNotContain("providerMethod", "providerMethodDefaulted");
            assertThat(run.linksFrom(refused.id())).isEmpty();
        }
    }

    private static String proven(Run run, String method, int line, String provider, String providerMethod,
            String sql, String table) {
        return proven(run, method, line, line, provider, providerMethod, false, sql, table);
    }

    private static String proven(Run run, String method, int start, int end, String provider, String providerMethod,
            boolean defaulted, String sql, String table) {
        String id = statement(MAPPER, method);
        var artifact = run.artifact(id);
        var origin = start == end ? Origin.line(MAPPER, start) : Origin.range(MAPPER, start, end);
        assertStatement(artifact, sql, "select", origin, table);
        assertCoverage(artifact, "COMPLETE");
        var details = detail(artifact);
        assertThat(details.get("providerType")).isEqualTo(provider);
        assertThat(details.get("providerMethod")).isEqualTo(providerMethod);
        var fields = new LinkedHashMap<String, Object>(origin.fields());
        fields.put("kind", "select");
        fields.put("providerType", provider);
        fields.put("providerMethod", providerMethod);
        if (defaulted) {
            assertThat(details.get("providerMethodDefaulted")).isEqualTo(true);
            fields.put("providerMethodDefaulted", true);
        } else {
            assertThat(details.containsKey("providerMethodDefaulted")).isFalse();
        }
        assertThat(details.get("origins")).isEqualTo(List.of(fields));
        return id;
    }
}
