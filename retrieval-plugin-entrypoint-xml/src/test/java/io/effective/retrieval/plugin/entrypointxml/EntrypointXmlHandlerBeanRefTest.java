package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 510 (FR-003–FR-005, SC-001): a handler reference that names no indexed Java type is looked up among
 * {@code spring.bean} artifacts by name and alias. Each bean found gets an
 * {@code entrypoint.profile.handler_bean} link, and the existing {@code handled_by} scan runs with the bean's
 * class. A reference that resolves to nothing gives {@code entrypoint.profile.handler_ref_unresolved}; two or
 * more beans give {@code entrypoint.profile.handler_bean_ambiguous}. Synthetic {@code com.acme} only.
 */
class EntrypointXmlHandlerBeanRefTest {

    private static final String ROUTE = "entrypoint.profile:config/routes.xml#submitOrder";
    private static final String BEAN_LINK = "entrypoint.profile.handler_bean";
    private static final String HANDLED_BY = "entrypoint.profile.handled_by";
    private static final String UNRESOLVED = "entrypoint.profile.handler_ref_unresolved";
    private static final String AMBIGUOUS = "entrypoint.profile.handler_bean_ambiguous";

    private static final Evidence BEAN_EVIDENCE = new Evidence("spring-beans",
            "src/main/java/com/acme/order/OrderConfig.java", 9, 9, "", "bean", Confidence.EXACT);

    private final EntrypointXmlHandlerLinkExtractor extractor = new EntrypointXmlHandlerLinkExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();

    private static Artifact route(String kind, String id, String ref, String method) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("handlerType", ref);
        if (method != null) {
            fields.put("handlerMethod", method);
        }
        fields.put("handlerLineStart", 4);
        fields.put("handlerLineEnd", 5);
        Evidence ev = new Evidence("entrypoint-xml", "config/routes.xml", 3, 6, "", "matched route",
                Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        return new Artifact(id, kind, "root", "submitOrder", id, "summary", "search", "config/routes.xml:L3",
                fields, "entrypoint-xml", "gen-1", List.of(ev));
    }

    private static Artifact route(String ref, String method) {
        return route("entrypoint.profile", ROUTE, ref, method);
    }

    /** An XML-declared bean: name = id, qualifiedName and {@code className} = the class. */
    private static Artifact xmlBean(String id, String className, List<String> aliases) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (className != null) {
            fields.put("className", className);
        }
        if (!aliases.isEmpty()) {
            fields.put("aliases", aliases);
        }
        Evidence ev = new Evidence("spring-beans", "src/main/resources/beans.xml", 7, 7, id,
                "Spring XML bean declaration", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        return new Artifact(ArtifactIds.springBean(id), "spring.bean", "root", id, className, "Spring XML bean " + id,
                id, "src/main/resources/beans.xml", fields, "spring-beans", "gen-1", List.of(ev));
    }

    /** An annotated bean: name = the bean name, qualifiedName = the target class, no {@code className}. */
    private static Artifact annotatedBean(String artifactId, String name, String targetClass) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("beanName", name);
        fields.put("aliases", List.of());
        fields.put("targetJavaQualifiedName", targetClass);
        Evidence ev = new Evidence("spring-beans", "src/main/java/com/acme/order/SubmitOrderHandler.java", 5, 5,
                "", "annotated bean", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        return new Artifact(artifactId, "spring.bean", "root", name, targetClass, "Spring annotation bean " + name,
                name, "src/main/java/com/acme/order/SubmitOrderHandler.java", fields, "spring-beans", "gen-1",
                List.of(ev));
    }

    private static Artifact javaClass(String fqcn) {
        Evidence ev = new Evidence("java-source", "src/main/java/X.java", 1, 20, "", "class", Confidence.EXACT);
        return new Artifact(ArtifactIds.javaClass(fqcn), "java.class", "root", fqcn, fqcn, "class", fqcn,
                "src/main/java/X.java:L1", Map.of(), "java-source", "gen-1", List.of(ev));
    }

