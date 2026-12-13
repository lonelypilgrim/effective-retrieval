package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.executor.keygen.SelectKeyGenerator;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisJava420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisProviderSqlTest {
    private static final String OWNER = "mapper.Orders";
    private static final String PROVIDERS = "library.Providers";
    private static final String NAMES = "library.SqlNames";
    private static final String TEXT = "library.SqlText";

    @Test
    void fourProviderAnnotationsUseSqlRolesAndSourceWitnesses(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package mapper;
                import library.Providers;
                import library.SqlNames;
                import org.apache.ibatis.annotations.*;
                public interface Orders {
                    @SelectProvider(value = Providers.Nested.class, method = SqlNames.SELECT)
                    int read(@Param("ceiling") int ceiling);
                    @InsertProvider(type = Providers.Nested.class, method = "copy")
                    int add();
                    @UpdateProvider(value = Providers.class, type = Providers.class, method = "update")
                    int revise();
                    @DeleteProvider(type = Providers.class, method = "prune")
                    int remove();
                    @SelectProvider(type = Providers.class, method = "returning", affectData = true)
                    int dirty();
                }
                """);
        fixture.java(PROVIDERS, """
                package library;
                public interface Providers {
                    class Nested {
                        public static String select() {
                            return "SELECT id FROM " + SqlText.READ_TABLE + " WHERE id < #{ceiling}";
                        }
                        public static String copy() {
                            return "INSERT INTO archived_orders (id) SELECT id FROM pending_orders";
                        }
                    }
                    static String update() { return "UPDATE edit_orders SET id = 4"; }
                    static java.lang.String prune() { return "DELETE FROM retired_orders WHERE id < 4"; }
                    static String returning() { return "UPDATE live_orders SET id = 4 RETURNING id"; }
                }
                """);
        fixture.java(NAMES, """
                package library;
                public interface SqlNames {
                    String SELECT = "select";
                }
                """);
        fixture.java(TEXT, """
                package library;
                public interface SqlText {
                    String READ_TABLE = "visible_orders";
                }
                """);
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, "read", null, Map.of("ceiling", 4)))
                .isEqualTo(new Rendered("SELECT id FROM visible_orders WHERE id < ?", SqlCommandType.SELECT,
                        false, List.of("ceiling"), null));
        assertThat(render(compiled, "add", null, Map.of()))
                .isEqualTo(new Rendered("INSERT INTO archived_orders (id) SELECT id FROM pending_orders",
                        SqlCommandType.INSERT, false, List.of(), null));
        assertThat(render(compiled, "revise", null, Map.of()))
                .isEqualTo(new Rendered("UPDATE edit_orders SET id = 4", SqlCommandType.UPDATE, false, List.of(), null));
        assertThat(render(compiled, "remove", null, Map.of()))
                .isEqualTo(new Rendered("DELETE FROM retired_orders WHERE id < 4", SqlCommandType.DELETE,
                        false, List.of(), null));
        assertThat(render(compiled, "dirty", null, Map.of()))
                .isEqualTo(new Rendered("UPDATE live_orders SET id = 4 RETURNING id", SqlCommandType.SELECT,
                        true, List.of(), null));

        Run run = fixture.index();
        String read = statement(OWNER, "read");
        String add = statement(OWNER, "add");
        String revise = statement(OWNER, "revise");
        String remove = statement(OWNER, "remove");
        String dirty = statement(OWNER, "dirty");
        String visible = table("VISIBLE_ORDERS");
        String pending = table("PENDING_ORDERS");
        String archived = table("ARCHIVED_ORDERS");
        String edit = table("EDIT_ORDERS");
        String retired = table("RETIRED_ORDERS");
        String live = table("LIVE_ORDERS");
        run.assertArtifacts(read, add, revise, remove, dirty, visible, pending, archived, edit, retired, live);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(read, "reads", visible), tuple(add, "reads", pending),
                        tuple(add, "writes", archived), tuple(revise, "writes", edit),
                        tuple(remove, "writes", retired), tuple(dirty, "writes", live));
        assertProvider(run, read, "select", "select", PROVIDERS + ".Nested", 6);
        assertProvider(run, add, "insert", "copy", PROVIDERS + ".Nested", 8);
        assertProvider(run, revise, "update", "update", PROVIDERS, 10);
        assertProvider(run, remove, "delete", "prune", PROVIDERS, 12);
        assertProvider(run, dirty, "select", "returning", PROVIDERS, 14);

        assertCommon(link(run, read, "reads", visible), Origin.line(TEXT, 3),
                source(PROVIDERS), source(NAMES), source(OWNER));
        assertCommon(link(run, add, "reads", pending), Origin.line(PROVIDERS, 8), source(OWNER));
        assertCommon(link(run, add, "writes", archived), Origin.line(PROVIDERS, 8), source(OWNER));
        assertCommon(link(run, revise, "writes", edit), Origin.line(PROVIDERS, 11), source(OWNER));
        assertCommon(link(run, remove, "writes", retired), Origin.line(PROVIDERS, 12), source(OWNER));
        assertCommon(link(run, dirty, "writes", live), Origin.line(PROVIDERS, 13), source(OWNER));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void databaseSelectionKeepsTheMatchingProviderAndItsSelectKey(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package mapper;
                import library.Providers;
                import org.apache.ibatis.annotations.InsertProvider;
                import org.apache.ibatis.annotations.SelectKey;
                public interface Orders {
                    @InsertProvider(type = Providers.class, method = "fallback")
                    @InsertProvider(type = Providers.class, method = "vendor", databaseId = "vendor")
                    @SelectKey(statement = "SELECT id FROM key_pool", keyProperty = "id",
                        resultType = int.class, before = true, databaseId = "vendor")
                    int add();
                }
                """);
        fixture.java(PROVIDERS, """
                package library;
                public class Providers {
                    public static String fallback() { return "INSERT INTO default_orders (id) VALUES (1)"; }
                    public static String vendor() { return "INSERT INTO vendor_orders (id) VALUES (2)"; }
                }
                """);
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, "add", "vendor", Map.of()))
                .isEqualTo(new Rendered("INSERT INTO vendor_orders (id) VALUES (2)", SqlCommandType.INSERT,
                        false, List.of(), "SELECT id FROM key_pool"));
        var fallbackSql = new Rendered("INSERT INTO default_orders (id) VALUES (1)", SqlCommandType.INSERT,
                false, List.of(), null);
        assertThat(render(compiled, "add", "other", Map.of())).isEqualTo(fallbackSql);
        assertThat(render(compiled, "add", null, Map.of())).isEqualTo(fallbackSql);

        String add = statement(OWNER, "add");
        String vendor = table("VENDOR_ORDERS");
        String fallback = table("DEFAULT_ORDERS");
        String key = table("KEY_POOL");
        var vendorCondition = Map.<String, Object>of("kind", "database", "ordinal", 0, "matched", true,
                "selector", "vendor");
        var fallbackCondition = Map.<String, Object>of("kind", "database", "ordinal", 0, "matched", false,
                "excludedSelectors", List.of("vendor"));

        Run named = fixture.index(Map.of("databaseId", "vendor"));
        named.assertArtifacts(add, vendor, key);
        assertCoverage(named.artifact(add), "COMPLETE");
        assertThat(named.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(add, "writes", vendor), tuple(add, "reads", key));
        assertDependency(link(named, add, "writes", vendor), Origin.line(PROVIDERS, 4),
                List.of(source(OWNER)), "COMMON", 0, List.of(vendorCondition));
        assertKey(link(named, add, "reads", key), Origin.line(OWNER, 8), "COMMON", 1, vendorCondition);
        assertThat(named.diagnostics()).isEmpty();

        Run unmatched = fixture.index(Map.of("databaseId", "other"));
        unmatched.assertArtifacts(add, fallback);
        assertCoverage(unmatched.artifact(add), "COMPLETE");
        assertThat(unmatched.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(add, "writes", fallback));
        assertDependency(link(unmatched, add, "writes", fallback), Origin.line(PROVIDERS, 3),
                List.of(source(OWNER)), "COMMON", 0, List.of(fallbackCondition));
        assertThat(unmatched.diagnostics()).isEmpty();

        Run unspecified = fixture.index();
        unspecified.assertArtifacts(add, vendor, fallback, key);
        assertCoverage(unspecified.artifact(add), "COMPLETE");
        assertThat(unspecified.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(add, "writes", vendor), tuple(add, "writes", fallback),
                        tuple(add, "reads", key));
        assertDependency(link(unspecified, add, "writes", fallback), Origin.line(PROVIDERS, 3),
                List.of(source(OWNER)), "CONDITIONAL", 0, List.of(fallbackCondition));
        var secondCondition = Map.<String, Object>of("kind", "database", "ordinal", 1, "matched", true,
                "selector", "vendor");
        assertDependency(link(unspecified, add, "writes", vendor), Origin.line(PROVIDERS, 4),
                List.of(source(OWNER)), "CONDITIONAL", 1, List.of(secondCondition));
        assertKey(link(unspecified, add, "reads", key), Origin.line(OWNER, 8), "CONDITIONAL", 2, secondCondition);
        assertThat(unspecified.diagnostics()).isEmpty();
    }

    @Test
    void textBlockScriptKeepsLiteralAndConditionalReads(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package mapper;
                import library.Providers;
                import org.apache.ibatis.annotations.*;
                public interface Orders {
                    @SelectProvider(type = Providers.class, method = "report")
                    int report(@Param("includeArchive") boolean includeArchive);
                }
                """);
        fixture.java(PROVIDERS, """
                package library;
                public class Providers {
                    public static String report() {
                        return %1$s
                                <script>
                                SELECT id FROM active_orders
                                <if test="includeArchive">UNION ALL SELECT id FROM old_orders</if>
                                </script>
                                %1$s;
                    }
                }
                """.formatted("\"\"\""));
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, "report", null, Map.of("includeArchive", false)))
                .isEqualTo(new Rendered("SELECT id FROM active_orders", SqlCommandType.SELECT,
                        false, List.of(), null));
        assertThat(render(compiled, "report", null, Map.of("includeArchive", true)))
                .isEqualTo(new Rendered("SELECT id FROM active_orders UNION ALL SELECT id FROM old_orders",
                        SqlCommandType.SELECT, false, List.of(), null));

        Run run = fixture.index();
        String report = statement(OWNER, "report");
        String active = table("ACTIVE_ORDERS");
        String old = table("OLD_ORDERS");
        run.assertArtifacts(report, active, old);
        assertProvider(run, report, "select", "report", PROVIDERS, 5);
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple(report, "reads", active), tuple(report, "reads", old));
        var origin = Origin.range(PROVIDERS, 4, 9);
        assertDependency(link(run, report, "reads", old), origin, List.of(source(OWNER)),
                "CONDITIONAL", 0, List.of(ifCondition(origin, true)));
        var shared = link(run, report, "reads", active);
        var dependency = dependency(shared);
        assertThat(dependency.get("applicability")).isEqualTo("COMMON");
        assertThat(dependency.get("sourceInputs")).isEqualTo(List.of(source(OWNER)));
        assertThat(supports(shared)).isEqualTo(List.of(
                sqlSupport(origin, 0, ifCondition(origin, true)),
                sqlSupport(origin, 1, ifCondition(origin, false))));
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void runtimeTableSubstitutionRetainsOnlyIndependentlyKnownReads(@TempDir Path work) throws Exception {
        var fixture = new MyBatisJava420Fixture(work);
        fixture.java(OWNER, """
                package mapper;
                import library.Providers;
                import org.apache.ibatis.annotations.*;
                public interface Orders {
                    @SelectProvider(type = Providers.class, method = "lookup")
                    int lookup(@Param("relation") String relation);
                }
                """);
        fixture.java(PROVIDERS, """
                package library;
                public class Providers {
                    public static String lookup() {
                        return "SELECT a.id FROM fixed_orders a JOIN ${relation} b ON b.id = a.id";
                    }
                }
                """);
        var compiled = fixture.compile();
        compiled.accepted();
        assertThat(render(compiled, "lookup", null, Map.of("relation", "customer.live_orders")))
                .isEqualTo(new Rendered("SELECT a.id FROM fixed_orders a JOIN customer.live_orders b ON b.id = a.id",
                        SqlCommandType.SELECT, false, List.of(), null));

        Run run = fixture.index();
        String lookup = statement(OWNER, "lookup");
        String fixed = table("FIXED_ORDERS");
        run.assertArtifacts(lookup, fixed);
        var artifact = run.artifact(lookup);
        assertCoverage(artifact, "INCOMPLETE", "unknown_substitution");
        assertThat(detail(artifact).get("providerType")).isEqualTo(PROVIDERS);
        assertThat(detail(artifact).get("providerMethod")).isEqualTo("lookup");
        assertThat(run.links()).extracting(Link::sourceId, Link::type, Link::targetId)
                .containsExactly(tuple(lookup, "reads", fixed));
        var origin = Origin.line(PROVIDERS, 4);
        var unresolved = new LinkedHashMap<>(origin.fields());
        unresolved.putAll(Map.of("kind", "unresolved", "branch", 0,
                "reason", "unknown_substitution", "detail", "unresolved_value"));
        assertDependency(link(run, lookup, "reads", fixed), origin,
                List.of(source(OWNER)), "UNKNOWN", 0, List.of(unresolved));
        run.assertDiagnostics("mybatis.dynamic_sql_unresolved", lookup, source(OWNER), "unknown_substitution");
        assertThat(run.diagnostics().getFirst().details()).containsEntry("targetEmitted", true);
    }

    private static void assertKey(Link link, Origin origin, String applicability, int variant,
            Map<String, Object> condition) {
        assertThat(dependency(link).get("applicability")).isEqualTo(applicability);
        var expected = new LinkedHashMap<>(sqlSupport(origin, variant, condition));
        expected.put("keyOrder", "BEFORE");
        assertThat(supports(link)).isEqualTo(List.of(expected));
        origin.assertEvidence(link.evidence(), Confidence.INFERRED);
    }

    private static Map<?, ?> dependency(Link link) {
        return (Map<?, ?>) link.fields().get("mybatis.analysis");
    }

    private static List<?> supports(Link link) {
        return (List<?>) dependency(link).get("support");
    }

    private static Map<String, Object> sqlSupport(Origin origin, int variant, Map<String, Object> condition) {
        return Map.of("provenance", "JSQLPARSER", "confidence", "INFERRED", "variant", variant,
                "conditions", List.of(condition), "evidence", origin.fields());
    }

    private static Map<String, Object> ifCondition(Origin origin, boolean outcome) {
        var result = new LinkedHashMap<>(origin.fields());
        result.putAll(Map.of("kind", "if", "branch", 0, "outcome", outcome));
        return result;
    }

    private static void assertProvider(Run run, String id, String kind, String method, String provider, int line) {
        var artifact = run.artifact(id);
        assertCoverage(artifact, "COMPLETE");
        assertThat(artifact.fields()).containsEntry("statementKind", kind);
        assertThat(detail(artifact).get("providerMethod")).isEqualTo(method);
        assertThat(detail(artifact).get("providerType")).isEqualTo(provider);
        Origin.range(OWNER, line, line + 1).assertEvidence(artifact.evidence(), Confidence.EXACT);
    }

    private static Rendered render(Compilation compilation, String method, String databaseId,
            Map<String, ?> parameters) throws Exception {
        URL[] classes = {compilation.output().toUri().toURL()};
        try (var loader = new URLClassLoader(classes, Configuration.class.getClassLoader())) {
            var configuration = new Configuration();
            configuration.setDatabaseId(databaseId);
            configuration.addMapper(Class.forName(OWNER, false, loader));
            String id = OWNER + "." + method;
            var statement = configuration.getMappedStatement(id);
            var bound = statement.getBoundSql(parameters);
            String keyId = id + SelectKeyGenerator.SELECT_KEY_SUFFIX;
            String keySql = null;
            if (configuration.hasStatement(keyId, false)) {
                assertThat(statement.getKeyGenerator()).isInstanceOf(SelectKeyGenerator.class);
                keySql = normalize(configuration.getMappedStatement(keyId).getBoundSql(parameters).getSql());
            }
            var parameterNames = bound.getParameterMappings().stream().map(mapping -> mapping.getProperty()).toList();
            return new Rendered(normalize(bound.getSql()), statement.getSqlCommandType(),
                    statement.isDirtySelect(), parameterNames, keySql);
        }
    }

    private static String normalize(String sql) {
        return sql.strip().replaceAll("\\s+", " ");
    }

    private record Rendered(String sql, SqlCommandType type, boolean dirtySelect, List<String> parameters, String keySql) {}
}
