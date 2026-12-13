package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T009) — {@code java.method}/{@code java.constructor}/{@code java.record} artifacts carry a
 * flat {@code fields["parameterTypes"]} List of erased FQNs (varargs as {@code T...}), additive to the
 * existing rich {@code parameters} map-list which stays untouched.
 */
class ParameterTypesFieldTest {

    private List<Artifact> extract(Path project, String source) throws IOException {
        Path sourceRoot = project.resolve("src");
        Files.createDirectories(sourceRoot);
        Files.writeString(sourceRoot.resolve("Source.java"), source);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of(), List.of(), Map.of("java", List.of("src")), "hash");
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile).artifacts();
    }

    private Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }

    @SuppressWarnings("unchecked")
    private List<String> parameterTypes(Artifact artifact) {
        Object value = artifact.fields().get(JavaArtifactFields.PARAMETER_TYPES);
        assertThat(value).isInstanceOf(List.class);
        return (List<String>) value;
    }

    @Test
    void methodCarriesFlatErasedParameterTypesIncludingVarargs(@TempDir Path project) throws IOException {
        List<Artifact> artifacts = extract(project, """
                package svc;
                public class Worker {
                    public void run(String a, int... b) {
                    }
                }
                """);
        Artifact method = byId(artifacts, "java.method:svc.Worker#run(String,int...)");
        assertThat(parameterTypes(method)).containsExactly("String", "int...");
    }

    @Test
    void richParametersMapListIsUnchangedAlongsideTheFlatField(@TempDir Path project) throws IOException {
        List<Artifact> artifacts = extract(project, """
                package svc;
                public class Worker {
                    public void run(String a, int... b) {
                    }
                }
                """);
        Artifact method = byId(artifacts, "java.method:svc.Worker#run(String,int...)");
        Object rich = method.fields().get(JavaArtifactFields.PARAMETERS);
        assertThat(rich).isInstanceOf(List.class);
        // The rich list is a List<Map> — distinct shape from the flat parameterTypes List<String>.
        assertThat(((List<?>) rich)).hasSize(2);
        assertThat(((List<?>) rich).getFirst()).isInstanceOf(Map.class);
    }

    @Test
    void constructorCarriesFlatErasedParameterTypes(@TempDir Path project) throws IOException {
        List<Artifact> artifacts = extract(project, """
                package svc;
                public class Worker {
                    public Worker(String items, boolean flag) {
                    }
                }
                """);
        Artifact constructor = byId(artifacts, "java.constructor:svc.Worker#<init>(String,boolean)");
        assertThat(parameterTypes(constructor)).containsExactly("String", "boolean");
    }

    @Test
    void recordCarriesItsComponentTypesAsParameterTypes(@TempDir Path project) throws IOException {
        List<Artifact> artifacts = extract(project, """
                package dto;
                public record Point(int x, String label) {
                }
                """);
        Artifact record = byId(artifacts, "java.record:dto.Point");
        assertThat(parameterTypes(record)).containsExactly("int", "String");
    }

    @Test
    void noArgMethodHasEmptyParameterTypesList(@TempDir Path project) throws IOException {
        List<Artifact> artifacts = extract(project, """
                package svc;
                public class Worker {
                    public void run() {
                    }
                }
                """);
        Artifact method = byId(artifacts, "java.method:svc.Worker#run()");
        assertThat(parameterTypes(method)).isEmpty();
    }
}