    private static Artifact javaMethod(String fqcn, String name, String params) {
        String id = "java.method:" + fqcn + "#" + name + "(" + params + ")";
        Evidence ev = new Evidence("java-source", "src/main/java/X.java", 3, 4, "", "method", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, fqcn + "#" + name, "method", name,
                "src/main/java/X.java:L3", Map.of(), "java-source", "gen-1", List.of(ev));
    }

    private List<Link> extract(Artifact... artifacts) {
        return extractor.extract(List.of(artifacts), sink::add);
    }

    private static Set<String> targets(List<Link> links, String type) {
        return links.stream().filter(l -> l.type().equals(type)).map(Link::targetId)
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    @Test
    void beanNamedWithMethodLinksTheBeanAndTheMethod() {
        List<Link> links = extract(route("orderHandler", "submit"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()),
                javaClass("com.acme.order.SubmitOrderHandler"),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", "OrderForm"));

        assertThat(links).hasSize(2);
        Link bean = links.stream().filter(l -> l.type().equals(BEAN_LINK)).findFirst().orElseThrow();
        assertThat(bean.id()).isEqualTo(ROUTE + ":" + BEAN_LINK + ":spring.bean:orderHandler");
        assertThat(bean.sourceId()).isEqualTo(ROUTE);
        assertThat(bean.targetId()).isEqualTo("spring.bean:orderHandler");
        assertThat(bean.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(bean.producer()).isEqualTo("entrypoint-xml");
        assertThat(bean.fields()).isEqualTo(Map.of("className", "com.acme.order.SubmitOrderHandler"));
        assertThat(bean.evidence()).singleElement().satisfies(e -> {
            assertThat(e.sourcePath()).isEqualTo("config/routes.xml");
            assertThat(e.lineStart()).isEqualTo(4);
            assertThat(e.lineEnd()).isEqualTo(5);
            assertThat(e.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
            assertThat(e.reason()).contains("orderHandler").contains("com.acme.order.SubmitOrderHandler");
        });
        Link method = links.stream().filter(l -> l.type().equals(HANDLED_BY)).findFirst().orElseThrow();
        assertThat(method.targetId()).isEqualTo("java.method:com.acme.order.SubmitOrderHandler#submit(OrderForm)");
        assertThat(method.reason()).contains("bean orderHandler").contains("com.acme.order.SubmitOrderHandler#submit");
        assertThat(method.evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(4);
            assertThat(e.lineEnd()).isEqualTo(5);
        });
        assertThat(sink).isEmpty();
    }

    @Test
    void beanNamedWithoutMethodLinksOnlyTheBean() {
        List<Link> links = extract(route("orderHandler", null),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()),
                javaClass("com.acme.order.SubmitOrderHandler"),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo(BEAN_LINK);
            assertThat(l.targetId()).isEqualTo("spring.bean:orderHandler");
        });
        assertThat(sink).isEmpty();
    }

    @Test
    void aliasResolvesLikeTheName() {
        List<Link> links = extract(route("submitHandler", "submit"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of("submitHandler")),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(targets(links, BEAN_LINK)).containsExactly("spring.bean:orderHandler");
        assertThat(targets(links, HANDLED_BY)).containsExactly("java.method:com.acme.order.SubmitOrderHandler#submit()");
    }

    @Test
    void annotatedBeanResolvesThroughItsQualifiedName() {
        List<Link> links = extract(route("orderHandler", "submit"),
                annotatedBean("spring.bean:orderHandler", "orderHandler", "com.acme.order.SubmitOrderHandler"),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(targets(links, BEAN_LINK)).containsExactly("spring.bean:orderHandler");
        assertThat(targets(links, HANDLED_BY)).containsExactly("java.method:com.acme.order.SubmitOrderHandler#submit()");
    }

    @Test
    void beanMethodResolvesThroughItsReturnTypeNotItsFactoryName() {
        // A @Bean method's qualifiedName is Config#method(); its class is returnTypeQualifiedName.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("beanName", "orderHandler");
        fields.put("beanSourceKind", "bean_method");
        fields.put("declaringClass", "com.acme.order.OrderConfig");
        fields.put("factoryMethod", "orderHandler");
        fields.put("returnTypeQualifiedName", "com.acme.order.SubmitOrderHandler");
        fields.put("targetJavaQualifiedName", "com.acme.order.OrderConfig#orderHandler()");
        Artifact factoryBean = new Artifact("spring.bean:orderHandler", "spring.bean", "root", "orderHandler",
                "com.acme.order.OrderConfig#orderHandler()", "Spring annotation bean orderHandler", "orderHandler",
                "src/main/java/com/acme/order/OrderConfig.java", fields, "spring-beans", "gen-1", List.of(BEAN_EVIDENCE));

        List<Link> links = extract(route("orderHandler", "submit"), factoryBean,
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""),
                javaMethod("com.acme.order.OrderConfig", "orderHandler", ""));

        assertThat(links.stream().filter(l -> l.type().equals(BEAN_LINK))).singleElement()
                .satisfies(l -> assertThat(l.fields()).isEqualTo(Map.of("className", "com.acme.order.SubmitOrderHandler")));
        assertThat(targets(links, HANDLED_BY)).containsExactly("java.method:com.acme.order.SubmitOrderHandler#submit()");
    }

    @Test
    void factoryBeanWithoutAReturnTypeHasNoClass() {
        Artifact factoryBean = new Artifact("spring.bean:orderHandler", "spring.bean", "root", "orderHandler",
                "com.acme.order.OrderConfig#orderHandler()", "s", "orderHandler", "x", Map.of("beanName", "orderHandler"),
                "spring-beans", "gen-1", List.of(BEAN_EVIDENCE));

        List<Link> links = extract(route("orderHandler", "orderHandler"), factoryBean,
                javaMethod("com.acme.order.OrderConfig", "orderHandler", ""));

        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo(BEAN_LINK);
            assertThat(l.fields()).isEmpty();
        });
    }

