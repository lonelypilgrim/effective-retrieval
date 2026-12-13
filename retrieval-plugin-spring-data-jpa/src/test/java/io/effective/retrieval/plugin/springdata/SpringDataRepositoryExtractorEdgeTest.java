package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4 edge cases (FR-002) — the extractor tolerates a malformed Java source with a
 * {@code springdata.parse_failure} diagnostic (never a crash), produces no artifacts for an empty/absent
 * root, and is robust to a non-interface class file. These exercise the bounded-read / safe-parse contract.
 */
class SpringDataRepositoryExtractorEdgeTest {

    @TempDir
    Path projectRoot;

    private SpringDataRepositoryExtractor.Result run() {
        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "artifacts-1");
        return new SpringDataRepositoryExtractor()
                .extractWithDiagnostics(projectRoot, profile, relativePath -> true);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void absentRootsProduceNoArtifactsAndNoCrash() {
        SpringDataRepositoryExtractor.Result result = run();
        assertThat(result.artifacts()).isEmpty();
    }

    @Test
    void malformedJavaEmitsParseFailureDiagnosticAndNoCrash() throws Exception {
        write("src/main/java/com/x/Broken.java",
                "package com.x;\npublic interface Broken extends { this is not valid java <<<\n");
        SpringDataRepositoryExtractor.Result result = run();
        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics())
                .anyMatch(d -> SpringDataDiagnosticCodes.PARSE_FAILURE.equals(d.code()));
    }

    @Test
    void parseFailureDiagnosticCarriesTheProducerAndPath() throws Exception {
        write("src/main/java/com/x/Broken.java", "package com.x;\ninterface Broken extends <<<\n");
        Diagnostic diagnostic = run().diagnostics().stream()
                .filter(d -> SpringDataDiagnosticCodes.PARSE_FAILURE.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(diagnostic.producer()).isEqualTo("spring-data-jpa");
        assertThat(diagnostic.details().get("path")).isEqualTo("src/main/java/com/x/Broken.java");
    }

    @Test
    void aPlainClassFileProducesNoRepositoryArtifact() throws Exception {
        write("src/main/java/com/x/PlainClass.java",
                "package com.x;\npublic class PlainClass { public void run() {} }\n");
        assertThat(run().artifacts()).isEmpty();
    }

    @Test
    void anInterfaceThatIsNotARepositoryProducesNoArtifact() throws Exception {
        write("src/main/java/com/x/NotARepo.java",
                "package com.x;\npublic interface NotARepo { String name(); }\n");
        assertThat(run().artifacts()).isEmpty();
    }

    @Test
    void aFileExceedingTheSizeCapEmitsFileTooLargeDiagnosticAndNoArtifact() throws Exception {
        // Finding 4 (T037): the FILE_TOO_LARGE production path (Files.size > MAX_FILE_BYTES = 2 MB) had
        // no test. Write a >cap *Repository.java (a real repo body padded past the cap by a comment) and
        // assert the file_too_large diagnostic, no crash, and NO artifact (the file is never parsed).
        StringBuilder padding = new StringBuilder("// ");
        while (padding.length() < 2_100_000) {
            padding.append("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx");
        }
        write("src/main/java/com/x/HugeRepository.java",
                "package com.x;\nimport org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "import com.x.Huge;\npublic interface HugeRepository extends JpaRepository<Huge,Long> {}\n"
                        + padding + "\n");
        SpringDataRepositoryExtractor.Result result = run();
        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics())
                .anyMatch(d -> SpringDataDiagnosticCodes.FILE_TOO_LARGE.equals(d.code()));
    }

    @Test
    void anInterfaceInTheDefaultPackageMintsWithABarePackagelessFqn() throws Exception {
        // Edge case (b): a repository interface in the DEFAULT package (no package declaration). FQN
        // minting has no package segment; detection still succeeds and the id is the bare simple name
        // (no leading dot, no crash). The entity is also default-package; since the same-package fallback
        // requires a NON-blank declaring package (EntityFqnResolver), a default-package entity is HONESTLY
        // unresolved (entityType="" + entity_unresolved) rather than a guess — the pinned graceful behavior.
        write("src/main/java/Thing.java",
                "import jakarta.persistence.Entity;\n@Entity public class Thing { }\n");
        write("src/main/java/ThingRepository.java",
                "import org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "public interface ThingRepository extends JpaRepository<Thing, Long> {}\n");
        SpringDataRepositoryExtractor.Result result = run();
        Artifact repo = result.artifacts().stream()
                .filter(a -> "springdata.repository".equals(a.kind())).findFirst().orElseThrow();
        assertThat(repo.id()).isEqualTo("springdata.repository:ThingRepository");
        assertThat(repo.qualifiedName()).isEqualTo("ThingRepository");
        assertThat(repo.fields().get("entityType")).isEqualTo("");
        assertThat(repo.fields().get("unresolvedReason")).isEqualTo("springdata.entity_unresolved");
    }

    @Test
    void twoSupertypesWhereOnlyTheSecondIsImportConfirmedDetectsViaTheConfirmedMarker() throws Exception {
        // Edge case (c): the FIRST supertype is a same-simple-name but NON-import-confirmed "Repository"
        // (resolved only to the stereotype annotation FQN, not the data marker), the SECOND is the
        // import-confirmed JpaRepository. Detection must pick the import-CONFIRMED marker (JpaRepository),
        // not the unconfirmed first supertype.
        write("src/main/java/com/x/Mixed.java",
                "package com.x;\nimport jakarta.persistence.Entity;\n@Entity public class Mixed { }\n");
        write("src/main/java/com/x/MixedRepository.java",
                "package com.x;\nimport org.springframework.stereotype.Repository;\n"
                        + "import org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "import com.x.Mixed;\n"
                        + "public interface MixedRepository extends Repository<Mixed, Long>, "
                        + "JpaRepository<Mixed, Long> {}\n");
        SpringDataRepositoryExtractor.Result result = run();
        Artifact repo = result.artifacts().stream()
                .filter(a -> "springdata.repository".equals(a.kind())).findFirst().orElseThrow();
        assertThat(repo.fields().get("markerType"))
                .isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(repo.fields().get("entityType")).isEqualTo("com.x.Mixed");
    }

    @Test
    void whitespaceAndNewlineInsideTypeArgsResolvesTheEntityEndToEnd() throws Exception {
        // Edge case (d): a multi-line/whitespaced type-arg list (`JpaRepository<Order,\n Long>`) must
        // split correctly through the extractor (normalizeType collapses whitespace; the splitter trims).
        write("src/main/java/com/x/Order.java",
                "package com.x;\nimport jakarta.persistence.Entity;\n@Entity public class Order { }\n");
        write("src/main/java/com/x/OrderRepository.java",
                "package com.x;\nimport org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "import com.x.Order;\n"
                        + "public interface OrderRepository extends JpaRepository<Order,\n Long> {}\n");
        SpringDataRepositoryExtractor.Result result = run();
        Artifact repo = result.artifacts().stream()
                .filter(a -> "springdata.repository".equals(a.kind())).findFirst().orElseThrow();
        assertThat(repo.fields().get("entityType")).isEqualTo("com.x.Order");
    }

    @Test
    void aRepositoryUnderAnExcludedPathIsNotParsed() throws Exception {
        write("src/main/java/com/x/FooRepository.java",
                "package com.x;\nimport org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "import com.x.Foo;\npublic interface FooRepository extends JpaRepository<Foo,Long> {}\n");
        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "artifacts-1");
        // An accept predicate that rejects everything → no files parsed → no artifacts.
        List<Artifact> artifacts = new SpringDataRepositoryExtractor()
                .extractWithDiagnostics(projectRoot, profile, relativePath -> false).artifacts();
        assertThat(artifacts).isEmpty();
    }
}
