package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.apache.ibatis.builder.BuilderException;
import org.apache.ibatis.session.Configuration;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisProviderRefusalTest {
    static final String MAPPER = "p.Mapper";
    static final String CONTROL = "p.Control";
    static final String CONTROL_SQL = "SELECT * FROM proven_control";
    private static final String UNRESOLVED = "provider_sql_unresolved";

    @Test
    void configurationDefaultProviderTypeRemainsUnresolved(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(method = "build") int defaultType();
                @SelectProvider int bothDefaults();
                """);
        fixture.java("p.Defaults", """
                package p;
                public class Defaults {
                    public static String build() { return "SELECT * FROM configured_provider"; }
                    public static String provideSql() { return "SELECT * FROM inferred_method"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.configuration.setDefaultSqlProviderType(oracle.loader.loadClass("p.Defaults"));
            oracle.register();
            assertThat(oracle.sql("defaultType", null)).isEqualTo("SELECT * FROM configured_provider");
            assertThat(oracle.sql("bothDefaults", null)).isEqualTo("SELECT * FROM inferred_method");
            assertThat(oracle.sql("control", null)).isEqualTo(CONTROL_SQL);
        }

        assertRefusals(fixture.index(),
                refusal("defaultType", 6, null, "build"),
                refusal("bothDefaults", 7, null, null));
    }

    @Test
    void conflictingAliasesDoNotChooseEitherProvider(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(value = Control.class, type = Other.class, method = "build") int conflict();
                """);
        fixture.java("p.Other", """
                package p;
                public class Other {
                    public static String build() { return "SELECT * FROM conflicting_alias"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            assertThatThrownBy(oracle::register).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("Cannot specify different class on 'value' and 'type'");
        }

        assertRefusals(fixture.index(), refusal("conflict", 6, null, "build"));
    }

    @Test
    void excludedOrExternalProviderCannotContributeRuntimeSql(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = elsewhere.Provider.class, method = "build") int outOfScope();
                """);
        String provider = "elsewhere.Provider";
        fixture.java(provider, """
                package elsewhere;
                public class Provider {
                    public static String build() { return "SELECT * FROM outside_source_scope"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("outOfScope", null)).isEqualTo("SELECT * FROM outside_source_scope");
        }

        var refused = refusal("outOfScope", 6, provider, "build");
        assertRefusals(fixture.index(Map.of(), List.of(source(provider))), refused);

        // Retain the compiled runtime provider outside the indexed project, with no source declaration.
        Files.delete(work.resolve("project").resolve(source(provider)));
        assertRefusals(fixture.index(), refused);
    }

    @Test
    void ambiguousWildcardTypeCannotSupplyEitherCandidateSql(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        control(fixture);
        fixture.java("left.Provider", """
                package left;
                public class Provider {
                    public static String build() { return "SELECT * FROM left_candidate"; }
                }
                """);
        fixture.java("right.Provider", """
                package right;
                public class Provider {
                    public static String build() { return "SELECT * FROM right_candidate"; }
                }
                """);
        fixture.java(MAPPER, """
                package p;
                import org.apache.ibatis.annotations.SelectProvider;
                import left.*;
                import right.*;
                public interface Mapper {
                    @SelectProvider(type = Provider.class, method = "build") int ambiguous();
                    @SelectProvider(type = Control.class, method = "build") int control();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.ref.ambiguous", source(MAPPER), 6));

        assertRefusals(fixture.index(), 7, refusal("ambiguous", 6, null, "build"));
    }

    @Test
    void lexicalProvidersRequireAUniqueEnclosingDeclaration(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(MAPPER, """
                package p;
                import org.apache.ibatis.annotations.SelectProvider;
                public interface Mapper {
                    static String build() { return "SELECT * FROM mapper_provider"; }
                    @SelectProvider(type = Mapper.class, method = "build") int self();
                    @SelectProvider(type = NestedProvider.class, method = "build") int member();
                    interface ChildMapper {
                        @SelectProvider(type = Mapper.class, method = "build") int enclosing();
                    }
                    class NestedProvider {
                        public static String build() { return "SELECT * FROM nested_provider"; }
                    }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        String childMapper = "p.Mapper$ChildMapper";
        String self = statement(MAPPER, "self");
        String member = statement(MAPPER, "member");
        String enclosing = statement(childMapper, "enclosing");
        String mapperSql = "SELECT * FROM mapper_provider";
        String memberSql = "SELECT * FROM nested_provider";
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            oracle.configuration.addMapper(oracle.loader.loadClass(childMapper));
            assertThat(oracle.sql("self", null)).isEqualTo(mapperSql);
            assertThat(oracle.sql("member", null)).isEqualTo(memberSql);
            assertThat(oracle.configuration.getMappedStatement(childMapper + ".enclosing").getBoundSql(null).getSql())
                    .isEqualTo(mapperSql);
        }

        Run unique = fixture.index();
        String mapperTable = table("MAPPER_PROVIDER");
        String memberTable = table("NESTED_PROVIDER");
        unique.assertArtifacts(self, member, enclosing, mapperTable, memberTable);
        assertStatement(unique.artifact(self), mapperSql, "select", Origin.line(MAPPER, 5), "mapper_provider");
        assertStatement(unique.artifact(member), memberSql, "select", Origin.line(MAPPER, 6), "nested_provider");
        assertStatement(unique.artifact(enclosing), mapperSql, "select", Origin.line(MAPPER, 8), "mapper_provider");
        assertCommon(link(unique, self, "reads", mapperTable), Origin.line(MAPPER, 4));
        assertCommon(link(unique, member, "reads", memberTable), Origin.line(MAPPER, 11));
        assertCommon(link(unique, enclosing, "reads", mapperTable), Origin.line(MAPPER, 4));
        assertThat(unique.links()).hasSize(3);
        assertThat(unique.diagnostics()).isEmpty();

        fixture.java("duplicate.p.Mapper", """
                package p;
                public interface Mapper {}
                """);
        fixture.compile().rejected(new CompileError("compiler.err.duplicate.class", source("duplicate.p.Mapper"), 2));

        Run duplicate = fixture.index();
        duplicate.assertArtifacts(self, member, enclosing);
        assertStatement(duplicate.artifact(self), "", "select", Origin.line(MAPPER, 5));
        assertStatement(duplicate.artifact(member), "", "select", Origin.line(MAPPER, 6));
        assertStatement(duplicate.artifact(enclosing), "", "select", Origin.line(MAPPER, 8));
        for (String id : List.of(self, member, enclosing)) {
            assertCoverage(duplicate.artifact(id), "INCOMPLETE", UNRESOLVED);
            assertThat(detail(duplicate.artifact(id)).get("dependencies")).isEqualTo(List.of());
        }
        assertThat(duplicate.links()).isEmpty();
        assertThat(duplicate.diagnostics()).extracting(Diagnostic::code, Diagnostic::affectedArtifactIds,
                Diagnostic::sourceLocation, diagnostic -> diagnostic.details().get("reason"))
                .containsExactlyInAnyOrder(
                        tuple("mybatis.dynamic_sql_unresolved", List.of(self), source(MAPPER), UNRESOLVED),
                        tuple("mybatis.dynamic_sql_unresolved", List.of(member), source(MAPPER), UNRESOLVED),
                        tuple("mybatis.dynamic_sql_unresolved", List.of(enclosing), source(MAPPER), UNRESOLVED));
    }

    @Test
    void sourceLocalStringIsNotAProviderSqlReturnType(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Shadowed.class, method = "build") int wrongReturnType();
                """);
        String provider = """
                package p;
                public class Shadowed {
                    public static class String {}
                    public static String build() { return new String(); }
                }
                """;
        fixture.java("p.Shadowed", provider);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            assertThatThrownBy(oracle::register).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("Method 'build' not found in SqlProvider 'p.Shadowed'");
        }

        var refused = refusal("wrongReturnType", 6, "p.Shadowed", "build");
        assertRefusals(fixture.index(), refused);

        fixture.java("p.Shadowed", provider.replace("new String()", "\"SELECT * FROM shadowed_return\""));
        fixture.compile().rejected(new CompileError("compiler.err.prob.found.req", source("p.Shadowed"), 4));

        assertRefusals(fixture.index(), refused);
    }

    @Test
    void sourceDeclarationCannotImpersonateJavaLangString(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, "");
        String id = statement(MAPPER, "control");

        Run normal = fixture.index();
        normal.assertArtifacts(id, table("PROVEN_CONTROL"));
        assertCoverage(normal.artifact(id), "COMPLETE");
        assertCommon(link(normal, id, "reads", table("PROVEN_CONTROL")), Origin.line(CONTROL, 3), source(MAPPER));

        // The source parser can see this declaration even though javac reserves java.lang to java.base.
        fixture.java("java.lang.String", "package java.lang; public class String {}");
        Run spoofed = fixture.index();
        spoofed.assertArtifacts(id);
        assertStatement(spoofed.artifact(id), "", "select", Origin.line(MAPPER, 5));
        assertCoverage(spoofed.artifact(id), "INCOMPLETE", UNRESOLVED);
        assertThat(spoofed.links()).isEmpty();
        assertThat(spoofed.diagnostics()).extracting(Diagnostic::code, Diagnostic::affectedArtifactIds,
                Diagnostic::sourceLocation, diagnostic -> diagnostic.details().get("reason"))
                .containsExactly(tuple("mybatis.dynamic_sql_unresolved", List.of(id), source(MAPPER), UNRESOLVED));
    }

    @Test
    void packagePrivateProviderClassIsVisibleToJavaButInaccessibleToMyBatis(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Hidden.class, method = "build") int hidden();
                """);
        fixture.java("p.Hidden", """
                package p;
                class Hidden {
                    public static String build() { return "SELECT * FROM package_private_provider"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThatThrownBy(() -> oracle.sql("hidden", null)).isInstanceOf(BuilderException.class)
                    .hasRootCauseInstanceOf(IllegalAccessException.class);
            assertThat(oracle.sql("control", null)).isEqualTo(CONTROL_SQL);
        }

        assertRefusals(fixture.index(), refusal("hidden", 6, "p.Hidden", "build"));
    }

    @Test
    void privateStaticInterfaceMethodIsNotAnImplicitlyPublicProvider(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = PrivateMethod.class, method = "build") int inaccessible();
                """);
        fixture.java("p.PrivateMethod", """
                package p;
                public interface PrivateMethod {
                    private static String build() { return "SELECT * FROM private_interface_method"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            assertThatThrownBy(oracle::register).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("Method 'build' not found in SqlProvider 'p.PrivateMethod'");
        }

        assertRefusals(fixture.index(), refusal("inaccessible", 6, "p.PrivateMethod", "build"));
    }

    @Test
    void runtimeOnlySignaturesAndComputedBodyContributeNoFacts(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Methods.class, method = "parameter") int parameter(String value);
                @SelectProvider(type = Methods.class, method = "instance") int instance();
                @SelectProvider(type = Methods.class, method = "generic") int generic();
                @SelectProvider(type = Methods.class, method = "computed") int computed();
                @SelectProvider(type = Methods.class, method = "multi") int multi();
                """);
        Path marker = work.resolve("provider-ran");
        fixture.java("p.Methods", """
                package p;
                import java.io.IOException;
                import java.net.URI;
                import java.nio.file.Files;
                import java.nio.file.Path;
                public class Methods {
                    public static String parameter(String value) { return "SELECT * FROM parameter_method"; }
                    public String instance() { return "SELECT * FROM instance_method"; }
                    public static <T> String generic() { return "SELECT * FROM generic_method"; }
                    public static String computed() throws IOException { return called(); }
                    public static String multi() { int local = 1; return "SELECT * FROM multi_statement"; }
                    private static String called() throws IOException {
                        Files.writeString(Path.of(URI.create("%s")), "provider executed");
                        return "SELECT * FROM computed_body";
                    }
                }
                """.formatted(marker.toUri()));

        var compilation = fixture.compile();
        compilation.accepted();
        Run run = fixture.index();
        assertThat(marker).doesNotExist();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("parameter", "any")).isEqualTo("SELECT * FROM parameter_method");
            assertThat(oracle.sql("instance", null)).isEqualTo("SELECT * FROM instance_method");
            assertThat(oracle.sql("generic", null)).isEqualTo("SELECT * FROM generic_method");
            assertThat(oracle.sql("computed", null)).isEqualTo("SELECT * FROM computed_body");
            assertThat(oracle.sql("multi", null)).isEqualTo("SELECT * FROM multi_statement");
        }
        assertThat(marker).hasContent("provider executed");

        assertRefusals(run,
                refusal("parameter", 6, "p.Methods", "parameter"),
                refusal("instance", 7, "p.Methods", "instance"),
                refusal("generic", 8, "p.Methods", "generic"),
                refusal("computed", 9, "p.Methods", "computed"),
                refusal("multi", 10, "p.Methods", "multi"));
    }

    @Test
    void providersWithExplicitParentsAndNonOrdinaryTypesAreRefused(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Child.class, method = "inherited") int inherited();
                @SelectProvider(type = Child.class, method = "direct") int explicitParent();
                @SelectProvider(type = EnumProvider.class, method = "build") int enumProvider();
                @SelectProvider(type = RecordProvider.class, method = "build") int recordProvider();
                """);
        fixture.java("p.Child", """
                package p;
                public class Child extends Base {
                    public static String direct() { return "SELECT * FROM explicit_parent"; }
                }
                """);
        fixture.java("p.Base", """
                package p;
                public class Base {
                    public static String inherited() { return "SELECT * FROM inherited_provider"; }
                }
                """);
        fixture.java("p.EnumProvider", """
                package p;
                public enum EnumProvider {
                    INSTANCE;
                    public static String build() { return "SELECT * FROM enum_provider"; }
                }
                """);
        fixture.java("p.RecordProvider", """
                package p;
                public record RecordProvider(int id) {
                    public static String build() { return "SELECT * FROM record_provider"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("inherited", null)).isEqualTo("SELECT * FROM inherited_provider");
            assertThat(oracle.sql("explicitParent", null)).isEqualTo("SELECT * FROM explicit_parent");
            assertThat(oracle.sql("enumProvider", null)).isEqualTo("SELECT * FROM enum_provider");
            assertThat(oracle.sql("recordProvider", null)).isEqualTo("SELECT * FROM record_provider");
        }

        assertRefusals(fixture.index(),
                refusal("inherited", 6, "p.Child", "inherited"),
                refusal("explicitParent", 7, "p.Child", "direct"),
                refusal("enumProvider", 8, "p.EnumProvider", "build"),
                refusal("recordProvider", 9, "p.RecordProvider", "build"));
    }

    @Test
    void syntheticStaticObjectMethodCollisionCannotSupplySql(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = ObjectNames.class, method = "toString") int collision();
                """);
        fixture.java("p.ObjectNames", """
                package p;
                public interface ObjectNames {
                    static String toString() { return "SELECT * FROM object_method_collision"; }
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.override.static", source("p.ObjectNames"), 3));

        assertRefusals(fixture.index(), refusal("collision", 6, "p.ObjectNames", "toString"));
    }

    @Test
    void anySameNameOverloadRefusesEvenWhenMyBatisIgnoresItsReturnType(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Overloads.class, method = "build") int overloaded();
                """);
        String overloads = """
                package p;
                public class Overloads {
                    public static String build() { return "SELECT * FROM overloaded_zero_arg"; }
                    public static int build(String value) { return 0; }
                }
                """;
        fixture.java("p.Overloads", overloads);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("overloaded", null)).isEqualTo("SELECT * FROM overloaded_zero_arg");
        }

        var refused = refusal("overloaded", 6, "p.Overloads", "build");
        Run differentReturn = fixture.index();

        fixture.java("p.Overloads", overloads.replace("int build(String value) { return 0; }",
                "String build(String value) { return \"SELECT * FROM overloaded_one_arg\"; }"));
        var bothReturnSql = fixture.compile();
        bothReturnSql.accepted();
        try (var oracle = new Oracle(bothReturnSql)) {
            assertThatThrownBy(oracle::register).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("Sql provider method can not overload.");
        }

        assertRefusals(differentReturn, refused);
        assertRefusals(fixture.index(), refused);
    }

    @Test
    void providerMemberCapCountsTheWholeDeclarationBeforeSelectingAnEarlyMethod(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Wide.class, method = "build") int wide();
                """);
        fixture.java("p.Wide", wideProvider(256));
        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("wide", null)).isEqualTo("SELECT * FROM bounded_provider");
        }

        Run overCap = fixture.index();

        fixture.java("p.Wide", wideProvider(255));
        Run atCap = fixture.index();
        String wide = statement(MAPPER, "wide");
        String target = table("BOUNDED_PROVIDER");
        atCap.assertArtifacts(statement(MAPPER, "control"), table("PROVEN_CONTROL"), wide, target);
        assertStatement(atCap.artifact(wide), "SELECT * FROM bounded_provider", "select", Origin.line(MAPPER, 6),
                "bounded_provider");
        assertCoverage(atCap.artifact(wide), "COMPLETE");
        assertCommon(link(atCap, wide, "reads", target), Origin.line("p.Wide", 3), source(MAPPER));
        assertControl(atCap, 5);
        assertThat(atCap.links()).hasSize(2);
        assertThat(atCap.diagnostics()).isEmpty();

        assertRefusals(overCap, refusal("wide", 6, "p.Wide", "build"));
    }

    @Test
    void customDriverCanRewriteTheReturnedSqlAndPreventsProviderLineage(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @Lang(CustomDriver.class) @SelectProvider(type = Control.class, method = "build") int custom();
                """);
        fixture.java("p.CustomDriver", """
                package p;
                import org.apache.ibatis.mapping.SqlSource;
                import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
                import org.apache.ibatis.session.Configuration;
                public class CustomDriver extends XMLLanguageDriver {
                    @Override
                    public SqlSource createSqlSource(Configuration config, String script, Class<?> parameterType) {
                        return super.createSqlSource(config, "SELECT * FROM rewritten_by_driver", parameterType);
                    }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThat(oracle.sql("custom", null)).isEqualTo("SELECT * FROM rewritten_by_driver");
            assertThat(oracle.sql("control", null)).isEqualTo(CONTROL_SQL);
        }

        assertRefusals(fixture.index(), refusal("custom", 6, CONTROL, "build"));
    }

    @Test
    void invalidXmlAndRawMarkupCannotBecomeTableFacts(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        mapper(fixture, """
                @SelectProvider(type = Scripts.class, method = "invalid") int invalid();
                @SelectProvider(type = Scripts.class, method = "leadingSpace") int leadingSpace();
                @SelectProvider(type = Scripts.class, method = "markup") int markup();
                """);
        fixture.java("p.Scripts", """
                package p;
                public class Scripts {
                    public static String invalid() { return "<script>SELECT * FROM malformed_xml"; }
                    public static String leadingSpace() { return " <script>SELECT * FROM not_a_script</script>"; }
                    public static String markup() { return "<ignored>SELECT * FROM raw_markup</ignored>"; }
                }
                """);

        var compilation = fixture.compile();
        compilation.accepted();
        try (var oracle = new Oracle(compilation)) {
            oracle.register();
            assertThatThrownBy(() -> oracle.sql("invalid", null)).isInstanceOf(BuilderException.class)
                    .hasMessageContaining("Error creating document instance");
            assertThat(oracle.sql("leadingSpace", null)).isEqualTo(" <script>SELECT * FROM not_a_script</script>");
            assertThat(oracle.sql("markup", null)).isEqualTo("<ignored>SELECT * FROM raw_markup</ignored>");
        }

        assertRefusals(fixture.index(),
                new Refusal("invalid", 6, "p.Scripts", "invalid", "unsafe_annotation_script",
                        "<script>SELECT * FROM malformed_xml"),
                refusal("leadingSpace", 7, "p.Scripts", "leadingSpace"),
                refusal("markup", 8, "p.Scripts", "markup"));
    }

    private static String wideProvider(int fields) {
        var source = new StringBuilder("""
                package p;
                public class Wide {
                    public static String build() { return "SELECT * FROM bounded_provider"; }
                """);
        IntStream.range(0, fields).forEach(index -> source.append("    private static final int value")
                .append(index).append(" = 0;\n"));
        return source.append("}\n").toString();
    }

    static void mapper(MyBatisJava420Fixture fixture, String declarations) throws IOException {
        control(fixture);
        fixture.java(MAPPER, """
                package p;
                import org.apache.ibatis.annotations.SelectProvider;
                import org.apache.ibatis.annotations.Lang;
                public interface Mapper {
                    @SelectProvider(type = Control.class, method = "build") int control();
                """ + declarations.indent(4) + "}\n");
    }

    private static void control(MyBatisJava420Fixture fixture) throws IOException {
        fixture.java(CONTROL, """
                package p;
                public class Control {
                    public static String build() { return "SELECT * FROM proven_control"; }
                }
                """);
    }

    static Refusal refusal(String method, int line, String provider, String providerMethod) {
        return new Refusal(method, line, provider, providerMethod, UNRESOLVED, "");
    }

    static void assertRefusals(Run run, Refusal... refusals) {
        assertRefusals(run, 5, refusals);
    }

    static void assertRefusals(Run run, int controlLine, Refusal... refusals) {
        var ids = new ArrayList<>(List.of(statement(MAPPER, "control"), table("PROVEN_CONTROL")));
        for (Refusal refusal : refusals) {
            ids.add(refusal.id());
            var origin = Origin.line(MAPPER, refusal.line);
            var artifact = run.artifact(refusal.id());
            assertStatement(artifact, refusal.sql, "select", origin);
            assertCoverage(artifact, "INCOMPLETE", refusal.reason);
            var details = detail(artifact);
            assertThat(details.get("providerType")).isEqualTo(refusal.provider);
            assertThat(details.get("providerMethod")).isEqualTo(refusal.providerMethod);
            assertThat(details.get("dependencies")).isEqualTo(List.of());
            var originFields = new LinkedHashMap<String, Object>(origin.fields());
            originFields.put("kind", "select");
            if (refusal.provider != null) {
                originFields.put("providerType", refusal.provider);
            }
            if (refusal.providerMethod != null) {
                originFields.put("providerMethod", refusal.providerMethod);
            }
            assertThat(details.get("origins")).isEqualTo(List.of(originFields));
        }
        assertThat(run.diagnostics()).extracting(Diagnostic::code, Diagnostic::affectedArtifactIds,
                Diagnostic::sourceLocation, diagnostic -> diagnostic.details().get("reason"))
                .containsExactlyInAnyOrder(Arrays.stream(refusals).map(refusal ->
                        tuple("mybatis.dynamic_sql_unresolved", List.of(refusal.id()), source(MAPPER), refusal.reason))
                        .toArray(Tuple[]::new));
        run.assertArtifacts(ids.toArray(String[]::new));
        assertControl(run, controlLine);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(statement(MAPPER, "control"), "reads", table("PROVEN_CONTROL")));
    }

    static void assertControl(Run run, int line) {
        String id = statement(MAPPER, "control");
        var artifact = run.artifact(id);
        assertStatement(artifact, CONTROL_SQL, "select", Origin.line(MAPPER, line), "proven_control");
        assertCoverage(artifact, "COMPLETE");
        assertThat(detail(artifact).get("providerType")).isEqualTo(CONTROL);
        assertThat(detail(artifact).get("providerMethod")).isEqualTo("build");
        assertCommon(link(run, id, "reads", table("PROVEN_CONTROL")), Origin.line(CONTROL, 3), source(MAPPER));
    }

    record Refusal(String method, int line, String provider, String providerMethod, String reason, String sql) {
        String id() {
            return statement(MAPPER, method);
        }
    }

    static final class Oracle implements AutoCloseable {
        final URLClassLoader loader;
        final Configuration configuration = new Configuration();

        Oracle(Compilation compilation) throws IOException {
            URL[] classes = {compilation.output().toUri().toURL()};
            loader = new URLClassLoader(classes, MyBatisProviderRefusalTest.class.getClassLoader());
        }

        void register() throws ClassNotFoundException {
            configuration.addMapper(Class.forName(MAPPER, false, loader));
        }

        String sql(String method, Object parameter) {
            return configuration.getMappedStatement(MAPPER + "." + method).getBoundSql(parameter).getSql();
        }

        @Override
        public void close() throws IOException {
            loader.close();
        }
    }
}
