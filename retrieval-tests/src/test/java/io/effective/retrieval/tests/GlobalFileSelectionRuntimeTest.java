package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 098 (SC-001 / FR-002 / FR-003) — end-to-end proof that a project-wide {@code exclude}
 * keeps junk out of the index across EVERY file-walking plugin: with {@code exclude:["**}{@code
 * /excluded/**"]} no artifact is produced from any path under an {@code excluded/} directory, while
 * the same file types under normal roots are indexed unchanged. Runs the real
 * {@code ServiceLoader<RetrievalPlugin>} set through {@link IndexingCoordinator}.
 */
class GlobalFileSelectionRuntimeTest {

    @TempDir
    Path projectRoot;

    /** Writes one "kept" + one "excluded/" copy of each covered plugin's file type. */
    private void writeMixedLayout() throws IOException {
        // java-source (class) — "excluded" is NOT a hardcoded generated dir, so only the FileSelector
        // can keep the excluded copy out (proves the global filter, not a pre-existing per-plugin skip).
        write("src/main/java/com/acme/KeepService.java",
                "package com.acme;\npublic class KeepService {\n  public void run() {}\n}\n");
        write("src/main/java/com/acme/excluded/DropService.java",
                "package com.acme.excluded;\npublic class DropService {\n  public void run() {}\n}\n");
        // properties
        write("src/main/resources/keep.properties", "keep.timeout=30\n");
        write("src/main/resources/excluded/drop.properties", "drop.timeout=99\n");
        // struts-xml
        write("src/main/resources/struts.xml", strutsXml("/keep"));
        write("src/main/resources/excluded/struts.xml", strutsXml("/drop"));
        // mybatis mapper
        write("src/main/resources/KeepMapper.xml", mapperXml("KeepMapper"));
        write("src/main/resources/excluded/DropMapper.xml", mapperXml("DropMapper"));
        // freemarker
        write("webapp/WEB-INF/templates/keep.ftl", "<#macro keep></#macro>\n");
        write("webapp/WEB-INF/templates/excluded/drop.ftl", "<#macro drop></#macro>\n");
        // tests-junit
        write("src/test/java/com/acme/KeepTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class KeepTest {\n  @Test void keep() {}\n}\n");
        write("src/test/java/com/acme/excluded/DropTest.java",
                "package com.acme.excluded;\nimport org.junit.jupiter.api.Test;\n"
                        + "class DropTest {\n  @Test void drop() {}\n}\n");
    }

    @Test
    void excludeKeepsEveryPluginsExcludedFilesOutOfTheIndex() throws IOException {
        writeMixedLayout();
        write("retrieval-profile.yml", "exclude:\n  - \"**/excluded/**\"\n");

        GraphSnapshot snapshot = index();

        // SC-001: no artifact (sourceLocation OR any evidence sourcePath) comes from an excluded/ path.
        assertThat(allSourcePaths(snapshot))
                .isNotEmpty()
                .noneMatch(path -> path.contains("excluded/"));

        // The non-excluded counterparts are still indexed (the filter is surgical, not total).
        assertThat(allSourcePaths(snapshot)).anyMatch(path -> path.contains("KeepService.java"));
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .anyMatch(id -> id.contains("com.acme.KeepService"))
                .anyMatch(id -> id.contains("keep.timeout"));
    }

    @Test
    void noProfileIndexesExcludedPathsProvingTheFilterIsTheCause() throws IOException {
        // Back-compat (FR-004): with no profile, the same files ARE indexed from excluded/ — proving
        // it is the FileSelector (not some other skip) that removes them in the exclude case above.
        writeMixedLayout();

        GraphSnapshot snapshot = index();

        assertThat(allSourcePaths(snapshot)).anyMatch(path -> path.contains("excluded/"));
    }

    @Test
    void includeAllowListRestrictsIndexingToMatchingFiles() throws IOException {
        writeMixedLayout();
        // Only .properties files pass the allow-list; java/xml/ftl are skipped even under normal roots.
        write("retrieval-profile.yml", "include:\n  - \"**/*.properties\"\n");

        GraphSnapshot snapshot = index();

        assertThat(allSourcePaths(snapshot))
                .isNotEmpty()
                .allMatch(path -> path.endsWith(".properties"));
        // ...and the excluded/ properties copy still drops out (include matched, but it is under excluded/?
        // no exclude here, so it IS indexed) — assert the kept property is present.
        assertThat(snapshot.artifacts()).extracting(Artifact::id).anyMatch(id -> id.contains("keep.timeout"));
    }

    @Test
    void selectionAndResolvedRootsAreDeterministicAcrossReindex() throws IOException {
        writeMixedLayout();
        write("retrieval-profile.yml", "exclude:\n  - \"**/excluded/**\"\n");

        IndexingManifest first = indexManifest();
        List<String> firstPaths = allSourcePaths(
                new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)));
        java.util.Collections.sort(firstPaths);

        IndexingManifest second = indexManifest();
        List<String> secondPaths = allSourcePaths(
                new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)));
        java.util.Collections.sort(secondPaths);

        // FR-007 / SC-005: identical selection decisions and resolved roots across re-index.
        assertThat(secondPaths).isEqualTo(firstPaths);
        assertThat(second.profileRoots()).isEqualTo(first.profileRoots());
        assertThat(second.rootOriginCounts()).isEqualTo(first.rootOriginCounts());
    }

    @Test
    void filesExcludedDiagnosticIsEmittedOncePerRun() throws IOException {
        writeMixedLayout();
        write("retrieval-profile.yml", "exclude:\n  - \"**/excluded/**\"\n");

        IndexingManifest manifest = indexManifest();

        assertThat(manifest.diagnostics())
                .filteredOn(d -> d.code().equals("profile.files_excluded"))
                .singleElement()
                .satisfies(d -> assertThat(d.severity().name()).isEqualTo("INFO"));
    }

    private GraphSnapshot index() {
        indexManifest();
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private IndexingManifest indexManifest() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private static List<String> allSourcePaths(GraphSnapshot snapshot) {
        return java.util.stream.StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .flatMap(artifact -> java.util.stream.Stream.concat(
                        java.util.stream.Stream.of(artifact.sourceLocation()),
                        artifact.evidence().stream().map(Evidence::sourcePath)))
                .filter(path -> path != null && !path.isBlank())
                .map(path -> path.replace('\\', '/'))
                .collect(Collectors.toList());
    }

    private static String strutsXml(String path) {
        return "<!DOCTYPE struts-config PUBLIC \"-//Apache Software Foundation//DTD Struts Configuration 1.3//EN\""
                + " \"http://struts.apache.org/dtds/struts-config_1_3.dtd\">\n"
                + "<struts-config>\n  <action-mappings>\n"
                + "    <action path=\"" + path + "\" type=\"com.acme.KeepAction\"/>\n"
                + "  </action-mappings>\n</struts-config>\n";
    }

    private static String mapperXml(String namespace) {
        return "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
                + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                + "<mapper namespace=\"" + namespace + "\">\n"
                + "  <select id=\"find\" resultType=\"map\">SELECT 1</select>\n</mapper>\n";
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
