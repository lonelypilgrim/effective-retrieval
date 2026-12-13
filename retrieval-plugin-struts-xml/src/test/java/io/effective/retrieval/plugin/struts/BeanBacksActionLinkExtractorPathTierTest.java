package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 070 — OPT-IN tier 3: action {@code path} → spring.bean {@code name}
 * (Struts 1 + Spring DelegatingActionProxy convention). Verifies opt-in behavior,
 * strict no-regression / no-supersede against tiers 0–2, pattern scoping, and
 * ambiguity, with exact assertions.
 */
class BeanBacksActionLinkExtractorPathTierTest {

    private final BeanBacksActionLinkExtractor extractor = new BeanBacksActionLinkExtractor();

    // ---- US1: resolve path-wired actions when opted in ----

    @Test
    void enabledResolvesActionPathToBeanNameAsInferred() {
        // path=/sign, type=reviewAction (no bean id/className "reviewAction"); bean name "/sign".
        Artifact action = action("/sign", "reviewAction", null);
        Artifact bean = beanNamed("spring.bean:/sign", "/sign", "com.example.web.ReviewAction");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean),
                settings(true, List.of("/**")), diags::add);

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.targetId()).isEqualTo("spring.bean:/sign");
        assertThat(link.type()).isEqualTo("bean.backs_action");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        // The convention text is recorded on the link evidence reason (the link's
        // own reason is the producer's generic "Action … backed by …" string).
        assertThat(link.evidence().get(0).reason()).contains("action-path/bean-name convention");
        assertThat(diags).noneMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    @Test
    void disabledDoesNotResolvePathAndStillEmitsUnresolved() {
        Artifact action = action("/sign", "reviewAction", null);
        Artifact bean = beanNamed("spring.bean:/sign", "/sign", "com.example.web.ReviewAction");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean),
                settings(false, List.of("/**")), diags::add);

        assertThat(links).isEmpty();
        assertThat(diags).anyMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    @Test
    void defaultSettingsResolveByActionPath() {
        // Feature 079: StrutsSettings.DEFAULT is now ON, so the no-arg extract(...) overload resolves
        // the action-path/bean-name convention by default.
        Artifact action = action("/sign", "reviewAction", null);
        Artifact bean = beanNamed("spring.bean:/sign", "/sign", "com.example.web.ReviewAction");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean), diags::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:/sign");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(diags).noneMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    @Test
    void explicitlyDisablingTurnsOffThePathTier() {
        // The opt-OUT path: resolveByActionPath: false restores the pre-079 behavior (no path link).
        Artifact action = action("/sign", "reviewAction", null);
        Artifact bean = beanNamed("spring.bean:/sign", "/sign", "com.example.web.ReviewAction");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean),
                settings(false, List.of("/**")), diags::add);

        assertThat(links).isEmpty();
        assertThat(diags).anyMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    // ---- US2: no-regression / no-supersede of tiers 0–2 ----

    @Test
    void tierZeroWinsOverPathTierWhenBothCouldMatch() {
        // type=fooBean resolves via tier 0 (bean id "fooBean"); path=/sign also
        // equals a different bean's name. Enabled. Tier 0 must win, one link only.
        Artifact action = action("/sign", "fooBean", null);
        Artifact tier0Bean = beanNamed("spring.bean:fooBean", "fooBean", "com.example.Foo");
        Artifact pathBean = beanNamed("spring.bean:/sign", "/sign", "com.example.Sign");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(tier0Bean, pathBean),
                settings(true, List.of("/**")), diags::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:fooBean");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void tierOneClassFqnWinsOverPathTierWhenBothCouldMatch() {
        // type=com.example.Bar resolves via tier 1 (class FQN EXACT); path=/sign
        // also equals a different bean's name. Enabled. Tier 1 must win, one link.
        Artifact action = action("/sign", "com.example.Bar", null);
        Artifact tier1Bean = beanNamed("spring.bean:barBean", "barBean", "com.example.Bar");
        Artifact pathBean = beanNamed("spring.bean:/sign", "/sign", "com.example.Sign");

        List<Link> links = extractor.extract(List.of(action), List.of(tier1Bean, pathBean),
                settings(true, List.of("/**")), d -> { });

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:barBean");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void enabledWithNoPathWiredActionsMatchesDisabledOutput() {
        // An action that resolves via tier 1 (class FQN). Enabled vs disabled must
        // produce identical links + diagnostics (no path-wired action present).
        Artifact action = action("/foo", "com.example.Bar", null);
        Artifact bean = beanNamed("spring.bean:barBean", "barBean", "com.example.Bar");

        List<Diagnostic> enabledDiags = new ArrayList<>();
        List<Link> enabled = extractor.extract(List.of(action), List.of(bean),
                settings(true, List.of("/**")), enabledDiags::add);
        List<Diagnostic> disabledDiags = new ArrayList<>();
        List<Link> disabled = extractor.extract(List.of(action), List.of(bean),
                settings(false, List.of("/**")), disabledDiags::add);

        assertThat(enabled).hasSize(1);
        assertThat(enabled.get(0).targetId()).isEqualTo("spring.bean:barBean");
        assertThat(enabled.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(disabled).hasSize(1);
        assertThat(disabled.get(0).targetId()).isEqualTo(enabled.get(0).targetId());
        assertThat(enabledDiags).hasSameSizeAs(disabledDiags);
    }

    // ---- US3: pattern scoping + ambiguity ----

    @Test
    void patternScopingLimitsParticipatingPaths() {
        Artifact adminAction = action("/admin/x", "noBeanType", null);
        Artifact publicAction = action("/public/y", "noBeanType", null);
        Artifact adminBean = beanNamed("spring.bean:/admin/x", "/admin/x", "com.example.Admin");
        Artifact publicBean = beanNamed("spring.bean:/public/y", "/public/y", "com.example.Public");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(adminAction, publicAction),
                List.of(adminBean, publicBean), settings(true, List.of("/admin/**")), diags::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(adminAction.id());
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:/admin/x");
        // /public/y did not participate → it is unresolved.
        assertThat(diags).anyMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    @Test
    void twoBeansSharingPathNameAreAmbiguousAndPickSmallestId() {
        Artifact action = action("/sign", "noBeanType", null);
        Artifact zeta = beanNamed("spring.bean:zeta", "/sign", "com.example.Zeta");
        Artifact alpha = beanNamed("spring.bean:alpha", "/sign", "com.example.Alpha");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(zeta, alpha),
                settings(true, List.of("/**")), diags::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:alpha");
        List<Diagnostic> ambiguous = diags.stream()
                .filter(d -> "bean.backs_action_ambiguous".equals(d.code())).toList();
        assertThat(ambiguous).hasSize(1);
        assertThat(ambiguous.get(0).details()).containsEntry("pickedBeanId", "spring.bean:alpha");
        // Path-tier ambiguity uses the actionPath detail key (NOT "type") and
        // path-accurate wording — never the tier-1 "handler class" message.
        assertThat(ambiguous.get(0).details()).containsEntry("actionPath", "/sign");
        assertThat(ambiguous.get(0).details()).doesNotContainKey("type");
        assertThat(ambiguous.get(0).message()).contains("action-path name '/sign'");
        assertThat(ambiguous.get(0).details().get("rejectedBeanIds").toString())
                .contains("spring.bean:zeta");
    }

    @Test
    void patternMatchButNoBeanFallsThroughToUnresolved() {
        Artifact action = action("/sign", "noBeanType", null);
        Artifact unrelated = beanNamed("spring.bean:/other", "/other", "com.example.Other");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(unrelated),
                settings(true, List.of("/**")), diags::add);

        assertThat(links).isEmpty();
        assertThat(diags).anyMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    @Test
    void blankActionPathNeverParticipatesEvenWhenEnabled() {
        // path FIELD is blank but the artifact name is non-blank (constructor
        // requires a name). A bean named "" must never be matched by a blank path.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", "");
        fields.put("type", "noBeanType");
        Artifact action = new Artifact("struts.action:WEB-INF/struts.xml:1", "struts.action", "root",
                "blankPathAction", "blankPathAction", "Struts action", "blankPathAction",
                "WEB-INF/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "WEB-INF/struts.xml", 1, 1, "", "t", Confidence.EXACT)));
        Artifact bean = beanNamed("spring.bean:/other", "/other", "com.example.Other");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean),
                settings(true, List.of("/**")), diags::add);

        assertThat(links).isEmpty();
        assertThat(diags).anyMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    @Test
    void pathTierLinkCarriesActionEvidenceAndStableId() {
        Artifact action = action("/sign", "reviewAction", null);
        Artifact bean = beanNamed("spring.bean:/sign", "/sign", "com.example.web.ReviewAction");

        List<Link> links = extractor.extract(List.of(action), List.of(bean),
                settings(true, List.of("/**")), d -> { });

        Link link = links.get(0);
        assertThat(link.id()).isEqualTo(action.id() + ":bean.backs_action:spring.bean:/sign");
        assertThat(link.sourceId()).isEqualTo(action.id());
        assertThat(link.producer()).isEqualTo("struts-xml");
        Evidence ev = link.evidence().get(0);
        assertThat(ev.producer()).isEqualTo("struts-xml");
        assertThat(ev.sourcePath()).isEqualTo("WEB-INF/struts.xml");
        assertThat(ev.lineStart()).isEqualTo(7);
        assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void pathTierLinkReasonOmitsTheFailedTypeAttribute() {
        // Fix: the path-tier link's own reason must not cite the Struts `type`
        // (which failed to match); it uses the clean "backed by Spring bean" form.
        Artifact action = action("/sign", "reviewAction", null);
        Artifact bean = beanNamed("spring.bean:/sign", "/sign", "com.example.web.ReviewAction");

        Link link = extractor.extract(List.of(action), List.of(bean),
                settings(true, List.of("/**")), d -> { }).get(0);

        assertThat(link.reason()).doesNotContain("with type");
        assertThat(link.reason()).contains("backed by Spring bean spring.bean:/sign");
    }

    @Test
    void tierTwoNameMatchTakesPrecedenceOverPathTier() {
        // action name "svcBean" matches a bean id (tier 2, INFERRED); path "/sign"
        // also equals a different bean's name. Tier 2 must win (runs before tier 3).
        Artifact action = action("/sign", "noBeanType", "svcBean");
        Artifact nameBean = beanNamed("spring.bean:svcBean", "svcBean", "com.example.Svc");
        Artifact pathBean = beanNamed("spring.bean:/sign", "/sign", "com.example.Sign");

        List<Link> links = extractor.extract(List.of(action), List.of(nameBean, pathBean),
                settings(true, List.of("/**")), d -> { });

        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("spring.bean:svcBean");
        assertThat(links.get(0).evidence().get(0).reason()).contains("name/id fallback");
    }

    @Test
    void multiplePathWiredActionsEachResolveInOneBatch() {
        Artifact signAction = action("/sign", "t1", null);
        Artifact reviewAction = action("/review", "t2", null);
        Artifact signBean = beanNamed("spring.bean:/sign", "/sign", "com.example.Sign");
        Artifact reviewBean = beanNamed("spring.bean:/review", "/review", "com.example.Review");

        List<Link> links = extractor.extract(List.of(signAction, reviewAction),
                List.of(signBean, reviewBean), settings(true, List.of("/**")), d -> { });

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId)
                .containsExactlyInAnyOrder("spring.bean:/sign", "spring.bean:/review");
    }

    @Test
    void questionMarkPatternScopesSingleCharSegment() {
        Artifact v1 = action("/v1/save", "noBeanType", null);
        Artifact v12 = action("/v12/save", "noBeanType", null);
        Artifact v1Bean = beanNamed("spring.bean:/v1/save", "/v1/save", "com.example.V1");
        Artifact v12Bean = beanNamed("spring.bean:/v12/save", "/v12/save", "com.example.V12");

        List<Link> links = extractor.extract(List.of(v1, v12), List.of(v1Bean, v12Bean),
                settings(true, List.of("/v?/save")), d -> { });

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(v1.id());
    }

    @Test
    void actionWithNoPathFieldIsUnresolvedWhenEnabled() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("type", "noBeanType"); // no "path" key at all
        Artifact action = new Artifact("struts.action:WEB-INF/struts.xml:3", "struts.action", "root",
                "noPathAction", "noPathAction", "Struts action", "noPathAction",
                "WEB-INF/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "WEB-INF/struts.xml", 3, 3, "", "t", Confidence.EXACT)));
        Artifact bean = beanNamed("spring.bean:/x", "/x", "com.example.X");
        List<Diagnostic> diags = new ArrayList<>();

        List<Link> links = extractor.extract(List.of(action), List.of(bean),
                settings(true, List.of("/**")), diags::add);

        assertThat(links).isEmpty();
        assertThat(diags).anyMatch(d -> "bean.backs_action_unresolved".equals(d.code()));
    }

    // ---- fixtures ----

    private static StrutsSettings settings(boolean enabled, List<String> patterns) {
        Map<String, Object> struts = new LinkedHashMap<>();
        struts.put("resolveByActionPath", enabled);
        struts.put("actionPathPatterns", patterns);
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("struts-xml", struts), List.of(), Map.of(), null);
        return StrutsSettings.from(profile, d -> { });
    }

    private static Artifact action(String path, String type, String name) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", path);
        fields.put("type", type);
        if (name != null) {
            fields.put("name", name);
        }
        return new Artifact("struts.action:WEB-INF/struts.xml:" + path.hashCode(), "struts.action", "root",
                path, path + ":" + type, "Struts action " + path, path + " type=" + type,
                "WEB-INF/struts.xml", fields, "struts-xml", "artifacts-1",
                List.of(new Evidence("struts-xml", "WEB-INF/struts.xml", 7, 7, "", "test", Confidence.EXACT)));
    }

    private static Artifact beanNamed(String id, String name, String className) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("className", className);
        return new Artifact(id, "spring.bean", "module", name, className,
                "Spring bean " + className, className, "src/main/resources/applicationContext.xml",
                fields, "spring-beans", "artifacts-1",
                List.of(new Evidence("spring-beans", "src/main/resources/applicationContext.xml",
                        1, 1, "", "test", Confidence.EXACT)));
    }
}
