package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 062 — Struts2-Spring action→bean resolution. On Struts2 + Spring the
 * {@code <action class="…">} value is a Spring bean id, not a class FQN. These
 * tests pin the new class-attribute → bean-id EXACT tier alongside the existing
 * class-FQN EXACT match, the action-name → bean-id INFERRED fallback, ambiguity,
 * unresolved, determinism, and evidence behaviors.
 */
class BeanBacksActionLinkExtractorTest {

    private final BeanBacksActionLinkExtractor extractor = new BeanBacksActionLinkExtractor();

    // ---- User Story 1: resolve class-attribute as a Spring bean id ----

    @Test
    void classAttributeMatchingBeanIdEmitsExactLink() {
        // Struts2-Spring: <action class="fooAction"> where fooAction is a bean id.
        Artifact action = action("/foo", "fooAction", "anUnrelatedName");
        Artifact bean = bean("spring.bean:fooAction", "com.example.handler.SomeFoo");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("bean.backs_action");
        assertThat(link.sourceId()).isEqualTo(action.id());
        assertThat(link.targetId()).isEqualTo("spring.bean:fooAction");
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.evidence()).singleElement()
                .satisfies(e -> assertThat(e.reason())
                        .isEqualTo("Struts action backed by Spring bean — bean-id match"));
        assertThat(sink).extracting(Diagnostic::code).doesNotContain("bean.backs_action_unresolved");
    }

    @Test
    void classFqnMatchStillEmitsExactLink() {
        // Classic wiring: class attribute is a fully-qualified class name.
        Artifact action = action("/bar", "com.example.BarAction", "barName");
        Artifact bean = bean("spring.bean:somethingElse", "com.example.BarAction");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(action.id());
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:somethingElse");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(links.get(0).evidence()).singleElement()
                .satisfies(e -> assertThat(e.reason()).contains("class FQN"));
        assertThat(sink).isEmpty();
    }

    @Test
    void nameFallbackStillInferredWhenClassMatchesNothing() {
        // class attribute matches neither a bean id nor a bean className; action
        // name matches a bean id → INFERRED fallback (unchanged from 060).
        Artifact action = action("/login", "NoSuchClass", "loginAction");
        Artifact bean = bean("spring.bean:loginAction", "com.example.DifferentClass");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:loginAction");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(links.get(0).evidence()).singleElement()
                .satisfies(e -> assertThat(e.reason()).contains("fallback"));
        assertThat(sink).extracting(Diagnostic::code).doesNotContain("bean.backs_action_unresolved");
    }

    @Test
    void classIdMatchPreferredOverNameFallback() {
        // class attribute is bean id "fooAction"; action name is a DIFFERENT bean
        // id "barAction". The class-attribute tier must win (EXACT to fooAction).
        Artifact action = action("/x", "fooAction", "barAction");
        Artifact fooBean = bean("spring.bean:fooAction", "com.example.A");
        Artifact barBean = bean("spring.bean:barAction", "com.example.B");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(fooBean, barBean), sink::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:fooAction");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    // ---- User Story 2: deterministic, auditable resolution ----

    @Test
    void classFqnAmbiguityPicksSmallestIdWithDiagnostic() {
        Artifact action = action("/dup", "com.example.Dup", "dupName");
        Artifact zeta = bean("spring.bean:zeta", "com.example.Dup");
        Artifact alpha = bean("spring.bean:alpha", "com.example.Dup");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(zeta, alpha), sink::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:alpha");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("bean.backs_action_ambiguous");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.details()).containsEntry("pickedBeanId", "spring.bean:alpha");
            assertThat(d.details().get("rejectedBeanIds").toString()).contains("spring.bean:zeta");
        });
    }

    @Test
    void noMatchEmitsSingleUnresolvedDiagnostic() {
        Artifact action = action("/nope", "com.example.Nope", "alsoNope");
        Artifact bean = bean("spring.bean:other", "com.example.Other");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).isEmpty();
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("bean.backs_action_unresolved");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(d.affectedArtifactIds()).containsExactly(action.id());
            assertThat(d.details()).containsEntry("type", "com.example.Nope");
            assertThat(d.details()).containsEntry("name", "alsoNope");
        });
    }

    @Test
    void classIdMatchUpgradesConfidenceFromInferredToExact() {
        // type == name == bean id. Pre-062 this resolved INFERRED via the name
        // fallback; tier 0 now resolves it EXACT via the class attribute.
        Artifact action = action("/foo", "fooAction", "fooAction");
        Artifact bean = bean("spring.bean:fooAction", "com.example.A");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean), sink::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:fooAction");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(links.get(0).evidence()).singleElement()
                .satisfies(e -> assertThat(e.reason())
                        .isEqualTo("Struts action backed by Spring bean — bean-id match"));
        assertThat(sink).extracting(Diagnostic::code).doesNotContain("bean.backs_action_unresolved");
    }

    @Test
    void beanIdContainingDotsResolvesViaTier0DeterministicallyOverFqnTier() {
        // Best-effort-invariant boundary: a bean id with a '.' breaks the
        // id-vs-FQN disjointness. The class attribute equals that dotted bean id,
        // and a DIFFERENT bean's className equals the same string. Tier 0
        // (class→bean-id) wins deterministically; tier 1 (class→FQN) is skipped.
        Artifact action = action("/x", "com.example.Foo", "n");
        Artifact dottedIdBean = bean("spring.bean:com.example.Foo", "com.example.SomeImpl");
        Artifact fqnBean = bean("spring.bean:other", "com.example.Foo");
        List<Diagnostic> sink = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(dottedIdBean, fqnBean), sink::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:com.example.Foo");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(links.get(0).evidence()).singleElement()
                .satisfies(e -> assertThat(e.reason())
                        .isEqualTo("Struts action backed by Spring bean — bean-id match"));
    }

    @Test
    void resolutionIsDeterministicAcrossRuns() {
        Artifact action = action("/foo", "fooAction", "n");
        Artifact bean = bean("spring.bean:fooAction", "com.example.A");

        List<Link> first = extractor.extract(List.of(action), List.of(bean), d -> { });
        List<Link> second = extractor.extract(List.of(action), List.of(bean), d -> { });

        assertThat(first).hasSize(1);
        assertThat(second).extracting(Link::id, Link::sourceId, Link::targetId, Link::confidence)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(
                        first.get(0).id(), first.get(0).sourceId(), first.get(0).targetId(),
                        first.get(0).confidence()));
    }

    @Test
    void emittedLinkCarriesEvidence() {
        Artifact action = action("/foo", "fooAction", "n");
        Artifact bean = bean("spring.bean:fooAction", "com.example.A");

        Link link = extractor.extract(List.of(action), List.of(bean), d -> { }).get(0);

        assertThat(link.producer()).isEqualTo("struts-xml");
        assertThat(link.evidence()).singleElement().satisfies(e -> {
            assertThat(e.producer()).isEqualTo("struts-xml");
            assertThat(e.sourcePath()).isEqualTo("WEB-INF/struts.xml");
            assertThat(e.lineStart()).isEqualTo(7);
        });
    }

    // ---- fixtures ----

    private static Artifact action(String path, String type, String name) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", path);
        fields.put("type", type);
        if (name != null) {
            fields.put("name", name);
        }
        return new Artifact("struts.action:WEB-INF/struts.xml:7", "struts.action", "root",
                path, path + ":" + type, "Struts action " + path, path + " type=" + type,
                "WEB-INF/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "WEB-INF/struts.xml", 7, 7, "", "test", Confidence.EXACT)));
    }

    private static Artifact bean(String id, String className) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("className", className);
        // Bean id is the artifact name (per SpringXmlBeanArtifactExtractor); the
        // extractor's beansById index is keyed by name().
        return new Artifact(id, "spring.bean", "module", id.substring("spring.bean:".length()),
                className, "Spring bean " + className, className, "src/main/resources/applicationContext.xml",
                fields, "spring-beans", "artifacts-1",
                List.of(new Evidence("spring-beans", "src/main/resources/applicationContext.xml",
                        1, 1, "", "test", Confidence.EXACT)));
    }
}
