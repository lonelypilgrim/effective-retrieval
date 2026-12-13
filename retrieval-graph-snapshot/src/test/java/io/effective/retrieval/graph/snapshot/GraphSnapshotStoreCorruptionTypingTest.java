package io.effective.retrieval.graph.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 439 (GPH-12): every corrupt link confidence and every record-constructor rejection in a graph
 * snapshot is a {@link GraphSnapshotLoadException} naming the snapshot file and the offending link or
 * artifact — never a raw {@code NullPointerException} / {@code IllegalArgumentException} with no
 * location. Each case is a REAL snapshot written by {@link GraphSnapshotStore#save}, then edited at one
 * field, and loaded both plain and gzip-framed (the store auto-detects either).
 */
class GraphSnapshotStoreCorruptionTypingTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String LINK_ID = "java.class:A|calls|java.class:B";
    private static final String ARTIFACT_ID = "java.class:A";

    @TempDir
    Path tempDir;

    private GraphSnapshot original;
    private String savedJson;

    @BeforeEach
    void saveARealSnapshot() throws IOException {
        original = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(MigrationFixtures.artifact(ARTIFACT_ID), MigrationFixtures.artifact("java.class:B")),
                List.of(MigrationFixtures.link(ARTIFACT_ID, "java.class:B", "calls")));
        Path saved = tempDir.resolve("saved.snapshot");
        new GraphSnapshotStore().save(saved, original);
        savedJson = new String(gunzipIfNeeded(Files.readAllBytes(saved)), StandardCharsets.UTF_8);
        assertThat(savedJson).contains("\"" + LINK_ID + "\"");
    }

    // ---- confidence: invalid, null, absent, non-string, structured (FR-001) ---------------------------

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUnknownConfidenceNamesTheFileTheLinkAndTheValueEvenWhenTheIdFollowsIt(boolean gzip) throws IOException {
        Path file = write(editLink(link -> link.put("confidence", "BOGUS")), gzip);

        assertTyped(file, "invalid link " + LINK_ID + " — unknown confidence 'BOGUS'");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNullConfidenceIsRequired(boolean gzip) throws IOException {
        Path file = write(editLink(link -> link.putNull("confidence")), gzip);

        assertTyped(file, "invalid link " + LINK_ID + " — confidence is required");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anAbsentConfidenceIsRequired(boolean gzip) throws IOException {
        Path file = write(editLink(link -> link.remove("confidence")), gzip);

        assertTyped(file, "invalid link " + LINK_ID + " — confidence is required");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void numericAndBooleanConfidencesAreUnknownValues(boolean gzip) throws IOException {
        assertTyped(write(editLink(link -> link.put("confidence", 1)), gzip),
                "invalid link " + LINK_ID + " — unknown confidence '1'");
        assertTyped(write(editLink(link -> link.put("confidence", true)), gzip),
                "invalid link " + LINK_ID + " — unknown confidence 'true'");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStructuredConfidenceIsConsumedNotMisreadAsLinkFields(boolean gzip) throws IOException {
        // The nested object carries link-shaped keys; were it not consumed, its "id" would replace the
        // link's (or its END_OBJECT would end the link early) and the error would name the wrong link.
        Path object = write(editLink(link -> link.putObject("confidence").put("id", "decoy").put("type", "decoy")),
                gzip);
        Path array = write(editLink(link -> link.putArray("confidence").add("EXACT").addObject().put("id", "decoy")),
                gzip);

        assertTyped(object, "invalid link " + LINK_ID + " — unknown confidence '<object>'");
        assertTyped(array, "invalid link " + LINK_ID + " — unknown confidence '<array>'");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aLaterValidDuplicateCannotLaunderAnEarlierInvalidConfidence(boolean gzip) throws IOException {
        // A Jackson tree collapses duplicate keys, so the duplicate is inserted textually.
        String marked = editLink(link -> link.put("confidence", "__MARK__"));
        String duplicated = marked.replace("\"confidence\":\"__MARK__\"",
                "\"confidence\":\"BOGUS\",\"confidence\":\"EXACT\"");
        assertThat(duplicated).contains("\"confidence\":\"BOGUS\",\"confidence\":\"EXACT\"");

        assertTyped(write(duplicated, gzip), "invalid link " + LINK_ID + " — unknown confidence 'BOGUS'");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEmptyStringConfidenceIsAnUnknownValueNotAMissingOne(boolean gzip) throws IOException {
        assertTyped(write(editLink(link -> link.put("confidence", "")), gzip),
                "invalid link " + LINK_ID + " — unknown confidence ''");
        assertTyped(write(duplicateConfidence("\"\"", "\"EXACT\""), gzip),
                "invalid link " + LINK_ID + " — unknown confidence ''");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anInvalidDuplicateAfterAValidConfidenceIsStillRejected(boolean gzip) throws IOException {
        assertTyped(write(duplicateConfidence("\"EXACT\"", "\"BOGUS\""), gzip),
                "invalid link " + LINK_ID + " — unknown confidence 'BOGUS'");
        assertTyped(write(duplicateConfidence("null", "\"EXACT\""), gzip),
                "invalid link " + LINK_ID + " — confidence is required");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aConstructorRejectionWithAValidConfidenceIsWrappedWithTheLinkId(boolean gzip) throws IOException {
        assertWrapped(write(editLink(link -> link.remove("sourceId")), gzip),
                "invalid link " + LINK_ID + " — sourceId is required", IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confidenceIsCaseSensitive(boolean gzip) throws IOException {
        Path file = write(editLink(link -> link.put("confidence", "exact")), gzip);

        assertTyped(file, "invalid link " + LINK_ID + " — unknown confidence 'exact'");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aLinkWithoutAnIdIsNamedAsUnknown(boolean gzip) throws IOException {
        Path file = write(editRoot(root -> {
            ObjectNode link = (ObjectNode) root.get("links").get(0);
            link.remove("id");
            link.put("confidence", "BOGUS");
        }), gzip);

        assertTyped(file, "invalid link <unknown id> — unknown confidence 'BOGUS'");
    }

    // ---- record-constructor rejections are wrapped (FR-002) ------------------------------------------

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nullOrNullElementLinkEvidenceIsWrapped(boolean gzip) throws IOException {
        assertWrapped(write(editLink(link -> link.putNull("evidence")), gzip),
                "invalid link " + LINK_ID + " — ", NullPointerException.class);
        assertWrapped(write(editLink(link -> link.putArray("evidence").addNull()), gzip),
                "invalid link " + LINK_ID + " — ", NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nullOrNullElementArtifactEvidenceIsWrapped(boolean gzip) throws IOException {
        assertWrapped(write(editArtifact(artifact -> artifact.putNull("evidence")), gzip),
                "invalid artifact " + ARTIFACT_ID + " — ", NullPointerException.class);
        assertWrapped(write(editArtifact(artifact -> artifact.putArray("evidence").addNull()), gzip),
                "invalid artifact " + ARTIFACT_ID + " — ", NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNullFieldValueIsWrappedOnBothRecords(boolean gzip) throws IOException {
        assertWrapped(write(editLink(link -> link.putObject("fields").putNull("x")), gzip),
                "invalid link " + LINK_ID + " — ", NullPointerException.class);
        assertWrapped(write(editArtifact(artifact -> artifact.putObject("fields").putNull("x")), gzip),
                "invalid artifact " + ARTIFACT_ID + " — ", NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anExistingIllegalArgumentRejectionKeepsItsTypedWrapping(boolean gzip) throws IOException {
        assertWrapped(write(editLink(link -> link.putArray("evidence")), gzip),
                "invalid link " + LINK_ID + " — link evidence is required", IllegalArgumentException.class);
    }

    // ---- preserved behaviour (FR-003) ----------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nullFieldsAreStillToleratedAsEmptyOnBothRecords(boolean gzip) throws IOException {
        Path file = write(editRoot(root -> {
            ((ObjectNode) root.get("links").get(0)).putNull("fields");
            ((ObjectNode) root.get("artifacts").get(0)).putNull("fields");
        }), gzip);

        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        assertThat(loaded.linksFrom(ARTIFACT_ID)).singleElement().satisfies(link -> {
            assertThat(link.id()).isEqualTo(LINK_ID);
            assertThat(link.fields()).isEmpty();
        });
        assertThat(loaded.artifact(ARTIFACT_ID))
                .hasValueSatisfying(artifact -> assertThat(artifact.fields()).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUneditedSnapshotStillLoadsToTheSameSavedBytes(boolean gzip) throws IOException {
        GraphSnapshot loaded = new GraphSnapshotStore().load(write(savedJson, gzip));

        Path resaved = tempDir.resolve("resaved-" + gzip + ".snapshot");
        Path reference = tempDir.resolve("reference-" + gzip + ".snapshot");
        new GraphSnapshotStore().save(resaved, loaded);
        new GraphSnapshotStore().save(reference, original);
        assertThat(Files.readAllBytes(resaved)).isEqualTo(Files.readAllBytes(reference));
    }

    // ---- helpers -------------------------------------------------------------------------------------

    private void assertTyped(Path file, String detail) {
        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isExactlyInstanceOf(GraphSnapshotLoadException.class)
                .hasMessage("Unable to load graph snapshot " + file + ": " + detail);
    }

    private void assertWrapped(Path file, String detailPrefix, Class<? extends Throwable> cause) {
        assertThatThrownBy(() -> new GraphSnapshotStore().load(file))
                .isExactlyInstanceOf(GraphSnapshotLoadException.class)
                .hasMessageStartingWith("Unable to load graph snapshot " + file + ": " + detailPrefix)
                .hasCauseExactlyInstanceOf(cause);
    }

    /** The link with two textual {@code confidence} keys, first then second, and its id after both. */
    private String duplicateConfidence(String first, String second) throws IOException {
        String marked = editLink(link -> link.put("confidence", "__MARK__"));
        String duplicated = marked.replace("\"confidence\":\"__MARK__\"",
                "\"confidence\":" + first + ",\"confidence\":" + second);
        assertThat(duplicated).contains("\"confidence\":" + first + ",\"confidence\":" + second);
        return duplicated;
    }

    /** Edits the one link, moving its {@code id} to the END so every value under test precedes it. */
    private String editLink(Consumer<ObjectNode> edit) throws IOException {
        return editRoot(root -> {
            ObjectNode link = (ObjectNode) root.get("links").get(0);
            var id = link.remove("id");
            edit.accept(link);
            if (id != null && !link.has("id")) {
                link.set("id", id);
            }
        });
    }

    private String editArtifact(Consumer<ObjectNode> edit) throws IOException {
        return editRoot(root -> edit.accept((ObjectNode) root.get("artifacts").get(0)));
    }

    private String editRoot(Consumer<ObjectNode> edit) throws IOException {
        ObjectNode root = (ObjectNode) MAPPER.readTree(savedJson);
        edit.accept(root);
        return MAPPER.writeValueAsString(root);
    }

    private int written;

    private Path write(String json, boolean gzip) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (gzip) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream zip = new GZIPOutputStream(out)) {
                zip.write(bytes);
            }
            bytes = out.toByteArray();
        }
        Path file = tempDir.resolve("edited-" + (written++) + (gzip ? ".gz" : ".json"));
        Files.write(file, bytes);
        return file;
    }

    private static byte[] gunzipIfNeeded(byte[] bytes) throws IOException {
        if (bytes.length < 2 || (bytes[0] & 0xFF) != 0x1f || (bytes[1] & 0xFF) != 0x8b) {
            return bytes;
        }
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return in.readAllBytes();
        }
    }
}
