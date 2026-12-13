package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.plugin.sdk.XmlStaxStackParser;
import io.effective.retrieval.core.api.plugin.sdk.XmlStaxVisitor;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Feature 261/262 — the constrained declarative selector evaluated over the XXE-hardened
 * {@code XmlStaxStackParser} stream. Element matching is by LOCAL NAME (namespace-insensitive — the SDK path
 * carries local names only); {@code where} filters are attribute matching (AND, a missing attribute fails the
 * filter), each filter value being a SET of acceptable values (Feature 262 list-valued {@code where};
 * scalar = singleton set); child navigation is at most ONE level ({@code handler.childElement} or
 * {@code join.childElement}).
 *
 * <p>Feature 262: a rule carries EITHER a handler descriptor (the handler element is the FIRST passing child
 * — direct/service shape) OR a join descriptor (the joined service name is read from the FIRST passing child's
 * {@code nameAttribute} — service-route shape). The selector also surfaces the matched element's
 * {@code engine} + first-present declared-target attribute (service shape).
 *
 * <p>Malformed/blocked XML surfaces as an {@link XMLStreamException}; DTDs and external entities are rejected
 * by the SDK parser (SUPPORT_DTD=false, external entities off) — no entity expansion, no network/file fetch.
 */
public final class XmlSelectorMatcher {

    /**
     * One matched config element with its resolved id values, url value, start/true-end lines, the resolved
     * handler (or null), the joined service name (or null — Feature 262), and the service engine + declared
     * target (or null — Feature 262). {@code elementEndLine} is the StAX {@code END_ELEMENT} line of the
     * matched element — the TRUE end line (FR-017).
     *
     * <p>Feature 262 FR-003a: {@code childElementMatched} reports whether a one-level child element passing
     * the handler/join {@code where} was actually found — the predicate that GATES the route artifact MINT
     * (a {@code childElement}-bearing handler/join mints only when its child is present). It is distinct from
     * {@code handler != null}: a child-handler may be FOUND but yield a null {@code handler} when the
     * class/method attribute is absent (the 261 zero-match path, which still mints). For rules with NO
     * {@code childElement} (the service-def direct-handler shape) this flag is unused — those mint
     * unconditionally (the engine {@code where} gates only the handler LINK, not the mint).
     */
    public record Match(List<String> idValues, String urlValue, int elementLine, int elementEndLine,
            HandlerMatch handler, String serviceName, String engine, String declaredTarget,
            boolean childElementMatched) {
        public Match {
            // idValues may contain nulls (absent attribute → ~none~ sentinel at id-composition time), so we
            // keep a null-tolerant unmodifiable copy (List.copyOf rejects nulls).
            idValues = java.util.Collections.unmodifiableList(
                    new ArrayList<>(idValues == null ? List.of() : idValues));
        }
    }

    /**
     * The resolved handler: the class attribute's value (a class name, or since feature 510 possibly a bean
     * name, resolved in the link pass) + the bare method name, or null when the rule names no method attribute
     * or the element lacks it (feature 510) + the 1-based start line of the handler element +
     * its true END line. {@code handlerEndLine} is the StAX {@code END_ELEMENT} line of the handler element
     * (for a self-closing {@code <event .../>}, the start tag's last line, which is the start line only
     * when the tag fits on one line; since feature 504 the start line is the opening {@code <}'s line).
     */
    public record HandlerMatch(String fqcn, String methodName, int handlerLine, int handlerEndLine) {
    }

    public List<Match> match(byte[] xml, EntrypointXmlRule rule) throws XMLStreamException {
        List<Match> matches = new ArrayList<>();
        try (InputStream in = new ByteArrayInputStream(xml)) {
            XmlStaxStackParser.parse(in, new RuleVisitor(rule, matches));
        } catch (IOException ex) {
            // ByteArrayInputStream#close does not throw; defensive.
            throw new XMLStreamException("I/O error during parse: " + ex.getMessage(), ex);
        }
        return matches;
    }

