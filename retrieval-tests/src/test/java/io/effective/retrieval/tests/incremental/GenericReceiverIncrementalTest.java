package io.effective.retrieval.tests.incremental;

import static io.effective.retrieval.tests.incremental.IncrementalOracleHarness.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Sequential
class GenericReceiverIncrementalTest {
    private static final String BASE = "package p; public class Base<M,E> { protected M mapper; }";
    private static final String MID = "package p; import api.Port; class Mid<X> extends Base<Port,X> {}";
    private static final String PORT = "package api; public class Port { public void save() {} }";
    private static final String CHILD = """
            package p;
            class Child extends Mid<Row> {
                void run() {
                    mapper.save();
                    this.mapper.save();
                }
            }
            """;
    private final List<RetrievalPlugin> plugins = List.of(new JavaSourceRetrievalPlugin());
    @TempDir Path work;
    private Path root;
    private List<LinkView> sibling;

    private Path source(String name, String text) throws IOException {
        Path file = root.resolve("src/main/java/" + name + ".java");
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    @BeforeEach void baseline() throws Exception {
        root = work.resolve("warm/proj");
        source("api/Port", PORT);
        source("api/Entity", "package api; public class Entity {}");
        source("other/Port", PORT.replace("package api", "package other"));
        source("p/Base", BASE);
        source("p/Mid", MID);
        source("p/M", "package p; class M { void save() {} }");
        source("p/Row", "package p; class Row { void save() {} }");
        source("p/Port", "package p; class Placeholder {}");
        source("p/Child", CHILD);
        source("p/Sibling", CHILD.replace("Child extends Mid<Row>", "Sibling extends Base<Row,Row>"));
        index(root, plugins);
        var initial = capture(root);
        sibling = calls(initial, "Sibling");
        check(initial, "Child", "api.Port");
        check(initial, "Sibling", "p.Row");
    }

    private List<LinkView> calls(IndexCapture capture, String owner) {
        return capture.linksByKey().values().stream()
                .filter(l -> l.type().equals("calls") && l.sourceId().equals("java.method:p." + owner + "#run()"))
                .toList();
    }

    private void check(IndexCapture capture, String caller, String expected) {
        var links = calls(capture, caller);
        if (expected == null) {
            assertThat(links).as(caller).isEmpty();
            return;
        }
        assertThat(links).as(caller).singleElement().satisfies(l -> {
            assertThat(l.targetId()).isEqualTo("java.method:" + expected + "#save()");
            assertThat(l.fields()).containsEntry("targetResolution", "must")
                    .containsEntry("invocationForm", "direct");
            var prefix = "java-source|src/main/java/p/" + caller + ".java|";
            assertThat(l.evidence()).hasSize(2);
            assertThat(l.evidence().get(0)).startsWith(prefix + "4|4|mapper.save()");
            assertThat(l.evidence().get(1)).startsWith(prefix + "5|5|this.mapper.save()");
        });
    }

    private void compare(String stage, String target) throws Exception {
        compare(stage, target, "p.Row");
    }

    private void compare(String stage, String target, String siblingTarget) throws Exception {
        var manifest = index(root, plugins);
        assertThat(runType(manifest)).as("%s %s", stage, manifest.diagnostics()).isEqualTo(RunType.INCREMENTAL_REINDEX);
        var fallback = manifest.diagnostics().stream().filter(d -> d.code().equals("index.bounded_relink_fallback")
                || d.code().equals("index.bounded_relink_disabled")).map(d -> d.message()).toList();
        assertThat(fallback).as(stage).isEqualTo(List.of("homonym", "newPort").contains(stage)
                ? List.of("Bounded re-link fell back to re-link-all: colliding_added_simple_name.") : List.of());
        var warm = capture(root);
        Path clean = Files.createDirectories(work.resolve(stage).resolve("proj"));
        copyTreeExcludingWorkspace(root, clean);
        index(clean, plugins);
        var rebuilt = capture(clean);
        check(rebuilt, "Child", target);
        check(warm, "Child", target);
        check(warm, "Sibling", siblingTarget);
        if (siblingTarget != null) assertThat(calls(warm, "Sibling")).as(stage).isEqualTo(sibling);
        assertThat(warm.linksByKey()).as(stage).isEqualTo(rebuilt.linksByKey());
        assertThat(warm.artifactsById()).as(stage).isEqualTo(rebuilt.artifactsById());
    }

    @Test void isolatedBindingImportAndCompetingNames() throws Exception {
        source("p/Child", CHILD.replace("Mid<Row>", "Base<Row,Row>"));
        compare("isolated", "p.Row");
        source("p/Child", CHILD);
        compare("forward", "api.Port");
        source("p/Mid", MID.replace("api.Port", "other.Port"));
        compare("import", "other.Port");
        source("p/Mid", MID.replace("Port,X", "X,Port"));
        compare("slots", "p.Row");
        source("p/Mid", MID);
        compare("original", "api.Port");
        source("p/Port", PORT.replace("package api", "package p"));
        compare("homonym", "api.Port");
        source("p/Mid", MID.replace("import api.Port;", ""));
        compare("local", "p.Port");
        source("p/Mid", MID.replace("import api.Port;", "import api.Port; import other.Port;"));
        compare("ambiguous", null);
        source("p/Mid", MID.replace("import api.Port;", "import other.Port;"));
        compare("unique", "other.Port");
        assertThat(Files.readString(root.resolve("src/main/java/p/Child.java"))).isEqualTo(CHILD);
    }

    @Test void changedFormalOrderBoundsAndFieldMetadata() throws Exception {
        source("p/Base", BASE.replace("<M,E>", "<E,M>"));
        compare("reorder", "p.Row");
        source("p/Base", BASE.replace("M mapper", "E mapper"));
        compare("fieldType", "p.Row");
        source("p/Base", BASE);
        compare("reset", "api.Port");
        source("p/Base", BASE.replace("M,E", "M extends Row,E"));
        compare("bound", null, null);
        source("p/Base", BASE);
        compare("unbound", "api.Port");
        source("p/Base", BASE.replace("protected", "private"));
        compare("private", null, null);
        source("p/Base", BASE.replace("protected", "public"));
        compare("public", "api.Port");
        source("p/Base", BASE.replace("protected", "public static"));
        compare("static", null, null);
        source("p/Base", BASE.replace("protected", ""));
        compare("package", "api.Port");
        source("p/Mid", MID.replace("{}", "{ private Missing mapper; }"));
        compare("hidden", null);
        source("p/Mid", MID);
        compare("exposed", "api.Port");
    }

    @Test void negativeParentFieldAndArgumentLookupsBecomePositive() throws Exception {
        source("p/Base", "package p; class RemovedBase {}");
        compare("noBase", null, null);
        source("p/Base", BASE.replace("protected M mapper;", ""));
        compare("noField", null, null);
        source("p/Base", BASE);
        compare("newField", "api.Port");
        source("api/Port", "package api; class RemovedPort {}");
        compare("noPort", null);
        source("api/Port", PORT);
        compare("newPort", "api.Port");
        source("p/Mid", "package p; class RemovedMid {}");
        compare("noMid", null);
        source("p/Mid", MID);
        compare("newMid", "api.Port");
    }

    @Test void targetBucketTracksMissVisibilityAndOverloads() throws Exception {
        source("api/Port", "package api; public class Port {}");
        compare("absent", null);
        source("api/Port", PORT);
        compare("added", "api.Port");
        source("api/Port", PORT.replace("public void", "private void"));
        compare("private", null);
        source("api/Port", PORT);
        compare("public", "api.Port");
        source("api/Port", PORT.replace("public void", "public static void"));
        compare("static", null);
        source("api/Port", PORT.replace("public void", "public void save(int n) {} public void"));
        compare("overload", null);
        source("api/Port", PORT);
        compare("unique", "api.Port");
    }
}
