package io.effective.retrieval.plugin.struts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StrutsActionSummarizeTest {

    private final StrutsXmlRetrievalPlugin plugin = new StrutsXmlRetrievalPlugin();

    @Test
    void summarizeRendersDeterministicActionDescription() {
        Artifact action = struts2Action("/admin/customers", "com.example.CustomerAction", "execute", 2);

        String summary = plugin.summarize(action);

        assertThat(summary).isEqualTo(
                "Struts action /admin/customers → com.example.CustomerAction method=execute (2 forwards)");
    }

    @Test
    void summarizeForActionWithNoForwardsUsesSingularForm() {
        Artifact action = struts2Action("/home", "com.example.HomeAction", null, 0);

        assertThat(plugin.summarize(action))
                .isEqualTo("Struts action /home → com.example.HomeAction (0 forwards)");
    }

    @Test
    void summarizeForNonStrutsActionKindReturnsOriginalSummary() {
        Artifact other = new Artifact("spring.bean:foo", "spring.bean", "module", "foo", "foo",
                "Original summary", "x", "src/x.xml", Map.of(), "spring-beans", "g",
                List.of(new Evidence("spring-beans", "src/x.xml", 1, 1, "", "test", Confidence.EXACT)));

        assertThat(plugin.summarize(other)).isEqualTo("Original summary");
    }

    @Test
    void summarizeNeverReturnsNullOrBlankForValidStrutsAction() {
        // Defensive: even if all fields are absent, summarize returns a useful string.
        Map<String, Object> fields = new LinkedHashMap<>();
        Artifact bareAction = new Artifact("struts.action:bare", "struts.action", "module", "bare", "bare",
                "default-summary", "search", "src/struts.xml", fields, "struts-xml", "g",
                List.of(new Evidence("struts-xml", "src/struts.xml", 1, 1, "", "test", Confidence.EXACT)));

        String summary = plugin.summarize(bareAction);

        assertThat(summary).isNotBlank().contains("Struts action").contains("0 forwards");
    }

    private static Artifact struts2Action(String path, String type, String method, int fwdCount) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("path", path);
        fields.put("type", type);
        if (method != null) fields.put("method", method);
        java.util.List<Map<String, Object>> forwards = new java.util.ArrayList<>();
        for (int i = 0; i < fwdCount; i++) {
            Map<String, Object> fwd = new LinkedHashMap<>();
            fwd.put("name", "fwd" + i);
            fwd.put("path", "/p" + i);
            forwards.add(fwd);
        }
        fields.put("forwards", forwards);
        return new Artifact("struts.action:" + path, "struts.action", "root", path, path,
                "default summary", "search", "src/main/resources/struts.xml", fields,
                "struts-xml", "g",
                List.of(new Evidence("struts-xml", "src/main/resources/struts.xml",
                        4, 4, "", "action", Confidence.EXACT)));
    }
}
