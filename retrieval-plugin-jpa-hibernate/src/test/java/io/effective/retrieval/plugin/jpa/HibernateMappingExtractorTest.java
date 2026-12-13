package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class HibernateMappingExtractorTest {
    @TempDir
    Path tempDir;

    @Test
    void extractsHibernateEntityAndTableMappingEvidence() throws Exception {
        Path file = tempDir.resolve("src/main/resources/Order.hbm.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <hibernate-mapping>
                  <class name="com.acme.Order" table="ORDERS"/>
                </hibernate-mapping>
                """);

        assertThat(new HibernateMappingArtifactExtractor().extract(tempDir))
                .singleElement()
                .satisfies(artifact -> {
                    assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.Order");
                    assertThat(artifact.kind()).isEqualTo("jpa.entity");
                    assertThat(artifact.name()).isEqualTo("Order");
                    assertThat(artifact.qualifiedName()).isEqualTo("com.acme.Order");
                    assertThat(artifact.fields()).containsEntry("table", "ORDERS");
                    assertThat(artifact.sourceLocation()).isEqualTo("src/main/resources/Order.hbm.xml");
                    assertThat(artifact.producer()).isEqualTo("jpa-hibernate");
                    assertThat(artifact.evidence()).singleElement().satisfies(evidence -> {
                        assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/Order.hbm.xml");
                        assertThat(evidence.lineStart()).isEqualTo(2);
                        assertThat(evidence.lineEnd()).isEqualTo(2);
                        assertThat(evidence.snippet()).isEqualTo("com.acme.Order");
                        assertThat(evidence.reason()).isEqualTo("Hibernate class mapping");
                        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
                    });
                });
    }

    @Test
    void extractsMultiLineSelfClosingExplicitlyClosedAndMultipleClassRanges() throws Exception {
        Path file = tempDir.resolve("src/main/resources/acme/Order.hbm.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <hibernate-mapping>
                  <class
                      table="ORDERS"
                      name="com.acme.Order"/>
                  <class
                      name="com.acme.Customer"
                      table="CUSTOMERS">
                    <id name="id"/>
                  </class>
                </hibernate-mapping>
                """);

        assertThat(new HibernateMappingArtifactExtractor().extract(tempDir))
                .extracting(artifact -> artifact.id() + ":" + artifact.fields().get("table")
                        + evidenceRange(artifact.evidence().getFirst()))
                .containsExactly(
                        "jpa.entity:com.acme.Order:ORDERS:L2-L4",
                        "jpa.entity:com.acme.Customer:CUSTOMERS:L5-L9");
    }

    private String evidenceRange(Evidence evidence) {
        return ":L" + evidence.lineStart() + "-L" + evidence.lineEnd();
    }
}
