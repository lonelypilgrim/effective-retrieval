package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T007 (FND, TQ-005 item 2 / R6) — GREEN-from-substrate characterization/contract guard. This is NOT a
 * failing-first TDD test (it passes with ZERO spring-data-jpa production code): it pins EXACTLY the
 * java-source field shapes feature 154 consumes, so a future java-source drift breaks 154 LOUDLY here
 * rather than silently mis-resolving entities.
 *
 * <p>Pins (verified against {@code JavaDeclarationArtifactFactory}):
 * <ul>
 *   <li>{@code imports} = a Map keyed {@code normal}/{@code static}/{@code wildcard} with FLAT FQN lists;
 *       a non-static wildcard carries the trailing {@code .*} (I-5); a STATIC wildcard is the SAME
 *       element prefixed {@code "static "} (M-1) in the {@code wildcard} list.</li>
 *   <li>interface methods emitted as {@code java.method}; the abstract vs {@code default} vs {@code static}
 *       distinction is DERIVED from {@code modifiers} — there is NO positive {@code abstract}/{@code hasBody}
 *       field (H-1): abstract ∌ {@code default}/{@code static}; default ∋ {@code default}; static ∋
 *       {@code static}.</li>
 *   <li>the {@code extends}-clause binding args live in the {@code interfaces} field STRINGS with generics
 *       preserved, while {@code typeParameters} carries only variable names + bounds (C-1).</li>
 * </ul>
 */
class SpringDataConsumedFieldContractTest {

    @TempDir
    Path projectRoot;

    private List<Artifact> indexJavaSource() throws Exception {
        // A custom-base repo interface with: a static + non-static wildcard import, a normal import,
        // generic type parameters, and three method shapes (abstract / default / static).
        write("src/main/java/com/x/BaseRepository.java",
                "package com.x;\n"
                        + "import com.x.model.Thing;\n"
                        + "import com.x.other.*;\n"
                        + "import static com.x.util.Helpers.*;\n"
                        + "import org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "public interface BaseRepository<T, ID> extends JpaRepository<T, ID> {\n"
                        + "  Thing findByName(String name);\n"
                        + "  default Thing firstOrNull() { return null; }\n"
                        + "  static Thing empty() { return null; }\n"
                        + "}\n");
        return new JavaSourceArtifactExtractor().extract(projectRoot);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    @SuppressWarnings("unchecked")
    void importsMapIsKeyedNormalStaticWildcardWithFlatFqnListsAndWildcardSuffixes() throws Exception {
        List<Artifact> artifacts = indexJavaSource();
        Artifact iface = interfaceArtifact(artifacts, "com.x.BaseRepository");

        Map<String, List<String>> imports = (Map<String, List<String>>) iface.fields().get("imports");
        assertThat(imports).containsOnlyKeys("normal", "static", "wildcard");
        // normal = bare FQNs.
        assertThat(imports.get("normal"))
                .containsExactlyInAnyOrder("com.x.model.Thing",
                        "org.springframework.data.jpa.repository.JpaRepository");
        // A non-static wildcard carries the trailing ".*" (I-5); a static wildcard is the SAME element
        // prefixed "static " (M-1) — both live in the wildcard list, NOT the static list.
        assertThat(imports.get("wildcard"))
                .containsExactlyInAnyOrder("com.x.other.*", "static com.x.util.Helpers.*");
        // The static import here is a wildcard, so the dedicated static (non-wildcard) list is empty.
        assertThat(imports.get("static")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void interfaceMethodAbstractnessIsDerivedFromModifiersNotAPositiveField() throws Exception {
        List<Artifact> artifacts = indexJavaSource();

        Artifact abstractMethod = methodArtifact(artifacts, "com.x.BaseRepository", "findByName");
        Artifact defaultMethod = methodArtifact(artifacts, "com.x.BaseRepository", "firstOrNull");
        Artifact staticMethod = methodArtifact(artifacts, "com.x.BaseRepository", "empty");

        // H-1: there is NO positive abstract/hasBody field — the only signal is the modifiers list.
        assertThat(abstractMethod.fields()).doesNotContainKeys("abstract", "hasBody");

        List<String> abstractModifiers = (List<String>) abstractMethod.fields().get("modifiers");
        List<String> defaultModifiers = (List<String>) defaultMethod.fields().get("modifiers");
        List<String> staticModifiers = (List<String>) staticMethod.fields().get("modifiers");

        // Abstract interface method: modifiers contains NEITHER "default" NOR "static".
        assertThat(abstractModifiers).doesNotContain("default", "static");
        // default method carries "default"; static method carries "static".
        assertThat(defaultModifiers).contains("default");
        assertThat(staticModifiers).contains("static");

        // containingType anchors a method to its declaring interface (used by the link extractor).
        assertThat(abstractMethod.fields().get("containingType")).isEqualTo("com.x.BaseRepository");
    }

    @Test
    @SuppressWarnings("unchecked")
    void bindingArgsLiveInInterfacesStringsWhileTypeParametersCarryNamesAndBoundsOnly() throws Exception {
        List<Artifact> artifacts = indexJavaSource();
        Artifact iface = interfaceArtifact(artifacts, "com.x.BaseRepository");

        // The extends-clause type string keeps generics — the binding args are HERE, not in typeParameters.
        // normalizeType collapses inner whitespace, so the args carry NO space after the comma
        // ("JpaRepository<T,ID>" not "JpaRepository<T, ID>") — the splitter must tolerate either.
        List<String> interfaces = (List<String>) iface.fields().get("interfaces");
        assertThat(interfaces).containsExactly("JpaRepository<T,ID>");

        // typeParameters carries only the declaring type's own variable NAMES (+ bounds), NOT actual args.
        List<Map<String, Object>> typeParameters = (List<Map<String, Object>>) iface.fields().get("typeParameters");
        assertThat(typeParameters).hasSize(2);
        assertThat(typeParameters.get(0).get("name")).isEqualTo("T");
        assertThat(typeParameters.get(0).get("bounds")).isEqualTo(List.of());
        assertThat(typeParameters.get(1).get("name")).isEqualTo("ID");
    }

    private static Artifact interfaceArtifact(List<Artifact> artifacts, String fqn) {
        return artifacts.stream()
                .filter(a -> "java.interface".equals(a.kind()) && fqn.equals(a.qualifiedName()))
                .findFirst().orElseThrow(() -> new AssertionError("no java.interface for " + fqn));
    }

    private static Artifact methodArtifact(List<Artifact> artifacts, String containingType, String methodName) {
        return artifacts.stream()
                .filter(a -> "java.method".equals(a.kind())
                        && methodName.equals(a.name())
                        && containingType.equals(a.fields().get("containingType")))
                .findFirst().orElseThrow(() -> new AssertionError("no java.method " + containingType + "#" + methodName));
    }
}
