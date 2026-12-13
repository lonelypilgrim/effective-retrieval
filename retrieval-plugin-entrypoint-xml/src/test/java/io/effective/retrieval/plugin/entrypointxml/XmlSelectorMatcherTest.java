package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLStreamException;
import org.junit.jupiter.api.Test;

/**
 * Feature 261 (T020, US1) — the declarative XML selector over the XXE-hardened {@code XmlStaxStackParser}:
 * local-name (namespace-insensitive) element match incl. a default-namespace OFBiz fixture; {@code where}
 * exact attr-equality filters (match/no-match/missing-attr); one-level {@code childElement} navigation;
 * a child-handler miss (no child passes {@code where}, or class/method absent) → matched element but no
 * handler. Exact assertions.
 */
class XmlSelectorMatcherTest {

    private final XmlSelectorMatcher matcher = new XmlSelectorMatcher();

    private static byte[] bytes(String xml) {
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    private static EntrypointXmlRule rule(Map<String, String> where, List<String> idAttrs,
            String urlAttr, EntrypointXmlRule.HandlerDescriptor handler) {
        return new EntrypointXmlRule("r", List.of("**/c.xml"), "request-map", where, idAttrs, urlAttr,
                handler);
    }

    private static EntrypointXmlRule.HandlerDescriptor handler(String childElement,
            Map<String, String> where, String classAttr, String methodAttr) {
        return EntrypointXmlRule.HandlerDescriptor.scalar(childElement, where, classAttr, methodAttr);
    }

    @Test
    void matchesByLocalNameInDefaultNamespace() throws XMLStreamException {
        // OFBiz controllers declare a default namespace; a namespace-naive match would yield zero.
        String xml = "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                + "  <request-map uri=\"/foo\" method=\"get\">\n"
                + "    <event type=\"java\" path=\"com.x.H\" invoke=\"doFoo\"/>\n"
                + "  </request-map>\n"
                + "</site-conf>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri", "method"), "uri",
                        handler("event", Map.of("type", "java"), "path", "invoke")));

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.idValues()).containsExactly("/foo", "get");
            assertThat(m.urlValue()).isEqualTo("/foo");
            assertThat(m.elementLine()).isEqualTo(2);
            // FR-017: the matched element spans lines 2..4 — the TRUE end line is captured, never fabricated.
            assertThat(m.elementEndLine()).isEqualTo(4);
            assertThat(m.handler()).isNotNull();
            assertThat(m.handler().fqcn()).isEqualTo("com.x.H");
            assertThat(m.handler().methodName()).isEqualTo("doFoo");
            assertThat(m.handler().handlerLine()).isEqualTo(3);
            // Self-closing <event/> on line 3 → end line equals start line (still accurate, not fabricated).
            assertThat(m.handler().handlerEndLine()).isEqualTo(3);
        });
    }

    @Test
    void whereFilterMatchesNoMatchAndMissingAttr() throws XMLStreamException {
        String xml = "<root>\n"
                + "  <request-map uri=\"/a\" kind=\"public\"><event type=\"java\" path=\"c.A\" invoke=\"a\"/></request-map>\n"
                + "  <request-map uri=\"/b\" kind=\"private\"><event type=\"java\" path=\"c.B\" invoke=\"b\"/></request-map>\n"
                + "  <request-map uri=\"/c\"><event type=\"java\" path=\"c.C\" invoke=\"c\"/></request-map>\n"
                + "</root>\n";

        // where kind=public: only /a matches; /b is wrong value; /c is missing the attr (no match).
        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of("kind", "public"), List.of("uri"), "uri",
                        handler("event", Map.of(), "path", "invoke")));

        assertThat(matches).extracting(m -> m.idValues().get(0)).containsExactly("/a");
    }

    @Test
    void absentIdAttributeIsRepresentedAsNull() throws XMLStreamException {
        String xml = "<root><request-map uri=\"/a\"><event path=\"c.A\" invoke=\"a\"/></request-map></root>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri", "method"), "uri",
                        handler("event", Map.of(), "path", "invoke")));

        assertThat(matches).singleElement().satisfies(m ->
                assertThat(m.idValues()).containsExactly("/a", null));
    }

    @Test
    void oneLevelChildNavigationSelectsFirstPassingChild() throws XMLStreamException {
        // Two children; only the second passes where(type=java) → its class/method are read.
        String xml = "<root>\n"
                + "  <request-map uri=\"/a\">\n"
                + "    <event type=\"groovy\" path=\"c.G\" invoke=\"g\"/>\n"
                + "    <event type=\"java\" path=\"c.J\" invoke=\"j\"/>\n"
                + "  </request-map>\n"
                + "</root>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri"), "uri",
                        handler("event", Map.of("type", "java"), "path", "invoke")));

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.handler()).isNotNull();
            assertThat(m.handler().fqcn()).isEqualTo("c.J");
            assertThat(m.handler().methodName()).isEqualTo("j");
        });
    }

    @Test
    void childHandlerMissWhenNoChildPassesWhereYieldsNullHandler() throws XMLStreamException {
        String xml = "<root><request-map uri=\"/a\">"
                + "<event type=\"groovy\" path=\"c.G\" invoke=\"g\"/></request-map></root>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri"), "uri",
                        handler("event", Map.of("type", "java"), "path", "invoke")));

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.idValues()).containsExactly("/a");
            assertThat(m.handler()).isNull(); // entrypoint minted, no handler → unresolved at trace.
        });
    }

    @Test
    void childHandlerMissWhenClassAttrAbsentYieldsNullHandler() throws XMLStreamException {
        // Feature 510: only an absent CLASS is a miss; an absent method keeps the class (see the 510 cases below).
        String xml = "<root><request-map uri=\"/a\">"
                + "<event type=\"java\" invoke=\"go\"/></request-map></root>\n"; // no path attr.

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri"), "uri",
                        handler("event", Map.of("type", "java"), "path", "invoke")));

        assertThat(matches).singleElement().satisfies(m -> assertThat(m.handler()).isNull());
    }

    @Test
    void noChildElementReadsHandlerFromMatchedElementItself() throws XMLStreamException {
        String xml = "<root><action path=\"com.x.H\" invoke=\"go\" name=\"/a\"/></root>\n";

        EntrypointXmlRule selfRule = new EntrypointXmlRule("r", List.of("**/c.xml"), "action", Map.of(),
                List.of("name"), "name", handler(null, Map.of(), "path", "invoke"));
        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml), selfRule);

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.handler()).isNotNull();
            assertThat(m.handler().fqcn()).isEqualTo("com.x.H");
            assertThat(m.handler().methodName()).isEqualTo("go");
        });
    }

    @Test
    void malformedXmlThrowsXmlStreamException() {
        byte[] malformed = bytes("<root><request-map uri=\"/a\"></root>\n"); // unclosed request-map.

        org.junit.jupiter.api.Assertions.assertThrows(XMLStreamException.class, () ->
                matcher.match(malformed, rule(Map.of(), List.of("uri"), "uri",
                        handler("event", Map.of(), "path", "invoke"))));
    }

    // ----------------------------------------------------------------- Feature 262 (T021)

    private static EntrypointXmlRule joinRule(Map<String, List<String>> joinWhere) {
        EntrypointXmlRule.JoinDescriptor join = new EntrypointXmlRule.JoinDescriptor(
                "event", joinWhere, "invoke", "entrypoint.profile.service");
        return new EntrypointXmlRule("route", "entrypoint.profile.service_route",
                List.of("**/controller.xml"), "request-map", Map.of(), List.of("uri", "method"), "uri",
                null, join, null, List.of(), null);
    }

    private static EntrypointXmlRule serviceRule() {
        EntrypointXmlRule.HandlerDescriptor handler = EntrypointXmlRule.HandlerDescriptor.scalar(
                null, Map.of("engine", "java"), "location", "invoke");
        return new EntrypointXmlRule("svc", "entrypoint.profile.service", List.of("**/*services*.xml"),
                "service", Map.of(), List.of("name"), null, handler, null, "engine",
                List.of("default-entity-name", "location"), null);
    }

    @Test
    void listValuedWhereMatchesEitherEventType() throws XMLStreamException {
        // A service-route join rule selects events whose type is service OR service-multi.
        String xml = "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                + "  <request-map uri=\"/a\">\n"
                + "    <event type=\"service\" invoke=\"createFoo\"/>\n"
                + "  </request-map>\n"
                + "  <request-map uri=\"/b\">\n"
                + "    <event type=\"service-multi\" invoke=\"batchBar\"/>\n"
                + "  </request-map>\n"
                + "  <request-map uri=\"/c\">\n"
                + "    <event type=\"java\" path=\"c.X\" invoke=\"x\"/>\n"
                + "  </request-map>\n"
                + "</site-conf>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                joinRule(Map.of("type", List.of("service", "service-multi"))));

        // /a (service) and /b (service-multi) match; /c (java) does NOT carry a join name.
        assertThat(matches).hasSize(3);
        assertThat(matches).filteredOn(m -> m.serviceName() != null)
                .extracting(XmlSelectorMatcher.Match::serviceName)
                .containsExactly("createFoo", "batchBar");
    }

    @Test
    void joinRuleCapturesTheInvokeNameFromTheFirstPassingEvent() throws XMLStreamException {
        String xml = "<root>\n"
                + "  <request-map uri=\"/x\" method=\"post\">\n"
                + "    <event type=\"service\" invoke=\"doIt\"/>\n"
                + "  </request-map>\n"
                + "</root>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                joinRule(Map.of("type", List.of("service"))));

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.idValues()).containsExactly("/x", "post");
            assertThat(m.serviceName()).isEqualTo("doIt");
            assertThat(m.handler()).isNull(); // a join rule mints no handler.
        });
    }

    @Test
    void serviceRuleCapturesEngineAndDeclaredTargetEntityName() throws XMLStreamException {
        // services.xml carries NO default namespace; the <service> matches by LOCAL name.
        String xml = "<services>\n"
                + "  <service name=\"createFoo\" engine=\"entity-auto\" default-entity-name=\"Foo\"/>\n"
                + "</services>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml), serviceRule());

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.idValues()).containsExactly("createFoo");
            assertThat(m.engine()).isEqualTo("entity-auto");
            // declaredTarget = default-entity-name (present) wins over location (absent).
            assertThat(m.declaredTarget()).isEqualTo("Foo");
            assertThat(m.handler()).isNull(); // engine != java → handler where(engine=java) fails.
        });
    }

    @Test
    void serviceRuleJavaEngineCapturesHandlerAndDeclaredTargetIsLocation() throws XMLStreamException {
        String xml = "<services>\n"
                + "  <service name=\"createBar\" engine=\"java\" "
                + "location=\"com.x.Bar\" invoke=\"create\"/>\n"
                + "</services>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml), serviceRule());

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.engine()).isEqualTo("java");
            // No default-entity-name → declaredTarget falls back to location.
            assertThat(m.declaredTarget()).isEqualTo("com.x.Bar");
            assertThat(m.handler()).isNotNull();
            assertThat(m.handler().fqcn()).isEqualTo("com.x.Bar");
            assertThat(m.handler().methodName()).isEqualTo("create");
        });
    }

    @Test
    void serviceRuleWithNeitherEntityNameNorLocationHasEngineOnlyNoDeclaredTarget()
            throws XMLStreamException {
        String xml = "<services>\n"
                + "  <service name=\"group1\" engine=\"group\"/>\n"
                + "</services>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml), serviceRule());

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.engine()).isEqualTo("group");
            assertThat(m.declaredTarget()).isNull(); // neither attr present → absent.
            assertThat(m.handler()).isNull();
        });
    }

    // ----------------------------------------------------------------- Feature 510 (T003, FR-002)

    @Test
    void classOnlyDirectHandlerYieldsAHandlerWithANullMethod() throws XMLStreamException {
        // The gap-G4 route: the element names its handler bean and no method; the rule has no methodAttribute.
        String xml = "<routes>\n"
                + "  <route name=\"submitOrder\" handler=\" orderHandler \"/>\n"
                + "</routes>\n";
        EntrypointXmlRule rule = new EntrypointXmlRule("r", List.of("**/routes.xml"), "route", Map.of(),
                List.of("name"), null, handler(null, Map.of(), "handler", null));

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml), rule);

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.idValues()).containsExactly("submitOrder");
            assertThat(m.handler()).isEqualTo(new XmlSelectorMatcher.HandlerMatch("orderHandler", null, 2, 2));
        });
    }

    @Test
    void childHandlerMissingTheRulesMethodAttributeKeepsItsClass() throws XMLStreamException {
        // The rule names a method attribute, but this element lacks it: the class is still captured (HEAD
        // dropped the whole handler), with the child element's own line range.
        String xml = "<root>\n"
                + "  <request-map uri=\"/a\">\n"
                + "    <event type=\"java\"\n"
                + "           path=\"orderHandler\"/>\n"
                + "  </request-map>\n"
                + "</root>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri"), "uri", handler("event", Map.of("type", "java"), "path", "invoke")));

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.childElementMatched()).isTrue();
            assertThat(m.handler()).isEqualTo(new XmlSelectorMatcher.HandlerMatch("orderHandler", null, 3, 4));
        });
    }

    @Test
    void blankMethodValueIsTreatedAsAbsentAndBlankClassStillMeansNoHandler() throws XMLStreamException {
        String xml = "<root>\n"
                + "  <request-map uri=\"/a\"><event path=\"orderHandler\" invoke=\"  \"/></request-map>\n"
                + "  <request-map uri=\"/b\"><event path=\" \" invoke=\"go\"/></request-map>\n"
                + "</root>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri"), "uri", handler("event", Map.of(), "path", "invoke")));

        assertThat(matches).hasSize(2);
        assertThat(matches.get(0).handler()).isEqualTo(new XmlSelectorMatcher.HandlerMatch("orderHandler", null, 2, 2));
        assertThat(matches.get(1).handler()).isNull();
    }

    @Test
    void aLaterSiblingWithClassAndMethodReplacesAnEarlierClassOnlyChild() throws XMLStreamException {
        // HEAD skipped a child without the method attribute, so the later full sibling won; 510 keeps that.
        String xml = "<root>\n"
                + "  <request-map uri=\"/a\"><event path=\"a.A\"/><event path=\"b.B\" invoke=\"go\"/></request-map>\n"
                + "  <request-map uri=\"/b\"><event path=\"b.B\" invoke=\"go\"/><event path=\"a.A\"/></request-map>\n"
                + "  <request-map uri=\"/c\"><event path=\"a.A\"/><event path=\"c.C\"/></request-map>\n"
                + "  <request-map uri=\"/d\"><event path=\"b.B\" invoke=\"go\"/>\n"
                + "    <event path=\"c.C\" invoke=\"run\"/></request-map>\n"
                + "</root>\n";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri"), "uri", handler("event", Map.of(), "path", "invoke")));

        assertThat(matches).extracting(XmlSelectorMatcher.Match::handler).containsExactly(
                new XmlSelectorMatcher.HandlerMatch("b.B", "go", 2, 2),
                new XmlSelectorMatcher.HandlerMatch("b.B", "go", 3, 3),
                new XmlSelectorMatcher.HandlerMatch("a.A", null, 4, 4),
                new XmlSelectorMatcher.HandlerMatch("b.B", "go", 5, 5));
    }

    @Test
    void withoutAMethodAttributeInTheRuleTheFirstClassChildIsTheHandler() throws XMLStreamException {
        String xml = "<root><request-map uri=\"/a\"><event path=\"a.A\" invoke=\"go\"/><event path=\"b.B\"/>"
                + "</request-map></root>";

        List<XmlSelectorMatcher.Match> matches = matcher.match(bytes(xml),
                rule(Map.of(), List.of("uri"), "uri", handler("event", Map.of(), "path", null)));

        assertThat(matches).singleElement().satisfies(m ->
                assertThat(m.handler()).isEqualTo(new XmlSelectorMatcher.HandlerMatch("a.A", null, 1, 1)));
    }
}
