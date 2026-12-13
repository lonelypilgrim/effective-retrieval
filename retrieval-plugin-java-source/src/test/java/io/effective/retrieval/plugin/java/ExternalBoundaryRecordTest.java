package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 — the boundary record's shape, identity and evidence.
 *
 * <p>The field map being EMPTY is asserted directly rather than left implicit. Every candidate field
 * this feature considered was a project-wide aggregate or an order-dependent join, and the producing
 * pass is per-file-safe — so a stored one would be quietly wrong after an incremental re-index while
 * still reading as exact. A test that only checked the fields it expects to find would never notice
 * one being added.
 */
class ExternalBoundaryRecordTest {

    @TempDir
    Path projectRoot;

    /**
     * The union as PRODUCTION assembles it: the extractor's artifacts plus the boundary records, run
     * through the platform's placeholder-shadowing rule. Applying that rule here is not decoration —
     * the producer mints a record for every qualifying name without asking what is in the project,
     * and the union filter is where a name this repository DOES declare is removed. A helper that
     * skipped it would be testing a graph the indexer never builds.
     */
    private List<Artifact> union() {
        return io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing.dropShadowedPlaceholders(
                ExternalBoundaryArtifactFactory.appendTo(
                        new JavaSourceArtifactExtractor().extract(projectRoot), "artifacts-1"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Artifact> records() {
        return union().stream()
                .filter(artifact -> JavaExternalBoundaryFields.KIND.equals(artifact.kind()))
                .toList();
    }

    private Artifact record(String fqn) {
        return records().stream()
                .filter(a -> fqn.equals(a.qualifiedName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no boundary record for " + fqn));
    }

    @Test
    void theRecordIsIdentifiedByItsFullyQualifiedNameAndNothingElse() throws IOException {
        write("src/main/java/com/acme/One.java", """
                package com.acme;
                import org.vendor.Ext;
                public class One implements Ext {}
                """);

        Artifact record = record("org.vendor.Ext");

        assertThat(record.id()).isEqualTo("external.java.type:org.vendor.Ext");
        assertThat(record.kind()).isEqualTo("external.java.type");
        assertThat(record.module()).isEqualTo("root");
        assertThat(record.name()).isEqualTo("Ext");
        assertThat(record.qualifiedName()).isEqualTo("org.vendor.Ext");
        assertThat(record.producer()).isEqualTo("java-source");
        assertThat(record.sourceLocation()).isNull();
        assertThat(record.searchableText()).isEqualTo("org.vendor.Ext Ext");
        assertThat(record.summary()).isEqualTo(JavaExternalBoundaryFields.SUMMARY);
    }

    @Test
    void theFieldMapIsEmptyBecauseEveryCandidateFieldWouldGoStaleOnAnIncrementalRun()
            throws IOException {
        write("src/main/java/com/acme/One.java", """
                package com.acme;
                import org.vendor.Ext;
                public class One implements Ext {}
                """);

        assertThat(record("org.vendor.Ext").fields()).isEmpty();
    }

    @Test
    void oneFqnReferencedFromThreeFilesIsThreeContributionsOneSiteEach() throws IOException {
        // Feature 499: one contribution per (FQN, referencing file), carrying that file's sites only;
        // the platform assembles them into one record (external.java.type is a declared aggregate).
        for (String name : List.of("One", "Two", "Three")) {
            write("src/main/java/com/acme/" + name + ".java", """
                    package com.acme;
                    import org.vendor.Ext;
                    public class %s implements Ext {}
                    """.formatted(name));
        }

        List<Artifact> contributions = records();
        assertThat(contributions).hasSize(3)
                .allSatisfy(c -> assertThat(c.id()).isEqualTo("external.java.type:org.vendor.Ext"));
        assertThat(contributions).extracting(c -> c.evidence().stream()
                        .map(io.effective.retrieval.core.api.model.Evidence::sourcePath).toList())
                .containsExactly(
                        List.of("src/main/java/com/acme/One.java"),
                        List.of("src/main/java/com/acme/Three.java"),
                        List.of("src/main/java/com/acme/Two.java"));
        // The SPI contract: contributions differ in evidence and nothing else.
        Artifact first = contributions.getFirst();
        assertThat(contributions).allSatisfy(c -> assertThat(new Artifact(c.id(), c.kind(), c.module(),
                c.name(), c.qualifiedName(), c.summary(), c.searchableText(), c.sourceLocation(), c.fields(),
                c.producer(), c.generationId(), first.evidence())).isEqualTo(first));
        assertThat(new JavaSourceRetrievalPlugin().crossFileAggregateKinds())
                .containsExactly(JavaExternalBoundaryFields.KIND);
    }

    @Test
    void evidenceIsSortedByPathThenLineSoTheRecordIsIdenticalWhateverOrderReferencesArriveIn()
            throws IOException {
        write("src/main/java/com/acme/Many.java", """
                package com.acme;
                import org.vendor.Ext;
                public class Many {
                    private Ext first;
                    private Ext second;
                    public Ext third() { return null; }
                }
                """);

        List<Integer> lines = record("org.vendor.Ext").evidence().stream()
                .map(io.effective.retrieval.core.api.model.Evidence::lineStart).toList();

        assertThat(lines).isSorted().hasSize(3);
    }

    @Test
    void evidenceIsCappedAtThePlatformMergeBoundSoTheRecordSurvivesAMergeUnchanged()
            throws IOException {
        StringBuilder members = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            members.append("    private Ext field").append(i).append(";\n");
        }
        write("src/main/java/com/acme/Wide.java", """
                package com.acme;
                import org.vendor.Ext;
                public class Wide {
                %s}
                """.formatted(members));

        assertThat(record("org.vendor.Ext").evidence())
                .hasSize(JavaExternalBoundaryFields.EVIDENCE_CAP);
        assertThat(JavaExternalBoundaryFields.EVIDENCE_CAP).isEqualTo(8);
    }

    @Test
    void everyEvidenceRecordSaysTheTypeIsDeclaredElsewhereAndNamesARealFile() throws IOException {
        write("src/main/java/com/acme/One.java", """
                package com.acme;
                import org.vendor.Ext;
                public class One implements Ext {}
                """);

        assertThat(record("org.vendor.Ext").evidence()).allSatisfy(evidence -> {
            assertThat(evidence.producer()).isEqualTo("java-source");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/One.java");
            assertThat(evidence.lineStart()).isGreaterThanOrEqualTo(1);
            assertThat(evidence.reason()).contains("referenced by com.acme.One")
                    .contains("declared outside this repository");
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        });
    }

    @Test
    void aTypeDeclaredInTheTreeNeverGetsABoundaryRecord() throws IOException {
        write("src/main/java/com/acme/Contract.java", """
                package com.acme;
                public interface Contract {}
                """);
        write("src/main/java/com/other/Impl.java", """
                package com.other;
                import com.acme.Contract;
                public class Impl implements Contract {}
                """);

        assertThat(records()).isEmpty();
    }

    @Test
    void aReservedPlatformNameNeverGetsABoundaryRecord() throws IOException {
        write("src/main/java/com/acme/Bag.java", """
                package com.acme;
                import java.io.Serializable;
                public class Bag implements Serializable {
                    private java.util.List<String> items;
                }
                """);

        assertThat(records()).isEmpty();
    }

    @Test
    void recordsAreOrderedByQualifiedNameSoTwoRunsProduceTheSameList() throws IOException {
        write("src/main/java/com/acme/Three.java", """
                package com.acme;
                import org.zeta.Zed;
                import org.alpha.Ace;
                import org.mid.Mid;
                public class Three implements Ace, Mid, Zed {}
                """);

        assertThat(records()).extracting(Artifact::qualifiedName)
                .containsExactly("org.alpha.Ace", "org.mid.Mid", "org.zeta.Zed");
    }
}
