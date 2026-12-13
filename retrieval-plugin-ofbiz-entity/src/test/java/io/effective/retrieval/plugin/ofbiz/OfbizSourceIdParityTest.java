package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T071 (US3, risk #1 / FR-006 / INV-1) — for the varargs + import-shortened fixture method, the
 * scanner's reconstructed java.method sourceId byte-matches what
 * JavaDeclarationArtifactFactory.parameterTypeForSignature produces:
 * {@code normalizeType(getType().asString())} (= trim + collapse-whitespace) plus {@code "..."}
 * for the varargs param. So the edge sourceId resolves to a real java.method node.
 */
class OfbizSourceIdParityTest {

    @TempDir
    Path projectRoot;

    @Test
    void varargsAndImportShortenedParamsMatchTheCanonicalProducer() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("ParitySource");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Link reads = run.linksOfType("reads").stream()
                .filter(l -> l.sourceId().contains("ParitySource")).findFirst().orElseThrow();

        // The canonical producer's signature for loadParty(List<String> ids, String... extra):
        //   parameterTypeForSignature => ["List<String>", "String..."]
        // built via ArtifactIds.javaMethod(fqcn, name, paramTypes).
        String expected = ArtifactIds.javaMethod("com.example.parity.ParitySource", "loadParty",
                List.of("List<String>", "String..."));
        assertThat(reads.sourceId()).isEqualTo(expected);
        assertThat(reads.sourceId())
                .isEqualTo("java.method:com.example.parity.ParitySource#loadParty(List<String>,String...)");
    }
}
