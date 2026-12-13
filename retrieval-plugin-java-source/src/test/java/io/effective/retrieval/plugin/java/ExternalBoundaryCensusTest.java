package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 — the census pinned to the production cut, over a fixture rather than a corpus.
 *
 * <p>The census is evidence, and evidence that only runs when someone points it at nine checkouts is
 * evidence nobody re-checks. These cases run in every build and fail the moment the instrument stops
 * measuring what production does.
 */
class ExternalBoundaryCensusTest {

    @TempDir
    Path projectRoot;

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Artifact> artifacts() {
        return new JavaSourceArtifactExtractor().extract(projectRoot);
    }

    private void writeMixedFixture() throws IOException {
        write("src/main/java/com/acme/One.java", """
                package com.acme;
                import org.vendor.Ext;
                public class One implements Ext {}
                """);
        write("src/main/java/com/acme/Two.java", """
                package com.acme;
                import org.vendor.Ext;
                public class Two implements Ext {
                    private Ext held;
                }
                """);
        write("src/main/java/com/acme/Three.java", """
                package com.acme;
                import org.vendor.Solo;
                public class Three {
                    private Solo only;
                }
                """);
        write("src/main/java/com/acme/Local.java", """
                package com.acme;
                import java.io.Serializable;
                public class Local implements Serializable {
                    private Unqualified undecidable;
                }
                """);
    }

    @Test
    void theCensusCountsExactlyWhatTheProductionReaderProduces() throws IOException {
        writeMixedFixture();
        List<Artifact> artifacts = artifacts();

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts);

