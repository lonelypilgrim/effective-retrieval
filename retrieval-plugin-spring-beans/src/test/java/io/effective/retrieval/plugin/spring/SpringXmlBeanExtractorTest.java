package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringXmlBeanExtractorTest {
    @TempDir
    Path tempDir;

    @Test
    void extractsBeanWithRelativeXmlPathAndLineEvidence() throws Exception {
        Path file = tempDir.resolve("src/main/resources/applicationContext.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <beans>
                  <bean id="orderService" class="com.acme.OrderService"/>
                </beans>
                """);

        assertThat(new SpringXmlBeanArtifactExtractor().extract(tempDir))
                .singleElement()
                .satisfies(artifact -> {
                    assertThat(artifact.id()).isEqualTo("spring.bean:orderService");
                    assertThat(artifact.kind()).isEqualTo("spring.bean");
                    assertThat(artifact.name()).isEqualTo("orderService");
                    assertThat(artifact.qualifiedName()).isEqualTo("com.acme.OrderService");
                    assertThat(artifact.sourceLocation()).isEqualTo("src/main/resources/applicationContext.xml");
                    assertThat(artifact.fields()).containsEntry("className", "com.acme.OrderService");
                    assertThat(artifact.producer()).isEqualTo("spring-beans");
                    assertThat(artifact.evidence()).singleElement().satisfies(evidence -> {
                        assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/applicationContext.xml");
                        assertThat(evidence.lineStart()).isEqualTo(2);
                        assertThat(evidence.lineEnd()).isEqualTo(2);
                        assertThat(evidence.snippet()).isEqualTo("orderService");
                        assertThat(evidence.reason()).isEqualTo("Spring XML bean declaration");
                        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
                    });
                });
    }

    @Test
    void extractsMultiLineSelfClosingAndExplicitlyClosedBeanEvidenceRanges() throws Exception {
        Path file = tempDir.resolve("src/main/resources/spring/services.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean
                      class="com.acme.InventoryService"
                      id="inventoryService"/>
                  <bean
                      id="orderService"
                      class="com.acme.OrderService">
                    <property name="repository" ref="orderRepository"/>
                  </bean>
                </beans>
                """);

        assertThat(new SpringXmlBeanArtifactExtractor().extract(tempDir))
                .extracting(artifact -> artifact.id() + evidenceRange(artifact.evidence().getFirst()))
                .containsExactly(
                        "spring.bean:inventoryService:L2-L4",
                        "spring.bean:orderService:L5-L9");
    }

    private String evidenceRange(Evidence evidence) {
        return ":L" + evidence.lineStart() + "-L" + evidence.lineEnd();
    }
}
