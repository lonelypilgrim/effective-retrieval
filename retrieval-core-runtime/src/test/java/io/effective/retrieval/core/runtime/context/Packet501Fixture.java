package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 501: the one hand-built graph every packet-expansion test reads.
 *
 * <p>It carries a dependent of each declared kind (type reference, subclass, implementor), the four ways a
 * dependent must NOT be admitted (import-only, same file, outgoing direction, a dependent of a dependent), a
 * method seed whose hop-1 class has dependents, two served non-seed classes joined by a type reference, and a
 * 12-implementor hub for the per-kind cap. Link and artifact ids follow java-source's shapes, but nothing here
 * depends on java-source.
 */
final class Packet501Fixture {

    static final String REFERENCES_TYPE = "references_type";
    static final String EXTENDS = "extends";
    static final String IMPLEMENTS = "implements";

    static final String SHAPE = "java.interface:p.Shape";
    static final String SHAPE_AREA = "java.method:p.Shape#area()";
    static final String IMPL1 = "java.class:q.Impl1";
    static final String IMPL2 = "java.class:q.Impl2";
    static final String IMPL3 = "java.class:q.Impl3";
    static final String IMPL1_AREA = "java.method:q.Impl1#area()";
    static final String SHAPE_TEST = "test.junit.method:t.ShapeTest#area()";
    static final String BASE = "java.class:p.Base";
    static final String SUB = "java.class:q.Sub";
    static final String LEAF = "java.class:p.Base.Leaf";
    static final String MODE = "java.enum:p.Mode";
    static final String MODE_VALUES = "java.method:p.Mode#values()";
    static final String HOLDER = "java.class:q.Holder";
    static final String INFER = "java.class:q.Infer";
    static final String UNUSED = "java.class:q.Unused";
    static final String MODE_HELPER = "java.class:p.ModeHelper";
    static final String USES_HOLDER = "java.class:r.UsesHolder";
    static final String CLIENT = "java.class:r.Client";
    static final String CLIENT_GO = "java.method:r.Client#go()";
    static final String BLANK = "java.class:q.Blank";
    static final String WIDE = "java.interface:p.Wide";

    private Packet501Fixture() {
    }