        assertThat(report.referencesTotal())
                .isEqualTo(ExternalTypeReferences.from(artifacts).references().size());
    }

    @Test
    void fanInIsPerDistinctFqnAndCountsEveryMintingReference() throws IOException {
        writeMixedFixture();

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts());

        // org.vendor.Ext: One's implements, Two's implements, Two's field  = 3
        // org.vendor.Solo: Three's field                                   = 1
        assertThat(report.distinctExternalFqns()).isEqualTo(2);
        assertThat(report.maxFanIn()).isEqualTo(3);
        assertThat(report.topFanIn()).first()
                .satisfies(entry -> {
                    assertThat(entry.fqn()).isEqualTo("org.vendor.Ext");
                    assertThat(entry.references()).isEqualTo(3);
                    // Two distinct declaring types, so TWO edges from three references — the number
                    // that decides hub risk, and the one that would be overstated by 50% here if the
                    // report published reference counts alone.
                    assertThat(entry.edgeDegree()).isEqualTo(2);
                });
        assertThat(report.maxEdgeDegree()).isEqualTo(2);
    }

    @Test
    void arityCountsDistinctInTreeSubtypesAndNotUsageReferences() throws IOException {
        writeMixedFixture();

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts());

        // Ext has two implementors; Solo has none and is reached only through a field type.
        assertThat(report.arityBuckets()).containsEntry(">=2", 1).containsEntry("0", 1)
                .containsEntry("1", 0);
    }

    @Test
    void theReservedNamespaceIsCountedAsAnOutcomeAndNeverAsAnExternalFqn() throws IOException {
        writeMixedFixture();

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts());

        assertThat(report.byOutcome())
                .containsEntry(JavaExternalBoundaryFields.RESERVED_JAVA_NAMESPACE, 1);
        assertThat(report.topFanIn()).extracting(ExternalBoundaryCensus.FanIn::fqn)
                .doesNotContain("java.io.Serializable");
    }

    @Test
    void everyReferenceLandsInExactlyOneBucketSoThePopulationIsTotal() throws IOException {
        writeMixedFixture();

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts());

        int bucketed = report.byOutcome().values().stream().mapToInt(Integer::intValue).sum();
        assertThat(bucketed).isEqualTo(report.referencesTotal());
        assertThat(report.byPosition().values().stream().mapToInt(Integer::intValue).sum())
                .isEqualTo(report.referencesTotal());
        assertThat(report.byChannel().values().stream().mapToInt(Integer::intValue).sum())
                .isEqualTo(report.referencesTotal());
        assertThat(report.byOutcome().keySet()).isSubsetOf(JavaExternalBoundaryFields.OUTCOMES);
    }

    @Test
    void anUnqualifiableBareNameIsCountedRatherThanDropped() throws IOException {
        writeMixedFixture();

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts());

        assertThat(report.byOutcome())
                .containsEntry(JavaExternalBoundaryFields.BARE_NAME_UNDECIDABLE, 1);
    }

    @Test
    void theUpperCaseInitialTallyCountsOnlyReferencesArmBWouldOtherwiseHaveMinted() throws IOException {
        write("src/main/java/com/acme/Dotted.java", """
                package com.acme;
                public class Dotted {
                    private Outer.Inner member;
                    private lower.pkg.Type canonical;
                }
                """);

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts());

        // `Outer.Inner` is refused solely on the case condition; `lower.pkg.Type` mints, so it is not
        // a refusal at all and must not appear in the tally.
        assertThat(report.upperCaseInitialRefusals()).isEqualTo(1);
        assertThat(report.byOutcome())
                .containsEntry(JavaExternalBoundaryFields.CANONICAL_NAME, 1);
    }

    /**
     * The guard that the first real run of this census needed and did not have: pointed at a tree
     * whose source roots it could not discover, it produced a full report of zeros and exited green.
     */
    @Test
    void aCorpusThatYieldsNoTypesIsRefusedRatherThanReportedAsZeros() throws IOException {
        Path empty = projectRoot.resolve("nothing-here");
        Files.createDirectories(empty);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> ExternalBoundaryCensus.over("empty", empty))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("false zero");
    }

    @Test
    void multiModuleSourceRootsAreDiscoveredRatherThanAssumed() throws IOException {
        // The shape every corpus in the set actually has, and the one the extractor's no-profile
        // fallback misses: sources under `<module>/src/main/java`, not under the root's own.
        write("moduleA/src/main/java/com/acme/Held.java", """
                package com.acme;
                import org.vendor.Ext;
                public class Held implements Ext {}
                """);

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("multi", projectRoot);

        assertThat(report.typeArtifacts()).isEqualTo(1);
        assertThat(report.distinctExternalFqns()).isEqualTo(1);
    }

    /**
     * The census's own totality check ("every reference lands in exactly one bucket") stays green if
     * references move BETWEEN buckets, so it cannot notice in-project resolutions being re-labelled
     * as refusals. This pins the resolved bucket by value.
     */
    @Test
    void aNameThisRepositoryDeclaresIsReportedAsShadowedRatherThanAsAnExternalFqn()
            throws IOException {
        write("src/main/java/p/q/Contract.java", """
                package p.q;
                public interface Contract {}
                """);
        write("src/main/java/com/acme/Impl.java", """
                package com.acme;
                import p.q.Contract;
                public class Impl implements Contract {}
                """);

        ExternalBoundaryCensus.Report report = ExternalBoundaryCensus.over("fixture", artifacts());

        // The reference qualifies (an explicit import), the union rule removes it, and the census
        // reports BOTH facts. Reporting only the first would publish an external-FQN count the graph
        // does not carry, which is the disagreement SC-002 exists to forbid.
        assertThat(report.shadowedByInTreeDeclaration()).isEqualTo(1);
        assertThat(report.distinctExternalFqns()).isZero();
    }

    /**
     * The census and the graph must agree about which names survived, and the same-producer conjunct
     * is where they nearly did not. On CXF a Spring bean declared in XML carries the qualified name
     * of the external class it instantiates; the census (java-source only) reported
     * `javax.xml.namespace.QName` as an external FQN with 694 edges while the real multi-plugin index
     * had dropped it. Asserting the census shares the platform predicate is what keeps SC-002 from
     * being a claim.
     */
    @Test
    void theCensusSharesThePlatformPredicateIncludingItsSameProducerConjunct() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                import org.vendor.Ext;
                public class Holder {
                    private Ext held;
                }
                """);
        List<Artifact> javaOnly = artifacts();
        List<Artifact> withAnotherProducersArtifact = new java.util.ArrayList<>(javaOnly);
        withAnotherProducersArtifact.add(new io.effective.retrieval.core.api.model.Artifact(
                "spring.bean:extBean", "spring.bean", "root", "extBean", "org.vendor.Ext",
                "a bean", "", "beans.xml", java.util.Map.of(), "spring-beans", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("spring-beans",
                        "beans.xml", 1, 1, "", "r",
                        io.effective.retrieval.core.api.model.Confidence.EXACT,
                        io.effective.retrieval.core.api.model.EvidencePrecision.FILE_LEVEL))));

        assertThat(ExternalBoundaryCensus.over("fixture", javaOnly).distinctExternalFqns())
                .isEqualTo(1);
        assertThat(ExternalBoundaryCensus.over("fixture", withAnotherProducersArtifact)
                .distinctExternalFqns())
                .describedAs("another producer's artifact of the same name is not a declaration of it")
                .isEqualTo(1);
    }
}
