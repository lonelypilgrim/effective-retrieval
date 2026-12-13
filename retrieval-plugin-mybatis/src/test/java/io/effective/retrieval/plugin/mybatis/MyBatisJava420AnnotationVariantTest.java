package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationValue;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisJava420AnnotationVariantTest {
    @Test
    void aSamePackageContainerNameHidesOnlyTheWildcardImportedMyBatisContainer(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("mapper.List", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface List { Select[] value(); }
                """);
        String mapper = """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import static org.apache.ibatis.annotations.Select.*;
                interface Reader {
                    @List({@Select("SELECT * FROM unrelated_container")})
                    int decoy();

                    @org.apache.ibatis.annotations.Select.List({
                        @Select(value = "SELECT * FROM eu_orders", databaseId = "eu"),
                        @Select("SELECT * FROM default_orders")
                    })
                    int read();
                }
                """;
        fixture.java("mapper.Reader", mapper);

        var compiled = fixture.compile();
        compiled.accepted();
        var unrelated = compiled.annotations("mapper.Reader", "decoy");
        assertThat(unrelated).singleElement().satisfies(annotation -> {
            assertThat(annotation.className().stringValue()).isEqualTo("Lmapper/List;");
            assertThat(nested(annotation)).singleElement().satisfies(entry ->
                    assertThat(strings(entry, "value")).containsExactly("SELECT * FROM unrelated_container"));
        });
        var compiledContainer = compiled.annotations("mapper.Reader", "read");
        assertThat(compiledContainer).singleElement().satisfies(container -> {
            assertThat(container.className().stringValue()).isEqualTo("Lorg/apache/ibatis/annotations/Select$List;");
            var entries = nested(container);
            assertThat(entries).extracting(entry -> entry.className().stringValue())
                    .containsExactly("Lorg/apache/ibatis/annotations/Select;", "Lorg/apache/ibatis/annotations/Select;");
            assertThat(strings(entries.getFirst(), "value")).containsExactly("SELECT * FROM eu_orders");
            assertThat(stringValue(entries.getFirst(), "databaseId")).isEqualTo("eu");
            assertThat(strings(entries.getLast(), "value")).containsExactly("SELECT * FROM default_orders");
        });

        String id = statement("mapper.Reader", "read");
        String target = table("EU_ORDERS");
        var regional = Origin.range("mapper.Reader", 9, 12);
        var fallback = Origin.range("mapper.Reader", 10, 12);
        Run run = fixture.index(Map.of("databaseId", "eu"));
        run.assertArtifacts(id, target);
        var statement = run.artifact(id);
        assertCoverage(statement, "COMPLETE");
        assertThat(statement.fields()).containsEntry("sql", "SELECT * FROM eu_orders")
                .containsEntry("tables", List.of("eu_orders"));
        assertOriginMetadata(statement, regional, Map.of("databaseSelector", "eu"), fallback, Map.of());
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id, "reads", target));
        assertDependency(link(run, id, "reads", target), Origin.line("mapper.Reader", 9),
                List.of(), "COMMON", 0, List.of(namedSelector("eu")));
        assertThat(run.diagnostics()).isEmpty();

        fixture.java("mapper.Reader", mapper.replace("import static org.apache.ibatis.annotations.Select.*;",
                "import static org.apache.ibatis.annotations.Select.List;"));
        var explicit = fixture.compile();
        explicit.accepted();
        assertThat(explicit.annotations("mapper.Reader", "decoy")).singleElement().satisfies(annotation -> {
            assertThat(annotation.className().stringValue()).isEqualTo("Lorg/apache/ibatis/annotations/Select$List;");
            assertThat(nested(annotation)).singleElement().satisfies(entry ->
                    assertThat(strings(entry, "value")).containsExactly("SELECT * FROM unrelated_container"));
        });
        Run explicitImport = fixture.index(Map.of("databaseId", "eu"));
        String rebound = statement("mapper.Reader", "decoy");
        String reboundTable = table("UNRELATED_CONTAINER");
        explicitImport.assertArtifacts(id, target, rebound, reboundTable);
        assertThat(explicitImport.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(id, "reads", target), tuple(rebound, "reads", reboundTable));
        assertStatement(explicitImport.artifact(rebound), "SELECT * FROM unrelated_container", "select",
                Origin.range("mapper.Reader", 5, 6), "unrelated_container");
        assertCoverage(explicitImport.artifact(rebound), "COMPLETE");
        assertCommon(link(explicitImport, rebound, "reads", reboundTable), Origin.line("mapper.Reader", 5));
        assertThat(explicitImport.diagnostics()).isEmpty();
    }

    @Test
    void providerMetadataSurvivesSelectionAlongsideAResolvedDefaultWithoutRunningProvider(@TempDir Path work)
            throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("queries.Reads", """
                package queries;
                public interface Reads {
                    String SQL = "SELECT * FROM online_orders";
                }
                """);
        fixture.java("selectors.Keys", """
                package selectors;
                public interface Keys { String REMOTE = "remote"; }
                """);
        fixture.java("vendor.Names", """
                package vendor;
                public interface Names { String METHOD = "query"; }
                """);
        fixture.java("vendor.ProviderBank", """
                package vendor;
                public class ProviderBank {
                    public static class Remote {
                        static { if (Boolean.TRUE) throw new AssertionError("provider initialized"); }
                        public static String query() { throw new AssertionError("provider invoked"); }
                    }
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import org.apache.ibatis.annotations.SelectProvider;
                import vendor.ProviderBank.*;
                interface Reader {
                    @Select(queries.Reads.SQL)
                    @SelectProvider(type = Remote.class, method = vendor.Names.METHOD, databaseId = selectors.Keys.REMOTE)
                    int fetch();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        var annotations = compiled.annotations("mapper.Reader", "fetch");
        assertThat(annotations).extracting(annotation -> annotation.className().stringValue())
                .containsExactly("Lorg/apache/ibatis/annotations/Select;", "Lorg/apache/ibatis/annotations/SelectProvider;");
        assertThat(strings(annotations.getFirst(), "value")).containsExactly("SELECT * FROM online_orders");
        var provider = annotations.getLast();
        assertThat(((AnnotationValue.OfClass) value(provider, "type")).className().stringValue())
                .isEqualTo("Lvendor/ProviderBank$Remote;");
        assertThat(stringValue(provider, "method")).isEqualTo("query");
        assertThat(stringValue(provider, "databaseId")).isEqualTo("remote");

        String id = statement("mapper.Reader", "fetch");
        String target = table("ONLINE_ORDERS");
        var main = Origin.range("mapper.Reader", 6, 8);
        var deferred = Origin.range("mapper.Reader", 7, 8);
        Map<String, Object> metadata = Map.of("databaseSelector", "remote",
                "providerType", "vendor.ProviderBank.Remote", "providerMethod", "query");

        Run defaultMapping = fixture.index(Map.of("databaseId", "ordinary"));
        defaultMapping.assertArtifacts(id, target);
        var defaultStatement = defaultMapping.artifact(id);
        assertCoverage(defaultStatement, "COMPLETE");
        assertOriginMetadata(defaultStatement, main, Map.of(), deferred, metadata);
        assertThat(defaultStatement.fields()).containsEntry("sql", "SELECT * FROM online_orders")
                .containsEntry("tables", List.of("online_orders"));
        assertThat(defaultMapping.links()).hasSize(1);
        assertDependency(link(defaultMapping, id, "reads", target), Origin.line("queries.Reads", 3),
                List.of(source("selectors.Keys"), source("vendor.ProviderBank")),
                "COMMON", 0, List.of(defaultSelector("remote")));
        assertThat(defaultMapping.diagnostics()).isEmpty();

        Run providerMapping = fixture.index(Map.of("databaseId", "remote"));
        providerMapping.assertArtifacts(id);
        var providerStatement = providerMapping.artifact(id);
        assertCoverage(providerStatement, "INCOMPLETE", "provider_sql_unresolved");
        assertOriginMetadata(providerStatement, main, Map.of(), deferred, metadata);
        assertThat(detail(providerStatement).get("dependencies")).isEqualTo(List.of());
        assertThat(providerMapping.links()).isEmpty();
        providerMapping.assertDiagnostics("mybatis.dynamic_sql_unresolved", id, main.path(), "provider_sql_unresolved");
        assertThat(providerMapping.diagnostics()).extracting(diagnostic -> diagnostic.details().get("targetEmitted"))
                .containsExactly(false);

        Run unspecified = fixture.index();
        unspecified.assertArtifacts(id, target);
        assertCoverage(unspecified.artifact(id), "INCOMPLETE", "provider_sql_unresolved");
        assertOriginMetadata(unspecified.artifact(id), main, Map.of(), deferred, metadata);
        assertThat(unspecified.links()).hasSize(1);
        assertDependency(link(unspecified, id, "reads", target), Origin.line("queries.Reads", 3),
                List.of(source("selectors.Keys"), source("vendor.ProviderBank")),
                "UNKNOWN", 0, List.of(defaultSelector("remote")));
        unspecified.assertDiagnostics("mybatis.dynamic_sql_unresolved", id, main.path(), "provider_sql_unresolved");
        assertThat(unspecified.diagnostics()).extracting(diagnostic -> diagnostic.details().get("targetEmitted"))
                .containsExactly(true);
    }

    @Test
    void scriptArrayUsesCompilerResolvedPiecesAndKeepsAllLookupOrigins(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("script.SelectText", """
                package script;
                public interface SelectText {
                    String PREFIX = "<script>SELECT id FROM journal_rows";
                }
                """);
        fixture.java("script.FilterText", """
                package script;
                public interface FilterText {
                    String FILTER = "WHERE amount &lt; 10";
                }
                """);
        fixture.java("selectors.Names", """
                package selectors;
                public interface Names {
                    String REPORTING = "reporting";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import static script.SelectText.*;
                import static script.FilterText.*;
                import selectors.Names;
                interface Reader {
                    @Select(value = {PREFIX, FILTER, "</script>"}, databaseId = Names.REPORTING)
                    int fetch();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Reader", "fetch", "Select",
                "<script>SELECT id FROM journal_rows", "WHERE amount &lt; 10", "</script>");
        assertThat(stringValue(compiled.annotations("mapper.Reader", "fetch").getFirst(), "databaseId"))
                .isEqualTo("reporting");

        Run run = fixture.index(Map.of("databaseId", "reporting"));
        String id = statement("mapper.Reader", "fetch");
        String target = table("JOURNAL_ROWS");
        var statement = run.artifact(id);
        var declaration = Origin.range("mapper.Reader", 7, 8);
        run.assertArtifacts(id, target);
        assertStatement(statement, "<script>SELECT id FROM journal_rows WHERE amount &lt; 10 </script>",
                "select", declaration, "journal_rows");
        assertCoverage(statement, "COMPLETE");
        assertThat(detail(statement).get("origins")).isEqualTo(List.of(originFields(declaration,
                Map.of("databaseSelector", "reporting"))));
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(id, "reads", target));
        assertDependency(link(run, id, "reads", target), Origin.line("mapper.Reader", 7),
                List.of(source("script.FilterText"), source("script.SelectText"), source("selectors.Names")),
                "COMMON", 0, List.of(namedSelector("reporting")));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void aCompilerValidUnsupportedConstantShapeRemainsUnresolvedBesideALiteralControl(@TempDir Path work)
            throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("settings.Flags", """
                package settings;
                public interface Flags { boolean LIVE = true; }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import org.apache.ibatis.annotations.Select;
                import settings.Flags;
                interface Reader {
                    @Select("SELECT * FROM " + (Flags.LIVE ? "compile_only" : "other_branch"))
                    int unsupported();
                    @Select("SELECT * FROM literal_control") int control();
                }
                """);

        var compiled = fixture.compile();
        compiled.accepted();
        assertJavacSql(compiled, "mapper.Reader", "unsupported", "Select", "SELECT * FROM compile_only");
        assertJavacSql(compiled, "mapper.Reader", "control", "Select", "SELECT * FROM literal_control");

        String unsupported = statement("mapper.Reader", "unsupported");
        String control = statement("mapper.Reader", "control");
        String target = table("LITERAL_CONTROL");
        Run run = fixture.index();
        run.assertArtifacts(unsupported, control, target);
        var rejected = run.artifact(unsupported);
        assertStatement(rejected, "", "select", Origin.range("mapper.Reader", 5, 6));
        assertCoverage(rejected, "INCOMPLETE", "java_sql_unresolved");
        assertThat(detail(rejected).get("dependencies")).isEqualTo(List.of());
        assertThat(run.linksFrom(unsupported)).isEmpty();
        var literal = run.artifact(control);
        assertStatement(literal, "SELECT * FROM literal_control", "select",
                Origin.line("mapper.Reader", 7), "literal_control");
        assertCoverage(literal, "COMPLETE");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(control, "reads", target));
        assertCommon(link(run, control, "reads", target), Origin.line("mapper.Reader", 7));
        run.assertDiagnostics("mybatis.dynamic_sql_unresolved", unsupported, source("mapper.Reader"),
                "java_sql_unresolved");
    }

    @Test
    void providerContainerKeepsBothSourceBackedOriginsAndCannotInventATable(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("remote.Sources", """
                package remote;
                public class Sources {
                    public static class Online {
                        public static String build() { throw new AssertionError("online provider invoked"); }
                    }
                    public static class Offline {
                        public static String recover() { throw new AssertionError("offline provider invoked"); }
                    }
                }
                """);
        fixture.java("remote.Methods", """
                package remote;
                public interface Methods {
                    String PRIMARY = "build";
                    String FALLBACK = "recover";
                }
                """);
        String mapper = """
                package mapper;
                import org.apache.ibatis.annotations.SelectProvider;
                import static org.apache.ibatis.annotations.SelectProvider.List;
                import remote.Methods;
                import remote.Sources;
                interface Reader {
                    @List({
                        @SelectProvider(type = Sources.Online.class, method = Methods.PRIMARY, databaseId = "online"),
                        @SelectProvider(value = Sources.Offline.class, method = Methods.FALLBACK, databaseId = "offline")
                    })
                    int read();
                }
                """;
        fixture.java("mapper.Reader", mapper);

        var compiled = fixture.compile();
        compiled.accepted();
        var emitted = compiled.annotations("mapper.Reader", "read");
        assertThat(emitted).singleElement().satisfies(container -> {
            assertThat(container.className().stringValue())
                    .isEqualTo("Lorg/apache/ibatis/annotations/SelectProvider$List;");
            var entries = nested(container);
            assertThat(entries).extracting(entry -> stringValue(entry, "databaseId"), entry -> stringValue(entry, "method"))
                    .containsExactly(tuple("online", "build"), tuple("offline", "recover"));
            assertThat(((AnnotationValue.OfClass) value(entries.getFirst(), "type")).className().stringValue())
                    .isEqualTo("Lremote/Sources$Online;");
            assertThat(((AnnotationValue.OfClass) value(entries.getLast(), "value")).className().stringValue())
                    .isEqualTo("Lremote/Sources$Offline;");
        });

        String id = statement("mapper.Reader", "read");
        var first = Origin.range("mapper.Reader", 8, 11);
        var second = Origin.range("mapper.Reader", 9, 11);
        Map<String, Object> online = Map.of("databaseSelector", "online",
                "providerType", "remote.Sources.Online", "providerMethod", "build");
        Map<String, Object> offline = Map.of("databaseSelector", "offline",
                "providerType", "remote.Sources.Offline", "providerMethod", "recover");
        for (String selector : List.of("online", "offline")) {
            Run run = fixture.index(Map.of("databaseId", selector));
            run.assertArtifacts(id);
            var statement = run.artifact(id);
            assertOriginMetadata(statement, first, online, second, offline);
            assertCoverage(statement, "INCOMPLETE", "provider_sql_unresolved");
            assertThat(detail(statement).get("dependencies")).isEqualTo(List.of());
            assertThat(statement.fields()).containsEntry("sql", "").containsEntry("tables", List.of());
            assertThat(run.links()).isEmpty();
            run.assertDiagnostics("mybatis.dynamic_sql_unresolved", id, first.path(), "provider_sql_unresolved");
        }

        Run noMatch = fixture.index(Map.of("databaseId", "unconfigured"));
        noMatch.assertArtifacts(id);
        assertOriginMetadata(noMatch.artifact(id), first, online, second, offline);
        assertCoverage(noMatch.artifact(id), "COMPLETE");
        assertThat(detail(noMatch.artifact(id)).get("mapping")).isEqualTo("NONE");
        assertThat(noMatch.links()).isEmpty();
        noMatch.assertDiagnostics("mybatis.source_unresolved", id, first.path(), "no_active_mapping");

        fixture.java("mapper.Reader", mapper.replace("SelectProvider.List;", "SelectProvider.*;"));
        var wildcardCompiled = fixture.compile();
        wildcardCompiled.accepted();
        var wildcardEntries = nested(wildcardCompiled.annotations("mapper.Reader", "read").getFirst());
        assertThat(wildcardEntries).extracting(entry -> stringValue(entry, "method")).containsExactly("build", "recover");

        // javac has the imported class. The source-only index must allow for an unindexed
        // static wildcard field named Methods, which could reclassify the qualifier.
        Run wildcard = fixture.index(Map.of("databaseId", "online"));
        wildcard.assertArtifacts(id);
        var unresolved = wildcard.artifact(id);
        assertOriginMetadata(unresolved, first, Map.of("databaseSelector", "online",
                        "providerType", "remote.Sources.Online"),
                second, Map.of("databaseSelector", "offline", "providerType", "remote.Sources.Offline"));
        assertCoverage(unresolved, "INCOMPLETE", "provider_sql_unresolved");
        assertThat(wildcard.links()).isEmpty();
        wildcard.assertDiagnostics("mybatis.dynamic_sql_unresolved", id, first.path(), "provider_sql_unresolved");
    }

    @Test
    void inaccessibleProviderTypeCannotSuppressSeparatelyProvenMethodMetadata(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java("library.Providers", """
                package library;
                public class Providers {
                    private static class Restricted {
                        public static String build() { throw new AssertionError(); }
                    }
                    public static class Visible {
                        public static String build() { throw new AssertionError(); }
                    }
                    public static final String METHOD = "build";
                }
                """);
        fixture.java("mapper.Reader", """
                package mapper;
                import library.Providers;
                import org.apache.ibatis.annotations.SelectProvider;
                interface Reader {
                    @SelectProvider(type = Providers.Restricted.class, method = Providers.METHOD)
                    int rejected();
                    @SelectProvider(type = Providers.Visible.class, method = Providers.METHOD)
                    int visible();
                }
                """);

        fixture.compile().rejected(new CompileError("compiler.err.report.access", source("mapper.Reader"), 5));

        String inaccessible = statement("mapper.Reader", "rejected");
        String accessible = statement("mapper.Reader", "visible");
        var rejectedOrigin = Origin.range("mapper.Reader", 5, 6);
        var visibleOrigin = Origin.range("mapper.Reader", 7, 8);
        Run run = fixture.index();
        run.assertArtifacts(inaccessible, accessible);
        var rejected = run.artifact(inaccessible);
        var visible = run.artifact(accessible);
        assertStatement(rejected, "", "select", rejectedOrigin);
        assertStatement(visible, "", "select", visibleOrigin);
        assertCoverage(rejected, "INCOMPLETE", "provider_sql_unresolved");
        assertCoverage(visible, "INCOMPLETE", "provider_sql_unresolved");
        assertThat(detail(rejected).get("providerType")).isNull();
        assertThat(detail(rejected).get("providerMethod")).isEqualTo("build");
        assertThat(detail(visible).get("providerType")).isEqualTo("library.Providers.Visible");
        assertThat(detail(visible).get("providerMethod")).isEqualTo("build");
        assertThat(detail(rejected).get("origins")).isEqualTo(List.of(originFields(rejectedOrigin,
                Map.of("providerMethod", "build"))));
        assertThat(detail(visible).get("origins")).isEqualTo(List.of(originFields(visibleOrigin,
                Map.of("providerType", "library.Providers.Visible", "providerMethod", "build"))));
        assertThat(run.links()).isEmpty();
        assertThat(run.diagnostics()).extracting(diagnostic -> diagnostic.affectedArtifactIds().getFirst(),
                diagnostic -> diagnostic.details().get("reason"), diagnostic -> diagnostic.details().get("targetEmitted"))
                .containsExactlyInAnyOrder(tuple(inaccessible, "provider_sql_unresolved", false),
                        tuple(accessible, "provider_sql_unresolved", false));
    }

    private static List<Annotation> nested(Annotation container) {
        var contents = (AnnotationValue.OfArray) value(container, "value");
        return contents.values().stream().map(AnnotationValue.OfAnnotation.class::cast)
                .map(AnnotationValue.OfAnnotation::annotation).toList();
    }

    private static String stringValue(Annotation annotation, String member) {
        return ((AnnotationValue.OfString) value(annotation, member)).stringValue();
    }

    private static Map<String, Object> namedSelector(String selector) {
        return Map.of("kind", "database", "ordinal", 0, "matched", true, "selector", selector);
    }

    private static Map<String, Object> defaultSelector(String excluded) {
        return Map.of("kind", "database", "ordinal", 0, "matched", false, "excludedSelectors", List.of(excluded));
    }

    private static void assertOriginMetadata(Artifact statement, Origin first, Map<String, Object> firstMetadata,
            Origin second, Map<String, Object> secondMetadata) {
        assertThat(detail(statement).get("origins"))
                .isEqualTo(List.of(originFields(first, firstMetadata), originFields(second, secondMetadata)));
        assertThat(statement.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd,
                Evidence::precision, Evidence::confidence).containsExactly(
                        tuple(first.path(), first.start(), first.end(), EvidencePrecision.EXACT_RANGE, Confidence.EXACT),
                        tuple(second.path(), second.start(), second.end(), EvidencePrecision.EXACT_RANGE, Confidence.EXACT));
    }

    private static Map<String, Object> originFields(Origin origin, Map<String, Object> metadata) {
        var fields = new LinkedHashMap<>(origin.fields());
        fields.put("kind", "select");
        fields.putAll(metadata);
        return fields;
    }
}
