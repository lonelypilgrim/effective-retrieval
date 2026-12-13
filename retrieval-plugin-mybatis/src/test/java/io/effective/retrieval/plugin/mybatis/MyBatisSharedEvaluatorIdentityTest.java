package io.effective.retrieval.plugin.mybatis;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #9 (FR-010): moving the constant evaluator and its bindings out of MyBatis into
 * {@code retrieval-java-parse} changes nothing MyBatis serves. One fixture project exercises every binding
 * path the moved code owns (same-file, qualified cross-file, single and wildcard static imports, inherited
 * interface constants, nested types, an external library constant, an unbound name, a cycle, a forward
 * reference, a text block, char and int concatenation, a wildcard ambiguity, a parameter shadowing a
 * qualifier, and a provider method's constant SQL). Its whole MyBatis inventory — artifacts, links and
 * diagnostics, every component except the generation id — is compared with a capture made by running this
 * same test at the merge base ({@code ae5c54692}, before the move). Run with
 * {@code -Dmybatis517.capture=<file>} to (re)write the capture; that is only legitimate at the merge base.
 */
class MyBatisSharedEvaluatorIdentityTest {
    private static final String GOLDEN = "/mybatis517/shared-evaluator-identity.txt";

    @TempDir
    Path project;

    @Test
    void theWholeMyBatisInventoryIsTheMergeBaseCapture() throws IOException {
        writeFixture();
        String inventory = inventory();
        String capture = System.getProperty("mybatis517.capture");
        if (capture != null) {
            Files.writeString(Path.of(capture), inventory);
            return;
        }
        String golden;
        try (InputStream in = MyBatisSharedEvaluatorIdentityTest.class.getResourceAsStream(GOLDEN)) {
            assertThat(in).as("merge-base capture " + GOLDEN).isNotNull();
            golden = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(inventory).contains("mybatis.statement:").isEqualTo(golden);
    }

    private void writeFixture() throws IOException {
        java("p/Tables.java", """
                package p;
                public interface Tables {
                  String ORDERS = "orders";
                  String SCHEMA = "app";
                  String QUALIFIED = SCHEMA + "." + ORDERS;
                  char SEP = ',';
                  int LIMIT = 10;
                  interface Nested { String LINES = "order_lines"; }
                }
                """);
        java("p/Base.java", """
                package p;
                public interface Base { String AUDIT = "audit_log"; }
                """);
        java("q/More.java", """
                package q;
                public final class More {
                  public static final String ITEMS = "items";
                  public static final String SHARED = "shared_q";
                  static final String HIDDEN = "hidden";
                  private More() {}
                }
                """);
        java("r/Other.java", """
                package r;
                public final class Other {
                  public static final String SHARED = "shared_r";
                  private Other() {}
                }
                """);
        java("p/Cycle.java", """
                package p;
                final class Cycle {
                  static final String A = Cycle.B + "a";
                  static final String B = Cycle.A + "b";
                  private Cycle() {}
                }
                """);
        java("p/OrderMapper.java", """
                package p;
                import static q.More.ITEMS;
                import static q.More.*;
                import static r.Other.*;
                import java.io.File;
                import org.apache.ibatis.annotations.Delete;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.Mapper;
                import org.apache.ibatis.annotations.Param;
                import org.apache.ibatis.annotations.Select;
                import org.apache.ibatis.annotations.SelectProvider;
                import org.apache.ibatis.annotations.Update;
                @Mapper
                public interface OrderMapper extends Base {
                  String COLUMNS = "id" + Tables.SEP + "total";
                  String LOCAL = "local_orders";
                  @Select("SELECT " + COLUMNS + " FROM " + Tables.ORDERS)
                  int sameFileAndQualified();
                  @Select("SELECT id FROM " + Tables.QUALIFIED + " LIMIT " + Tables.LIMIT)
                  int chainedCrossFile();
                  @Select("SELECT id FROM " + ITEMS)
                  int singleStaticImport();
                  @Select("SELECT id FROM " + SHARED)
                  int wildcardAmbiguity();
                  @Select("SELECT id FROM " + AUDIT)
                  int inheritedFromInterface();
                  @Select("SELECT id FROM " + Tables.Nested.LINES)
                  int nestedType();
                  @Select("SELECT id FROM t" + File.separator)
                  int externalLibraryConstant();
                  @Select("SELECT id FROM " + Missing.NAME)
                  int unboundName();
                  @Select("SELECT id FROM " + Cycle.A)
                  int cycle();
                  @Select("SELECT id FROM " + q.More.HIDDEN)
                  int inaccessible();
                  @Select(\"""
                      SELECT id
                      FROM\\s\""" + LOCAL)
                  int textBlock();
                  @Insert({"INSERT INTO " + LOCAL, "SELECT id FROM " + Tables.ORDERS})
                  int arrayElements();
                  @Update("UPDATE " + Tables.ORDERS + " SET total = #{Tables}")
                  int parameterShadowsQualifier(@Param("Tables") int Tables);
                  @Delete("DELETE FROM " + LOCAL + " WHERE id = " + (Tables.LIMIT + 1))
                  int arithmetic();
                  @SelectProvider(type = OrderSql.class, method = "byId")
                  int provider();
                  @SelectProvider(type = OrderSql.class, method = "forward")
                  int forwardReferenceProvider();
                }
                """);
        java("p/OrderSql.java", """
                package p;
                public final class OrderSql {
                  static final String FIRST = SECOND + "x";
                  static final String SECOND = "orders";
                  private OrderSql() {}
                  public static String byId() {
                    return "SELECT id FROM " + Tables.ORDERS + " WHERE id = #{id}";
                  }
                  public static String forward() { return FIRST; }
                }
                """);
    }

    private void java(String file, String contents) throws IOException {
        Path target = project.resolve("src/main/java").resolve(file);
        Files.createDirectories(target.getParent());
        Files.writeString(target, contents);
    }

    private String inventory() {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "default");
        MyBatisRetrievalPlugin plugin = new MyBatisRetrievalPlugin();
        ExtractionContext extraction = new ExtractionContext(profile, ignored -> null);
        List<Artifact> artifacts = new ArrayList<>();
        plugin.artifactExtractors().forEach(extractor -> artifacts.addAll(extractor.extract(project, extraction)));
        LinkContext linking = new LinkContext(profile, ignored -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        linking.setParseRunState(extraction.parseRunState());
        List<Link> links = new ArrayList<>();
        plugin.linkExtractors().forEach(extractor -> links.addAll(extractor.extract(linking)));
        List<Diagnostic> diagnostics = new ArrayList<>(extraction.diagnostics());
        diagnostics.addAll(linking.diagnostics());
        StringBuilder out = new StringBuilder();
        section(out, "artifacts", artifacts);
        section(out, "links", links);
        section(out, "diagnostics", diagnostics);
        return out.toString();
    }

    private static void section(StringBuilder out, String name, List<?> rows) {
        out.append("# ").append(name).append('\n');
        rows.stream().map(MyBatisSharedEvaluatorIdentityTest::canonical).sorted()
                .forEach(row -> out.append(row).append('\n'));
    }

    /** Order-independent text for records, maps, collections and scalars; generation ids are dropped. */
    static String canonical(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Record record) {
            Map<String, String> components = new TreeMap<>();
            for (RecordComponent component : record.getClass().getRecordComponents()) {
                if (component.getName().equals("generationId")) {
                    continue;
                }
                try {
                    components.put(component.getName(), canonical(component.getAccessor().invoke(record)));
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            }
            return record.getClass().getSimpleName() + components;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, String> sorted = new TreeMap<>();
            map.forEach((key, entry) -> sorted.put(String.valueOf(key), canonical(entry)));
            return sorted.toString();
        }
        if (value instanceof Set<?> set) {
            return set.stream().map(MyBatisSharedEvaluatorIdentityTest::canonical).sorted().toList().toString();
        }
        if (value instanceof Collection<?> list) {
            return list.stream().map(MyBatisSharedEvaluatorIdentityTest::canonical).toList().toString();
        }
        if (value instanceof String text) {
            return '"' + text.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"") + '"';
        }
        return String.valueOf(value);
    }
}