    private static String localName(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    /**
     * Feature 262: a {@code where} filter passes when every key's attribute value is present AND is a member
     * of that key's acceptable-value set. A scalar filter is a singleton set; a list filter
     * ({@code type:[service, service-multi]}) accepts any listed value.
     */
    private static boolean whereMatches(XMLStreamReader reader, Map<String, List<String>> where) {
        for (Map.Entry<String, List<String>> filter : where.entrySet()) {
            String value = reader.getAttributeValue(null, filter.getKey());
            if (value == null || !filter.getValue().contains(value)) {
                return false;
            }
        }
        return true;
    }

    private static final class RuleVisitor implements XmlStaxVisitor {
        private final EntrypointXmlRule rule;
        private final List<Match> matches;
        // The in-progress matched element (one at a time; the matched element is not itself nested in this
        // grammar) — its path, captured id/url values, line, the first resolved handler/join (if any).
        private PendingMatch pending;

        RuleVisitor(EntrypointXmlRule rule, List<Match> matches) {
            this.rule = rule;
            this.matches = matches;
        }

        @Override
        public void onElementStart(String path, XMLStreamReader reader, int lineNumber) {
            if (pending == null) {
                if (localName(path).equals(rule.element()) && whereMatches(reader, rule.where())) {
                    pending = capture(path, reader, lineNumber);
                }
                return;
            }
            // Inside a matched element: look for the handler element OR the join child (one-level nav).
            if (rule.isJoinRule()) {
                lookForJoinChild(path, reader);
                return;
            }
            String child = rule.handler().childElement();
            if (child == null || pending.handler != null && pending.handler.methodName() != null) {
                return; // no child nav, or already resolved the first passing handler with its method.
            }
            String expectedChildPath = pending.path + "/" + child;
            if (path.equals(expectedChildPath) && whereMatches(reader, rule.handler().where())) {
                // FR-003a: a matching child element was FOUND — gates the route MINT, regardless of whether
                // the handler class/method attrs resolve (an absent class/method is the 261 zero-match path,
                // which still mints).
                pending.childElementMatched = true;
                HandlerMatch handler = readHandler(reader, lineNumber, lineNumber);
                // Feature 510 (FR-002, final diff gate Opus r1): before 510 a child without the method attribute
                // was no handler, so a later sibling with both won. That preference is kept: a class-only child
                // is held only until a sibling with class and method appears, which replaces it.
                if (handler != null && (pending.handler == null || handler.methodName() != null)) {
                    pending.handler = handler;
                    pending.handlerPath = expectedChildPath;
                }
            }
        }

        private void lookForJoinChild(String path, XMLStreamReader reader) {
            if (pending.serviceName != null) {
                return; // first passing join child wins.
            }
            EntrypointXmlRule.JoinDescriptor join = rule.join();
            String expectedChildPath = pending.path + "/" + join.childElement();
            if (path.equals(expectedChildPath) && whereMatches(reader, join.where())) {
                // FR-003a: a matching join child was FOUND — gates the service-route MINT (independent of
                // whether the joined name attr is present; a blank name still counts as a matched child).
                pending.childElementMatched = true;
                String name = reader.getAttributeValue(null, join.nameAttribute());
                if (name != null && !name.isBlank()) {
                    pending.serviceName = name.trim();
                }
            }
        }

        @Override
        public void onElementEnd(String path, int lineNumber) {
            if (pending == null) {
                return;
            }
            // Finalize the child-handler element's TRUE end line (self-closing → the start tag's last line).
            if (pending.handler != null && pending.handlerPath != null && path.equals(pending.handlerPath)) {
                pending.handler = new HandlerMatch(pending.handler.fqcn(), pending.handler.methodName(),
                        pending.handler.handlerLine(), lineNumber);
                pending.handlerPath = null; // first close wins (handler is the first passing child).
                return;
            }
            if (path.equals(pending.path)) {
                HandlerMatch handler = pending.handler;
                if (handler != null && !rule.isJoinRule() && rule.handler().childElement() == null) {
                    handler = new HandlerMatch(handler.fqcn(), handler.methodName(), handler.handlerLine(),
                            lineNumber);
                }
                matches.add(new Match(pending.idValues, pending.urlValue, pending.line, lineNumber, handler,
                        pending.serviceName, pending.engine, pending.declaredTarget,
                        pending.childElementMatched));
                pending = null;
            }
        }

        private PendingMatch capture(String path, XMLStreamReader reader, int line) {
            PendingMatch p = new PendingMatch();
            p.path = path;
            p.line = line;
            for (String idAttr : rule.idAttributes()) {
                p.idValues.add(reader.getAttributeValue(null, idAttr)); // null = absent → ~none~ later.
            }
            if (rule.urlAttribute() != null) {
                p.urlValue = reader.getAttributeValue(null, rule.urlAttribute());
            }
            // Feature 262: capture the service engine + first-present declared-target attribute (service shape;
            // both read from the matched element itself).
            if (rule.engineAttribute() != null) {
                String engine = reader.getAttributeValue(null, rule.engineAttribute());
                if (engine != null && !engine.isBlank()) {
                    p.engine = engine.trim();
                }
            }
            for (String targetAttr : rule.declaredTargetAttributes()) {
                String value = reader.getAttributeValue(null, targetAttr);
                if (value != null && !value.isBlank()) {
                    p.declaredTarget = value.trim();
                    break; // first present wins (default-entity-name before location, per rule order).
                }
            }
            // No-childElement handler → read the handler attrs from the matched element itself (direct shape).
            if (!rule.isJoinRule() && rule.handler().childElement() == null
                    && whereMatches(reader, rule.handler().where())) {
                p.handler = readHandler(reader, line, line);
            }
            return p;
        }

        private HandlerMatch readHandler(XMLStreamReader reader, int startLine, int endLine) {
            String fqcn = reader.getAttributeValue(null, rule.handler().classAttribute());
            if (fqcn == null || fqcn.isBlank()) {
                return null; // class absent → child-handler miss (entrypoint minted, no handler).
            }
            // Feature 510 (FR-002): the class is kept without a method, so the link pass can still resolve a
            // handler named by bean id; a blank method value counts as absent.
            String methodAttribute = rule.handler().methodAttribute();
            String method = methodAttribute == null ? null : reader.getAttributeValue(null, methodAttribute);
            return new HandlerMatch(fqcn.trim(), method == null || method.isBlank() ? null : method.trim(),
                    startLine, endLine);
        }
    }

    private static final class PendingMatch {
        String path;
        int line;
        final List<String> idValues = new ArrayList<>();
        String urlValue;
        HandlerMatch handler;
        String handlerPath; // the resolved handler element's path, until its end line is finalized.
        String serviceName; // Feature 262: the joined service name (join shape).
        String engine; // Feature 262: the service engine (service shape).
        String declaredTarget; // Feature 262: the first-present declared-target value (service shape).
        boolean childElementMatched; // Feature 262 FR-003a: a childElement-bearing handler/join child matched.
    }
}
