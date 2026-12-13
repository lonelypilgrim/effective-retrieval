package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.ArtifactView;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 467 (TQ-003, index half; FR-006 mechanism): through the real coordinator and every plugin
 * the distribution registers, code files whose name or directory says "secret" are indexed, the
 * protected configuration and key material are not, and a file the old predicate kept out of the
 * cache is picked up by the next unchanged-tree-style run instead of being lost to a NOOP.
 */
class SecretNamedSourceIndexingTest {

    private static final String SHARED_CONSUMER_SECRET = "src/main/java/com/acme/auth/SharedConsumerSecret.java";
    private static final String AUDIT_TEMPLATE = "src/main/resources/templates/secret/SecretAuditLog.ftl";
    private static final List<String> PROTECTED = List.of(
            "src/main/resources/application-secret.properties",
            "config/secrets.yml",
            "certs/server.pem",
            ".env");

    @TempDir
    Path work;

    @Test
    void secretNamedSourceFilesAreIndexed() throws IOException {
        Path root = fixture("proj", true);

        IncrementalOracleHarness.index(root, plugins());

        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKeys(
                "java.class:com.acme.App",
                "java.class:com.acme.secret.Holder",
                "java.class:com.acme.auth.SharedConsumerSecret",
                "ftl.template:" + AUDIT_TEMPLATE);
    }

    @Test
    void secretNamedConfigAndKeyMaterialStaySkipped() throws IOException {
        Path root = fixture("proj", true);

        IncrementalOracleHarness.index(root, plugins());

        IndexCapture capture = IncrementalOracleHarness.capture(root);
        assertThat(capture.artifactsById()).containsKey("java.class:com.acme.App");
        assertThat(capture.artifactsById().values())
                .extracting(ArtifactView::sourceLocation)
                .filteredOn(Objects::nonNull)
                .doesNotContainAnyElementsOf(PROTECTED);
    }

    @Test
    void fileAbsentFromCacheButInTreeIsIndexedOnNextRun() throws IOException {
        Path root = fixture("proj", false);
        IndexingManifest first = IncrementalOracleHarness.index(root, plugins());
        assertThat(IncrementalOracleHarness.capture(root).artifactsById())
                .doesNotContainKey("java.class:com.acme.auth.SharedConsumerSecret");

        writeSharedConsumerSecret(root);
        IndexingManifest second = IncrementalOracleHarness.index(root, plugins());

        assertThat(second.diagnostics()).noneMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        assertThat(second.generationId()).isNotEqualTo(first.generationId());
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(NestedPluginRootsRuntimeTest.fallbackReason(second)).isEqualTo("unsupported_edit_class");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).containsKey("java.class:com.acme.auth.SharedConsumerSecret");

        Path fresh = Files.createDirectories(work.resolve("fresh"));
        IncrementalOracleHarness.copyTreeExcludingWorkspace(root, fresh);
        IncrementalOracleHarness.index(fresh, plugins());
        IndexCapture expected = IncrementalOracleHarness.capture(fresh);
        assertThat(after.artifactsById()).isEqualTo(expected.artifactsById());
        assertThat(after.linksByKey()).isEqualTo(expected.linksByKey());
    }

    /** A single-module Maven project holding the US1 code files, the US2 protected files and a neutral class. */
    private Path fixture(String name, boolean withSharedConsumerSecret) throws IOException {
        Path root = Files.createDirectories(work.resolve(name));
        write(root, "pom.xml", NestedPluginRootsRuntimeTest.modulePom("proj"));
        write(root, "src/main/java/com/acme/App.java",
                "package com.acme;\npublic class App { String s = \"needle467\"; }\n");
        write(root, "src/main/java/com/acme/secret/Holder.java",
                "package com.acme.secret;\npublic class Holder { String s = \"needle467\"; }\n");
        if (withSharedConsumerSecret) {
            writeSharedConsumerSecret(root);
        }
        write(root, "src/main/groovy/com/acme/secret/SecretValue.groovy", "def s = 'needle467'\n");
        write(root, AUDIT_TEMPLATE, "<#macro audit>${needle467}</#macro>\n");
        write(root, "src/main/resources/application-secret.properties", "db.password=needle467\n");
        write(root, "config/secrets.yml", "token: needle467\n");
        write(root, "certs/server.pem", "-----BEGIN CERTIFICATE----- needle467\n");
        write(root, ".env", "API_TOKEN=needle467\n");
        return root;
    }

    private static void writeSharedConsumerSecret(Path root) throws IOException {
        write(root, SHARED_CONSUMER_SECRET,
                "package com.acme.auth;\npublic class SharedConsumerSecret { String s = \"needle467\"; }\n");
    }

    private static List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    private static void write(Path root, String relativePath, String content) throws IOException {
        NestedPluginRootsRuntimeTest.write(root, relativePath, content);
    }
}
