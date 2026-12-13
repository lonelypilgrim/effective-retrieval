package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 456 (US3; audit SVC-02), end to end over the shipped Java plugin. A method's stored
 * {@code qualifiedName}, which resolve itself returns, resolves back to that method rather than to
 * {@code resolve.no_match}.
 */
class ResolveSignatureFormCliTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void theStoredQualifiedNameOfAnOverloadResolvesToThatOverload() throws Exception {
        Path source = projectRoot.resolve("src/main/java/demo/PatientService.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package demo;\npublic class PatientService {\n"
                + "  public Object getPatient(Integer id) { return null; }\n"
                + "  public Object getPatient(String uuid) { return null; }\n}\n");
        RetrievalCliFacade facade = new RetrievalCliFacade(
                RetrievalRuntimeFactory.localDefault().create(projectRoot));
        assertThat(CliTestFixture.run(facade, "index", projectRoot.toString(), "--format", "json").exitCode())
                .isZero();

        JsonNode bare = resolve(facade, "PatientService#getPatient");
        assertThat(bare.path("candidates")).extracting(c -> c.path("qualifiedName").asText())
                .containsExactlyInAnyOrder("demo.PatientService#getPatient(Integer)",
                        "demo.PatientService#getPatient(String)");

        for (String qualifiedName : new String[] {"demo.PatientService#getPatient(Integer)",
                "demo.PatientService#getPatient(String)"}) {
            JsonNode exact = resolve(facade, qualifiedName);
            assertThat(exact.path("unique").path("qualifiedName").asText()).as(qualifiedName)
                    .isEqualTo(qualifiedName);
        }
    }

    private static JsonNode resolve(RetrievalCliFacade facade, String name) throws Exception {
        CliTestFixture.Invocation r = CliTestFixture.run(facade, "resolve", "--name", name, "--format", "json");
        assertThat(r.exitCode()).as("exit for %s", name).isZero();
        return MAPPER.readTree(r.stdout().strip());
    }
}
