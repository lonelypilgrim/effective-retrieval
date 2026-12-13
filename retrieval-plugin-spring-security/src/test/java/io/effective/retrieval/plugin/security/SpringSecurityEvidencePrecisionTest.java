package io.effective.retrieval.plugin.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 338: both derived sites in this module copy a line from the SOURCE {@code security.rule}
 * artifact, and both used to reach a hardcoded {@code 1} when the rule located none. That 1 is
 * textually indistinguishable from a rule genuinely declared on line 1, so an unconditional
 * {@code EXACT_LINE} turned "we never found this" into "it is exactly here".
 *
 * <p>Each pair of cells pins the member on both provenance branches. The fallback cells additionally
 * pin the emitted pair at {@code (1, 1)}: the split changes what is claimed, never where a consumer is
 * sent (SC-010/RC-002).
 */
class SpringSecurityEvidencePrecisionTest {

    private static final String SECURITY_XML = "src/main/resources/applicationContext-security.xml";

    @Test
    void protectsLinkOverALocatedRuleDeclaresExactLine() {
        Link link = new SpringProtectsLinkExtractor()
                .extract(List.of(rule(27)), List.of(action()))
                .getFirst();

        Evidence evidence = link.evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_LINE);
        assertThat(evidence.lineStart()).isEqualTo(27);
        assertThat(evidence.lineEnd()).isEqualTo(27);
    }

    @Test
    void protectsLinkOverAnUnlocatedRuleDeclaresFileLevelAndStillEmitsTheHardcodedOne() {
        Link link = new SpringProtectsLinkExtractor()
                .extract(List.of(rule(null)), List.of(action()))
                .getFirst();

        Evidence evidence = link.evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        // Unchanged from the pre-338 behaviour: the placeholder 1 is still what is served. The member
        // is the only thing that now distinguishes it from a rule really declared on line 1.
        assertThat(evidence.lineStart()).isEqualTo(1);
        assertThat(evidence.lineEnd()).isEqualTo(1);
    }

    @Test
    void migrationRiskOverALocatedRuleDeclaresExactLine() {
        Artifact risk = SpringSecurityRuleExtractor.securityRuleRisk(rule(41));

        Evidence evidence = risk.evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_LINE);
        assertThat(evidence.lineStart()).isEqualTo(41);
        assertThat(evidence.lineEnd()).isEqualTo(41);
    }

    @Test
    void migrationRiskOverAnUnlocatedRuleDeclaresFileLevelAndStillEmitsTheHardcodedOne() {
        Artifact risk = SpringSecurityRuleExtractor.securityRuleRisk(rule(null));

        Evidence evidence = risk.evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.lineStart()).isEqualTo(1);
        assertThat(evidence.lineEnd()).isEqualTo(1);
    }

    /**
     * An Artifact may never carry an empty evidence list, so the reachable "no located line" case is a
     * rule whose evidence exists but carries a null {@code lineStart}.
     */
    private static Artifact rule(Integer line) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pattern", "/admin/**");
        return new Artifact("security.rule:admin", "security.rule", "root", "admin",
                "security.rule:admin", "Security rule", "rule", SECURITY_XML, fields,
                "spring-security", "artifacts-1",
                List.of(new Evidence("spring-security", SECURITY_XML, line, line, "", "intercept-url",
                        Confidence.EXACT)));
    }

    private static Artifact action() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", "/admin/customers");
        fields.put("type", "com.example.Action");
        return new Artifact("struts.action:customers", "struts.action", "root", "/admin/customers",
                "/admin/customers", "Struts action", "/admin/customers",
                "src/main/resources/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "src/main/resources/struts.xml", 4, 4, "", "action",
                        Confidence.EXACT)));
    }
}
