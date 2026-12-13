package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 232 (RC3.2): the slim {@link FragmentManifest} projection of a {@link FragmentsSection} —
 * 1:1 entries carrying {@code fragmentId}/{@code mapsTo}/{@code path}/{@code lines}/{@code language}/
 * {@code byteCount} with NO body {@code text}, the copied {@code truncated}/{@code omittedCount}/
 * {@code followupHandle}, and purity (INV-1/INV-2, FR-001/FR-002/SC-002).
 */
class FragmentManifestTest {

    private static ReviewFragment frag(String id, String mapsTo, String path, String lines, String lang,
                                       String text) {
        return new ReviewFragment(id, "source", mapsTo, path, lines, lang, text);
    }

    @Test
    void ofProjectsEachFragmentOneToOneWithoutTextAndComputesByteCount() {
        ReviewFragment a = frag("frag:M1:10-12", "M1", "api/Foo.java", "10-12", "java", "m1body");
        ReviewFragment b = frag("frag:M2:20-21", "M2", "api/Bar.java", "20-21", "java", "café"); // 5 UTF-8 bytes
        FragmentsSection section = new FragmentsSection(List.of(a, b), true, 3,
                "get_code_fragment@artifactId=M9");

        FragmentManifest manifest = FragmentManifest.of(section);

        assertThat(manifest.entries()).hasSize(2);
        FragmentManifestEntry e0 = manifest.entries().get(0);
        assertThat(e0.fragmentId()).isEqualTo("frag:M1:10-12");
        assertThat(e0.mapsTo()).isEqualTo("M1");
        assertThat(e0.path()).isEqualTo("api/Foo.java");
        assertThat(e0.lines()).isEqualTo("10-12");
        assertThat(e0.language()).isEqualTo("java");
        assertThat(e0.byteCount()).isEqualTo("m1body".getBytes(StandardCharsets.UTF_8).length);

        FragmentManifestEntry e1 = manifest.entries().get(1);
        assertThat(e1.byteCount()).isEqualTo("café".getBytes(StandardCharsets.UTF_8).length).isEqualTo(5);
    }

    @Test
    void ofCopiesTotalTruncatedOmittedCountAndFollowupHandleFromTheSection() {
        FragmentsSection section = new FragmentsSection(
                List.of(frag("f", "M", "p", "1-2", "java", "x")), true, 7,
                "get_code_fragment@artifactId=Z");

        FragmentManifest manifest = FragmentManifest.of(section);

        assertThat(manifest.total()).isEqualTo(1);
        assertThat(manifest.truncated()).isTrue();
        assertThat(manifest.omittedCount()).isEqualTo(7);
        assertThat(manifest.followupHandle()).isEqualTo("get_code_fragment@artifactId=Z");
    }

    @Test
    void noEntryCarriesBodyText() {
        // The manifest type has no text accessor by construction; assert the projection drops it by checking
        // the entry record components do not include text-shaped data (byteCount is a length, never the body).
        FragmentsSection section = new FragmentsSection(
                List.of(frag("f", "M", "p", "1-2", "java", "SENSITIVE BODY TEXT")), false, 0, "");
        FragmentManifest manifest = FragmentManifest.of(section);
        FragmentManifestEntry e = manifest.entries().get(0);
        assertThat(e.toString()).doesNotContain("SENSITIVE BODY TEXT");
        assertThat(e.byteCount()).isEqualTo("SENSITIVE BODY TEXT".length());
    }

    @Test
    void ofEmptySectionYieldsEmptyManifest() {
        FragmentManifest manifest = FragmentManifest.of(FragmentsSection.empty());
        assertThat(manifest.entries()).isEmpty();
        assertThat(manifest.total()).isZero();
        assertThat(manifest.truncated()).isFalse();
        assertThat(manifest.omittedCount()).isZero();
        assertThat(manifest.followupHandle()).isEmpty();
    }

    @Test
    void ofIsPureIdenticalInputYieldsEqualManifest() {
        FragmentsSection section = new FragmentsSection(
                List.of(frag("f1", "M1", "p1", "1-2", "java", "aa"),
                        frag("f2", "M2", "p2", "3-4", "java", "bbb")),
                true, 2, "get_code_fragment@artifactId=M3");
        assertThat(FragmentManifest.of(section)).isEqualTo(FragmentManifest.of(section));
    }
}
