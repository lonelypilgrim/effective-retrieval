package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 346, TQ-008 — the corrected rule must reach <b>both uses</b> of the shared resolver, not just
 * the {@code extends} clause that is easiest to test.
 *
 * <p>The shared resolver has exactly <b>one</b> consumer (inheritance link extraction), used two ways:
 * supertype and interface edge minting, and the <b>ancestry walk</b> that feeds {@code overrides}. An
 * earlier draft of this feature recorded a second consumer — the heuristic inherited-field receiver
 * walk behind {@code calls} — and that was wrong: the accessor exposing the resolver to the
 * call-resolution path has zero callers, and that walk uses a separate index-level helper which accepts
 * any unique simple-name match with no reachability gate. {@code calls} is unaffected by this feature.
 *
 * <p>FR-021 is otherwise discharged by inspection, and inspection is not a test — hence this class.
 */
class NestedTypeConsumerTest {

    @TempDir
    Path projectRoot;

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Link> inheritanceLinks() {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaInheritanceLinkExtractor().extract(context);
    }

    private static List<String> edgeIds(List<Link> links, String type) {
        return links.stream().filter(l -> type.equals(l.type())).map(Link::id).sorted().toList();
    }

    /**
     * Use two: the ancestry walk. {@code Derived} can only be seen to override {@code Base.run} if the
     * walk can resolve the supertype name {@code Base} — a nested sibling. A test of the {@code extends}
     * edge alone would pass with the walk still broken, because the walk resolves the name a second
     * time for a different purpose.
     */
    @Test
    void overridesFollowsANestedSupertypeThroughTheAncestryWalk() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Base {
                        public void run() {}
                    }
                    public static class Derived extends Base {
                        @Override
                        public void run() {}
                    }
                }
                """);

        List<Link> links = inheritanceLinks();

        assertThat(edgeIds(links, "extends")).containsExactly(
                "java.class:com.acme.Outer.Derived:extends:java.class:com.acme.Outer.Base");
        assertThat(edgeIds(links, "overrides")).containsExactly(
                "java.method:com.acme.Outer.Derived#run():overrides:java.method:com.acme.Outer.Base#run()");
    }

    /**
     * The ancestry walk must climb more than one nested step, since it is the same resolver at every
     * level: a three-deep nested hierarchy resolves the grandparent's method as the override target
     * only if every rung resolved.
     */
    @Test
    void theAncestryWalkClimbsThroughSeveralNestedSupertypes() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Root {
                        public void run() {}
                    }
                    public static class Middle extends Root {}
                    public static class Leaf extends Middle {
                        @Override
                        public void run() {}
                    }
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "overrides")).containsExactly(
                "java.method:com.acme.Outer.Leaf#run():overrides:java.method:com.acme.Outer.Root#run()");
    }
}
