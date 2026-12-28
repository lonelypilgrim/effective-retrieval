package io.effective.retrieval.tests.incremental;

import static io.effective.retrieval.tests.incremental.IncrementalOracleHarness.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Sequential
class NestedReceiverIncrementalTest {
    private static final String CALLER = "java.method:p.Outer.Middle.Inner#run()";
    @TempDir Path work;
    private final List<RetrievalPlugin> plugins = List.of(new JavaSourceRetrievalPlugin());

    private Path source(Path root, String name, String text) throws IOException {
        var path = root.resolve("src/main/java/" + name + ".java");
        Files.createDirectories(path.getParent());
        return Files.writeString(path, text);
    }

    private void assertTarget(IndexCapture capture, String type) {
        assertThat(capture.linksByKey().values())
                .filteredOn(link -> link.type().equals("calls") && link.sourceId().equals(CALLER))
                .singleElement().satisfies(link -> {
                    assertThat(link.targetId()).isEqualTo("java.method:api." + type + "#pay()");
                    assertThat(link.evidence()).hasSize(1);
                    assertThat(link.fields()).containsEntry("targetResolution", "must");
                });
    }

    private void compare(Path root, String stage, String target) throws Exception {
        var manifest = index(root, plugins);
        assertThat(runType(manifest)).as(stage).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(manifest.diagnostics()).noneMatch(d -> d.code().equals("index.bounded_relink_fallback")
                || d.code().equals("index.bounded_relink_disabled"));
        var warm = capture(root);
        var clean = Files.createDirectories(work.resolve(stage).resolve("proj"));
        copyTreeExcludingWorkspace(root, clean);
        index(clean, plugins);
        var rebuilt = capture(clean);
        assertTarget(rebuilt, target);
        assertTarget(warm, target);
        assertThat(warm.linksByKey()).as(stage).isEqualTo(rebuilt.linksByKey());
        assertThat(warm.artifactsById()).as(stage).isEqualTo(rebuilt.artifactsById());
    }

    @Test void unchangedCallerFollowsRetargetThenShadowAdditionAndRemoval() throws Exception {
        Path root = work.resolve("warm/proj");
        source(root, "api/First", "package api; public class First { public void pay() {} }");
        source(root, "api/Second", "package api; public class Second { public void pay() {} }");
        source(root, "base/Base", "package base; import api.First; public class Base { protected First client; }");
        String empty = "package p; class Parent {}";
        source(root, "p/Parent", empty);
        var caller = source(root, "p/Outer", """
                package p;
                class Outer extends base.Base {
                    class Middle extends Parent {
                        class Inner { void run() { client.pay(); } }
                    }
                }
                """);
        String original = Files.readString(caller);
        index(root, plugins);
        assertTarget(capture(root), "First");
        source(root, "base/Base", "package base; import api.First; public class Base { protected api.Second client; }");
        compare(root, "retarget", "Second");
        source(root, "p/Parent", "package p; class Parent { api.First client; }");
        compare(root, "shadow", "First");
        source(root, "p/Parent", empty);
        compare(root, "restore", "Second");
        assertThat(Files.readString(caller)).isEqualTo(original);
    }

    @Test void producerUpgradeReextractsEvenWithoutAFileEdit() throws Exception {
        Path root = work.resolve("upgrade/proj");
        source(root, "api/First", "package api; public class First { public void pay() {} }");
        Path test = root.resolve("src/test/java/p/Outer.java");
        Files.createDirectories(test.getParent());
        Files.writeString(test, """
                package p;
                class Outer {
                    api.First client;
                    @org.junit.jupiter.api.Nested class Inner {
                        @org.junit.jupiter.api.Test void run() { client.pay(); }
                    }
                }
                """);
        var previous = new TestsJunitNoopPlugin();
        var current = java.util.ServiceLoader.load(RetrievalPlugin.class).stream().map(p -> p.get())
                .filter(plugin -> plugin.descriptor().id().equals("tests-junit")).findFirst().orElseThrow();
        assertThat(previous.descriptor().version()).isEqualTo("0.1.0");
        assertThat(current.descriptor().version()).isEqualTo("0.1.1");
        index(root, List.of(new JavaSourceRetrievalPlugin(), previous));
        String id = "test.junit.method:p.Outer.Inner#run";
        assertThat(capture(root).artifactsById()).doesNotContainKey(id);
        var upgrade = index(root, List.of(new JavaSourceRetrievalPlugin(), current));
        assertThat(runType(upgrade)).isNotEqualTo(RunType.NOOP);
        var after = capture(root);
        assertThat(after.artifactsById()).containsKey(id).doesNotContainKey("test.junit.method:p.Outer#run");
        assertThat(after.artifactsById().get(id).fields()).containsEntry("testClass", "p.Outer")
                .containsEntry("declaringType", "p.Outer.Inner");
        assertThat(after.linksByKey().values()).filteredOn(l -> l.type().equals("same_method_as"))
                .singleElement().satisfies(l -> {
                    assertThat(l.sourceId()).isEqualTo(id);
                    assertThat(l.targetId()).isEqualTo("java.method:p.Outer.Inner#run()");
                });
    }
}