    @Test
    void classTierWinsOverABeanOfTheSameName() {
        // The reference is an indexed class name AND a bean name: HEAD's scan alone, no bean lookup.
        List<Link> links = extract(route("com.acme.order.OrderEvents", "submit"),
                xmlBean("com.acme.order.OrderEvents", "com.acme.order.OtherHandler", List.of()),
                javaClass("com.acme.order.OrderEvents"),
                javaMethod("com.acme.order.OrderEvents", "submit", ""),
                javaMethod("com.acme.order.OtherHandler", "submit", ""));

        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo(HANDLED_BY);
            assertThat(l.targetId()).isEqualTo("java.method:com.acme.order.OrderEvents#submit()");
            assertThat(l.reason()).isEqualTo("XML-config entrypoint handler com.acme.order.OrderEvents#submit "
                    + "(java.method:com.acme.order.OrderEvents#submit())");
        });
        assertThat(sink).isEmpty();
    }

    @Test
    void classTierKeepsOneLinkPerRawMethodIdAsTheMergeBaseDid() {
        // The link pass runs on the raw artifacts: a class declared in two modules carries its method id twice.
        // The merge base minted one link per raw id (the store merges them), and the class tier still does.
        List<Link> links = extract(route("com.acme.order.OrderEvents", "submit"),
                javaMethod("com.acme.order.OrderEvents", "submit", ""),
                javaMethod("com.acme.order.OrderEvents", "submit", ""));

        String id = ROUTE + ":" + HANDLED_BY + ":java.method:com.acme.order.OrderEvents#submit()";
        assertThat(links).extracting(Link::id).containsExactly(id, id);
        assertThat(sink).isEmpty();
    }

    @Test
    void theBeanTierMintsOneLinkForAMethodIdTheRawArtifactsCarryTwice() {
        List<Link> links = extract(route("orderHandler", "submit"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(links).extracting(Link::id).containsExactly(
                ROUTE + ":" + BEAN_LINK + ":spring.bean:orderHandler",
                ROUTE + ":" + HANDLED_BY + ":java.method:com.acme.order.SubmitOrderHandler#submit()");
    }

    @Test
    void aDuplicateWithNoSourceLocationIsTheKeptOneAsInTheCore() {
        // The core sorts null source locations first; a null arriving second still wins, two nulls keep the first.
        List<Link> nullSecond = extract(route("orderHandler", null),
                xmlBeanAt("src/main/resources/beans.xml", "orderHandler", "com.acme.order.SubmitOrderHandler"),
                xmlBeanAt(null, "orderHandler", "com.acme.order.OtherHandler"));
        assertThat(nullSecond).singleElement()
                .satisfies(l -> assertThat(l.fields()).containsEntry("className", "com.acme.order.OtherHandler"));

        List<Link> twoNulls = extract(route("orderHandler", null),
                xmlBeanAt(null, "orderHandler", "com.acme.order.SubmitOrderHandler"),
                xmlBeanAt(null, "orderHandler", "com.acme.order.OtherHandler"));
        assertThat(twoNulls).singleElement()
                .satisfies(l -> assertThat(l.fields()).containsEntry("className", "com.acme.order.SubmitOrderHandler"));
    }

    @Test
    void classTierAlsoCountsATypeWithNoMatchingMethod() {
        // The class is indexed (as a java.class) but has no `submit`: still the class tier, so no bean lookup
        // and no unresolved diagnostic (trace reports the miss, as before).
        List<Link> links = extract(route("com.acme.order.OrderEvents", "submit"),
                xmlBean("com.acme.order.OrderEvents", "com.acme.order.OtherHandler", List.of()),
                javaClass("com.acme.order.OrderEvents"),
                javaMethod("com.acme.order.OtherHandler", "submit", ""));

        assertThat(links).isEmpty();
        assertThat(sink).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"java.interface", "java.enum", "java.record",
            "java.annotation"})
    void everyJavaTypeKindCountsForTheClassTier(String kind) {
        Evidence ev = new Evidence("java-source", "src/main/java/X.java", 1, 20, "", "type", Confidence.EXACT);
        Artifact type = new Artifact(kind + ":com.acme.order.OrderEvents", kind, "root", "OrderEvents",
                "com.acme.order.OrderEvents", "type", "OrderEvents", "src/main/java/X.java:L1", Map.of(),
                "java-source", "gen-1", List.of(ev));

        List<Link> links = extract(route("com.acme.order.OrderEvents", "submit"),
                xmlBean("com.acme.order.OrderEvents", "com.acme.order.OtherHandler", List.of()), type,
                javaMethod("com.acme.order.OtherHandler", "submit", ""));

        assertThat(links).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void binaryNestedClassNameIsNormalisedForTheMethodScan() {
        List<Link> links = extract(route("submitStep", "run"),
                xmlBean("submitStep", "com.acme.order.Steps$Submit", List.of()),
                javaMethod("com.acme.order.Steps.Submit", "run", ""));

        assertThat(targets(links, HANDLED_BY)).containsExactly("java.method:com.acme.order.Steps.Submit#run()");
    }

    @Test
    void dollarFormIsUsedFirstWhenItIsIndexedThatWay() {
        List<Link> links = extract(route("submitStep", "run"),
                xmlBean("submitStep", "com.acme.order.Steps$Submit", List.of()),
                javaMethod("com.acme.order.Steps$Submit", "run", ""),
                javaMethod("com.acme.order.Steps.Submit", "run", ""));

        assertThat(targets(links, HANDLED_BY)).containsExactly("java.method:com.acme.order.Steps$Submit#run()");
    }

    @Test
    void ambiguousBeansFanOutAndWarn() {
        // One annotated bean by name, one XML bean by alias: the same reference names both.
        List<Link> links = extract(route("orderHandler", "submit"),
                xmlBean("orderHandlerB", "com.acme.order.SecondHandler", List.of("orderHandler")),
                annotatedBean("spring.bean:orderHandler@a", "orderHandler", "com.acme.order.FirstHandler"),
                javaMethod("com.acme.order.FirstHandler", "submit", ""),
                javaMethod("com.acme.order.SecondHandler", "submit", ""));

        assertThat(links.stream().filter(l -> l.type().equals(BEAN_LINK)).map(Link::targetId).toList())
                .containsExactly("spring.bean:orderHandler@a", "spring.bean:orderHandlerB");
        assertThat(targets(links, HANDLED_BY)).containsExactly(
                "java.method:com.acme.order.FirstHandler#submit()", "java.method:com.acme.order.SecondHandler#submit()");
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(AMBIGUOUS);
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.affectedArtifactIds()).containsExactly(ROUTE);
            assertThat(d.details()).containsEntry("entrypointId", ROUTE)
                    .containsEntry("handlerRef", "orderHandler")
                    .containsEntry("candidateBeanIds", List.of("spring.bean:orderHandler@a", "spring.bean:orderHandlerB"));
        });
    }

    @Test
    void unresolvedReferenceMintsNothingAndReportsWhereItIs() {
        List<Link> links = extract(route("noSuchBean", "submit"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(links).isEmpty();
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(UNRESOLVED);
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(d.affectedArtifactIds()).containsExactly(ROUTE);
            assertThat(d.sourceLocation()).isEqualTo("config/routes.xml");
            assertThat(d.message()).contains("noSuchBean").contains("no indexed Java type").contains("spring.bean");
            assertThat(d.details()).isEqualTo(Map.of("entrypointId", ROUTE, "handlerRef", "noSuchBean",
                    "path", "config/routes.xml", "line", 4));
        });
    }

    @Test
    void unresolvedIsReportedEvenWithoutAMethod() {
        List<Link> links = extract(route("noSuchBean", null));

        assertThat(links).isEmpty();
        assertThat(sink).extracting(Diagnostic::code).containsExactly(UNRESOLVED);
    }

    @Test
    void beanWithoutAClassGetsOnlyTheBeanLink() {
        List<Link> links = extract(route("orderHandler", "submit"), xmlBean("orderHandler", null, List.of()));

        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo(BEAN_LINK);
            assertThat(l.fields()).isEmpty();
        });
        assertThat(sink).isEmpty();
    }

    @Test
    void beanWhoseClassLacksTheMethodGetsOnlyTheBeanLink() {
        List<Link> links = extract(route("orderHandler", "cancel"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(links).extracting(Link::type).containsExactly(BEAN_LINK);
        assertThat(sink).isEmpty();
    }

    @Test
    void twoBeansOfOneClassGiveOneHandledByLink() {
        List<Link> links = extract(route("orderHandler", "submit"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()),
                xmlBean("orderHandlerCopy", "com.acme.order.SubmitOrderHandler", List.of("orderHandler")),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", "boolean"));

        assertThat(links).extracting(Link::id).containsExactly(
                ROUTE + ":" + BEAN_LINK + ":spring.bean:orderHandler",
                ROUTE + ":" + BEAN_LINK + ":spring.bean:orderHandlerCopy",
                ROUTE + ":" + HANDLED_BY + ":java.method:com.acme.order.SubmitOrderHandler#submit()",
                ROUTE + ":" + HANDLED_BY + ":java.method:com.acme.order.SubmitOrderHandler#submit(boolean)");
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(AMBIGUOUS);
            assertThat(d.details()).containsEntry("candidateBeanIds",
                    List.of("spring.bean:orderHandler", "spring.bean:orderHandlerCopy"))
                    .doesNotContainKey("duplicateDeclarations");
        });
    }

    /** A bean id the core merged from several declarations: it carries {@code duplicateOccurrenceCount}. */
    private static Artifact mergedXmlBean(String id, String className, int occurrences) {
        Artifact bean = xmlBean(id, className, List.of());
        Map<String, Object> fields = new LinkedHashMap<>(bean.fields());
        fields.put("duplicateOccurrenceCount", occurrences);
        return new Artifact(bean.id(), bean.kind(), bean.module(), bean.name(), bean.qualifiedName(), bean.summary(),
                bean.searchableText(), bean.sourceLocation(), fields, bean.producer(), bean.generationId(),
                bean.evidence());
    }

    @Test
    void aBeanIdDeclaredMoreThanOnceIsAWarnAndLinksTheKeptDeclaration() {
        // The core keeps one declaration of a duplicate id; the others' classes are not on the artifact,
        // so the pick is reported rather than silent (final diff gate r2).
        List<Link> links = extract(route("orderHandler", "submit"),
                mergedXmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", 2),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(links).extracting(Link::id).containsExactly(
                ROUTE + ":" + BEAN_LINK + ":spring.bean:orderHandler",
                ROUTE + ":" + HANDLED_BY + ":java.method:com.acme.order.SubmitOrderHandler#submit()");
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(AMBIGUOUS);
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.affectedArtifactIds()).containsExactly(ROUTE);
            assertThat(d.details()).containsEntry("handlerRef", "orderHandler")
                    .containsEntry("candidateBeanIds", List.of("spring.bean:orderHandler"))
                    .containsEntry("duplicateDeclarations", Map.of("spring.bean:orderHandler", 2));
            assertThat(d.message()).contains("is declared 2 times", "the declaration the index keeps (least source location) only");
        });
    }

    private static Artifact xmlBeanAt(String path, String id, String className) {
        Artifact bean = xmlBean(id, className, List.of());
        Evidence ev = new Evidence("spring-beans", path == null ? "src/main/resources/beans.xml" : path, 7, 7, id,
                "Spring XML bean declaration", Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE);
        return new Artifact(bean.id(), bean.kind(), bean.module(), bean.name(), bean.qualifiedName(), bean.summary(),
                bean.searchableText(), path, bean.fields(), bean.producer(), bean.generationId(), List.of(ev));
    }

    @Test
    void aRawDuplicateIdKeepsTheLeastSourceLocationAndIsAWarn() {
        // The link pass runs before the core's dedup, so each declaration arrives as its own spring.bean.
        // The later file arrives first here; the kept one is still the least source location, as in the core.
        List<Link> links = extract(route("orderHandler", "submit"),
                xmlBeanAt("src/main/resources/more-beans.xml", "orderHandler", "com.acme.order.OtherHandler"),
                xmlBeanAt("src/main/resources/beans.xml", "orderHandler", "com.acme.order.SubmitOrderHandler"),
                xmlBeanAt("src/test/resources/beans.xml", "orderHandler", "com.acme.order.OtherHandler"),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""),
                javaMethod("com.acme.order.OtherHandler", "submit", ""));

        assertThat(links).extracting(Link::id).containsExactly(
                ROUTE + ":" + BEAN_LINK + ":spring.bean:orderHandler",
                ROUTE + ":" + HANDLED_BY + ":java.method:com.acme.order.SubmitOrderHandler#submit()");
        assertThat(links.get(0).fields()).containsEntry("className", "com.acme.order.SubmitOrderHandler");
        assertThat(sink).singleElement().satisfies(d -> assertThat(d.details())
                .containsEntry("candidateBeanIds", List.of("spring.bean:orderHandler"))
                .containsEntry("duplicateDeclarations", Map.of("spring.bean:orderHandler", 3)));
    }

    @Test
    void aSharedNameAndAMergedIdAreOneWarnNamingBoth() {
        List<Link> links = extract(route("orderHandler", null),
                mergedXmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", 3),
                xmlBean("orderHandlerCopy", "com.acme.order.OtherHandler", List.of("orderHandler")));

        assertThat(targets(links, BEAN_LINK)).containsExactly("spring.bean:orderHandler", "spring.bean:orderHandlerCopy");
        assertThat(sink).singleElement().satisfies(d -> assertThat(d.details())
                .containsEntry("candidateBeanIds", List.of("spring.bean:orderHandler", "spring.bean:orderHandlerCopy"))
                .containsEntry("duplicateDeclarations", Map.of("spring.bean:orderHandler", 3)));
    }

    @Test
    void aBeanDeclaredOnceCarriesNoDuplicateCountAndGivesNoWarn() {
        extract(route("orderHandler", "submit"), mergedXmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", 1),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(sink).isEmpty();
    }

    @Test
    void binaryAndDottedClassesReachingOneMethodGiveOneHandledByLink() {
        // The class set keeps the two spellings apart; both scans land on the dotted method id, and the
        // link-id de-duplication keeps one link (the '$' bean's, retried dotted, which sorts first).
        List<Link> links = extract(route("submitStep", "run"),
                xmlBean("submitStep", "com.acme.order.Steps$Submit", List.of()),
                xmlBean("submitStepDotted", "com.acme.order.Steps.Submit", List.of("submitStep")),
                javaMethod("com.acme.order.Steps.Submit", "run", ""));

        assertThat(targets(links, BEAN_LINK)).containsExactly("spring.bean:submitStep", "spring.bean:submitStepDotted");
        assertThat(links.stream().filter(l -> l.type().equals(HANDLED_BY))).singleElement().satisfies(l -> {
            assertThat(l.targetId()).isEqualTo("java.method:com.acme.order.Steps.Submit#run()");
            assertThat(l.id()).isEqualTo(ROUTE + ":" + HANDLED_BY + ":java.method:com.acme.order.Steps.Submit#run()");
            assertThat(l.reason()).contains("(com.acme.order.Steps.Submit)");
        });
        assertThat(links).hasSize(3);
    }

    @Test
    void serviceKindUsesItsOwnHandledByAndTheSharedBeanLink() {
        String service = "entrypoint.profile.service:config/services.xml#createOrder";
        List<Link> links = extract(route("entrypoint.profile.service", service, "orderService", "create"),
                xmlBean("orderService", "com.acme.order.OrderService", List.of()),
                javaMethod("com.acme.order.OrderService", "create", ""));

        assertThat(links).extracting(Link::type)
                .containsExactlyInAnyOrder(BEAN_LINK, "entrypoint.profile.service.handled_by");
    }

    @Test
    void serviceKindMissIsReportedAgainstTheService() {
        String service = "entrypoint.profile.service:config/services.xml#createOrder";
        List<Link> links = extract(route("entrypoint.profile.service", service, "noSuchService", "create"),
                javaMethod("com.acme.order.OrderService", "create", ""));

        assertThat(links).isEmpty();
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(UNRESOLVED);
            assertThat(d.affectedArtifactIds()).containsExactly(service);
            assertThat(d.details()).containsEntry("entrypointId", service).containsEntry("handlerRef", "noSuchService");
        });
    }

    @Test
    void classOnlyElementWhoseClassIsIndexedMintsNothingAndReportsNothing() {
        // HEAD had no handler at all for a method-less element; with the class indexed it stays at the class
        // tier, which mints only with a method.
        List<Link> links = extract(route("com.acme.order.OrderEvents", null),
                xmlBean("com.acme.order.OrderEvents", "com.acme.order.OtherHandler", List.of()),
                javaClass("com.acme.order.OrderEvents"),
                javaMethod("com.acme.order.OrderEvents", "submit", ""));

        assertThat(links).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void otherProducersAndBlankReferencesAreIgnored() {
        Artifact foreign = new Artifact("entrypoint.profile:x#y", "entrypoint.profile", "root", "y", "y", "s", "s",
                "x:L1", Map.of("handlerType", "orderHandler"), "other-plugin", "gen-1", List.of(BEAN_EVIDENCE));
        List<Link> links = extract(foreign, route("  ", null),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()));

        assertThat(links).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void everyTargetIsAnIndexedArtifact() {
        List<Artifact> all = List.of(route("orderHandler", "submit"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of("submitHandler")),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""),
                route("entrypoint.profile", "entrypoint.profile:config/routes.xml#other", "noSuchBean", "x"));
        Set<String> ids = all.stream().map(Artifact::id).collect(Collectors.toSet());

        List<Link> links = extractor.extract(all, sink::add);

        assertThat(links).isNotEmpty().allSatisfy(l -> {
            assertThat(ids).contains(l.sourceId());
            assertThat(ids).contains(l.targetId());
        });
    }

    @Test
    void theSinkFreeOverloadMintsTheSameLinks() {
        List<Artifact> all = List.of(route("orderHandler", "submit"),
                xmlBean("orderHandler", "com.acme.order.SubmitOrderHandler", List.of()),
                javaMethod("com.acme.order.SubmitOrderHandler", "submit", ""));

        assertThat(extractor.extract(all)).isEqualTo(extractor.extract(all, sink::add));
    }
}