    static List<String> wideImplementors() {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            ids.add(String.format("java.class:w.W%02d", i));
        }
        return ids;
    }

    static GraphSnapshot snapshot() {
        return new GraphSnapshotStore().build("g", "g", artifacts(), links());
    }

    static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("g", "g", artifacts, links);
    }

    static List<Artifact> artifacts() {
        List<Artifact> artifacts = new ArrayList<>(List.of(
                artifact(SHAPE, "p/Shape.java"), artifact(SHAPE_AREA, "p/Shape.java"),
                artifact(IMPL1, "q/Impl1.java"), artifact(IMPL2, "q/Impl2.java"), artifact(IMPL3, "q/Impl3.java"),
                artifact(IMPL1_AREA, "q/Impl1.java"), artifact(SHAPE_TEST, "t/ShapeTest.java"),
                artifact(BASE, "p/Base.java"), artifact(SUB, "q/Sub.java"), artifact(LEAF, "p/Base.java"),
                artifact(MODE, "p/Mode.java"), artifact(MODE_VALUES, "p/Mode.java"),
                artifact(HOLDER, "q/Holder.java"), artifact(INFER, "q/Infer.java"),
                artifact(UNUSED, "q/Unused.java"), artifact(MODE_HELPER, "p/Mode.java:40"),
                artifact(USES_HOLDER, "r/UsesHolder.java"), artifact(CLIENT, "r/Client.java"),
                artifact(CLIENT_GO, "r/Client.java"), artifact(BLANK, ""), artifact(WIDE, "p/Wide.java")));
        for (String id : wideImplementors()) {
            artifacts.add(artifact(id, "w/" + id.substring(id.lastIndexOf('.') + 1) + ".java"));
        }
        return artifacts;
    }

    static List<Link> links() {
        List<Link> links = new ArrayList<>(List.of(
                link(SHAPE, SHAPE_AREA, "declares", 3),
                link(IMPL1, IMPL1_AREA, "declares", 4),
                link(IMPL1, SHAPE, IMPLEMENTS, 1),
                link(IMPL2, SHAPE, IMPLEMENTS, 1),
                link(IMPL3, SHAPE, IMPLEMENTS, 1),
                // Two served non-seed classes joined by a type reference: never a new relationship path.
                typeReference(IMPL2, IMPL1, Confidence.EXACT, 7, false),
                link(SHAPE_TEST, SHAPE, "tests", 9),
                link(SUB, BASE, EXTENDS, 1),
                // Same file as its supertype: own tree, never a dependent.
                link(LEAF, BASE, EXTENDS, 12),
                typeReference(HOLDER, MODE, Confidence.EXACT, 5, false),
                typeReference(INFER, MODE, Confidence.INFERRED, 6, false),
                typeReference(UNUSED, MODE, Confidence.EXACT, 2, true),
                typeReference(MODE_HELPER, MODE, Confidence.EXACT, 41, false),
                typeReference(BLANK, MODE, Confidence.EXACT, 8, false),
                // A dependent of a dependent: reachable only by following a declared link from hop 1.
                typeReference(USES_HOLDER, HOLDER, Confidence.EXACT, 3, false),
                link(MODE, MODE_VALUES, "declares", 10),
                // A method seed whose hop-1 neighbour is a type with dependents.
                link(CLIENT, CLIENT_GO, "declares", 2),
                link(CLIENT_GO, MODE, "calls", 14),
                link(CLIENT_GO, MODE_VALUES, "calls", 15),
                link(HOLDER, MODE_VALUES, "calls", 16)));
        for (String id : wideImplementors()) {
            links.add(link(id, WIDE, IMPLEMENTS, 1));
        }
        return links;
    }

    static Artifact artifact(String id, String location) {
        String path = location.contains(":") ? location.substring(0, location.indexOf(':')) : location;
        return new Artifact(id, id.substring(0, id.indexOf(':')), "root", shortName(id), id.substring(id.indexOf(':') + 1),
                "summary", "", location, Map.of(), "fixture", "g",
                List.of(new Evidence("fixture", path.isEmpty() ? "src/Unknown.java" : "src/" + path, 1, 1,
                        "fixture artifact", "fixture", Confidence.EXACT)));
    }

    static Link link(String source, String target, String type, int line) {
        return link(source, target, type, Confidence.EXACT, line, Map.of());
    }

    static Link typeReference(String source, String target, Confidence confidence, int line, boolean importOnly) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(LinkFacetFields.SITES, importOnly ? List.of("import-unused") : List.of("field"));
        if (importOnly) {
            fields.put(LinkFacetFields.DEFAULT_WALK, LinkFacetFields.DEFAULT_WALK_EXCLUDE);
        }
        return link(source, target, REFERENCES_TYPE, confidence, line, fields);
    }

    static Link link(String source, String target, String type, Confidence confidence, int line,
                     Map<String, Object> fields) {
        String file = "src/" + source.substring(source.indexOf(':') + 1).replaceAll("[#.(].*$", "")
                .replace('.', '/') + ".java";
        return new Link(source + ":" + type + ":" + target, source, target, type, confidence,
                "fixture " + source + " -> " + target, fields, "fixture", "g",
                List.of(new Evidence("fixture", file, line, line, "fixture edge", "fixture", confidence)));
    }

    /** An edge-type registry declaring every baseline type and the three declared types, all with default posture. */
    static EdgeTypeRegistry edgeTypes() {
        RankingScopeBaseline baseline = RankingScopeBaseline.frozen();
        Set<String> names = new LinkedHashSet<>(baseline.packetUnderstand().keySet());
        names.addAll(baseline.packetModify().keySet());
        names.addAll(List.of(REFERENCES_TYPE, EXTENDS, IMPLEMENTS));
        List<EdgeTypeDeclaration> declarations = names.stream()
                .map(name -> new EdgeTypeDeclaration(name, "fixture " + name, "EXACT", 1)).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(),
                List.of(), List.copyOf(names), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), declarations)), null);
    }

    static RelatedContextRequest request(RelatedIntent intent, String seed, int maxResponseSize) {
        return RelatedContextRequest.builder("safely change " + shortName(seed)).intent(intent)
                .seedArtifactIds(List.of(seed)).maxResponseSize(maxResponseSize).build();
    }

    static RelatedContextResponse assemble(GraphSnapshot snapshot, RelatedExpansionPolicy policy,
                                           RelatedContextRequest request) {
        return new RelatedContextAssembler(null, snapshot, null, policy, "g", "index:g:g", "FRESH", edgeTypes())
                .assemble(request);
    }

    static String shortName(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        int hash = name.indexOf('#');
        return hash >= 0 ? name.substring(hash + 1) : name.substring(name.lastIndexOf('.') + 1);
    }
}
