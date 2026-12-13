package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-010, SC-011) — the served evidence item now has a published shape.
 *
 * <p>Before this feature the only schema in the repository containing {@code precision} described
 * {@code ArtifactLinkEvidenceRecord}, a record no production path ever constructs, while
 * {@code artifact.schema.json} and {@code link.schema.json} named {@code evidence} as a required key
 * with no item shape at all. Publishing a vocabulary for a type nobody serves is the defect the
 * ROADMAP row opened with; this asserts the served item is the one now described.
 */
class EvidenceSchemaTest {

    private static String schema(String name) throws IOException {
        try (InputStream in = EvidenceSchemaTest.class.getResourceAsStream("/schemas/" + name)) {
            assertThat(in).as("%s must be on the classpath", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Extracts the members of {@code precision}'s own {@code enum} array. Parsed positionally rather
     * than with a JSON library because {@code retrieval-core-api} deliberately has no JSON
     * dependency — the module that defines the wire types does not get to depend on a serializer.
     */
    private static List<String> publishedPrecisionMembers(String json) {
        int at = json.indexOf("\"precision\"");
        assertThat(at).as("the schema must describe precision at all").isNotEqualTo(-1);
        int open = json.indexOf('[', at);
        int close = json.indexOf(']', open);
        assertThat(open).isNotEqualTo(-1);
        assertThat(close).isGreaterThan(open);

        List<String> members = new ArrayList<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(json.substring(open + 1, close));
        while (m.find()) {
            members.add(m.group(1));
        }
        return members;
    }

    @Test
    @DisplayName("the published member list equals the enum exactly, in both directions (SC-011)")
    void publishedMembersEqualTheEnum() throws IOException {
        String json = schema("evidence.schema.json");

        List<String> declared = Arrays.stream(EvidencePrecision.values()).map(Enum::name).toList();

        // Two-sided equality against precision's OWN enum array — not a substring search over the
        // whole file. A `contains` check passes on a schema that publishes an extra member the enum
        // does not have, and passes on a member that appears only in a prose description, neither of
        // which is "the member list equals the enum exactly". Enumerated from the enum rather than
        // spelled out, so adding a member without publishing it fails here.
        assertThat(publishedPrecisionMembers(json))
                .as("SC-011: the published member list must equal %s exactly", declared)
                .containsExactlyInAnyOrderElementsOf(declared);

        assertThat(json.split("\"precision\"", -1).length - 1)
                .as("precision must be described exactly once")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("precision is optional: the served item requires only the never-null components")
    void precisionIsNotRequired() throws IOException {
        String json = schema("evidence.schema.json");

        int requiredAt = json.indexOf("\"required\"");
        int propertiesAt = json.indexOf("\"properties\"");
        String required = json.substring(requiredAt, propertiesAt);

        assertThat(required)
                .as("an unwired producer states nothing, and the schema must permit that rather "
                        + "than forcing every site to emit a member it never chose")
                .doesNotContain("precision");
        assertThat(required).contains("producer").contains("reason").contains("confidence");
    }

    @Test
    @DisplayName("artifact and link schemas point at the served item, not the dead record")
    void stubsReferenceTheServedItem() throws IOException {
        for (String name : List.of("artifact.schema.json", "link.schema.json")) {
            String json = schema(name);

            assertThat(json)
                    .as("%s must give its evidence array an item shape", name)
                    .contains("evidence.schema.json");
            assertThat(json)
                    .as("%s must not point at ArtifactLinkEvidenceRecord: that record is served by "
                            + "no production path, which is the gap this feature closes", name)
                    .doesNotContain("artifact-link-evidence-record.schema.json");
        }
    }
}
