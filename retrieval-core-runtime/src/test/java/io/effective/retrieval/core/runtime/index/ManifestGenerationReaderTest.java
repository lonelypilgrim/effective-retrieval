package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 451 (NEW-02 remedy, FR-001..FR-003): inspection reads only the manifest's top-level
 * {@code generationId}, streamed, instead of binding the whole document. Every valid manifest here starts
 * from the one real indexing wrote, so the reader is judged against the full bind on real bytes; where the
 * two deliberately differ (trailing content, scalar coercion, unknown properties) both are asserted side by
 * side so the difference is pinned, not drifted into.
 */
class ManifestGenerationReaderTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path root;

    @TempDir
    Path scratch;

    private final IndexingManifestStore store = new IndexingManifestStore();

    // ---- US3: the generation the reader reports is the one the bind reports ------------------------

    @Test
    void onTheManifestRealIndexingWroteTheReaderEqualsTheBind() throws Exception {
        try (var fixture = indexed()) {
            Path manifest = manifestPath();
            String bound = store.load(manifest).orElseThrow().generationId();

            assertThat(bound).as("real indexing stamps a generation").isNotBlank();
            assertThat(store.generationId(manifest)).isEqualTo(bound);
        }
    }

    @Test
    void onAPaddedManifestOfRealProjectSizeTheReaderEqualsTheBind() throws Exception {
        try (var fixture = indexed()) {
            ObjectNode padded = tree();
            ArrayNode statuses = (ArrayNode) padded.path("pluginStatuses");
            List<ObjectNode> originals = new ArrayList<>();
            statuses.forEach(s -> originals.add((ObjectNode) s.deepCopy()));
            assertThat(originals).as("the real manifest has plugin statuses to copy").isNotEmpty();
            while (JSON.writeValueAsBytes(padded).length < 750_000) {
                originals.forEach(s -> statuses.add(s.deepCopy()));
            }
            Path file = write(padded);

            assertThat(Files.size(file)).as("padded to real-project size").isGreaterThanOrEqualTo(750_000);
            String bound = store.load(file).orElseThrow().generationId();
            assertThat(store.generationId(file)).isEqualTo(bound).isNotBlank();
        }
    }

    /**
     * Corrected at RED: the record's compact constructor REJECTS an absent, null or blank generationId, so a
     * present manifest without a usable generation fails the bind and inspection is incomplete. The reader
     * must fail the same way -- returning null would route inspection to the unindexed / receipt-target branch.
     */
    @Test
    void aPresentManifestWithoutAUsableGenerationFailsForBoth() throws Exception {
        try (var fixture = indexed()) {
            ObjectNode absent = tree();
            absent.remove("generationId");
            ObjectNode explicitNull = tree();
            explicitNull.putNull("generationId");
            ObjectNode empty = tree();
            empty.put("generationId", "");
            ObjectNode blank = tree();
            blank.put("generationId", " \t ");

            for (ObjectNode node : List.of(absent, explicitNull, empty, blank)) {
                Path file = write(node);
                String label = String.valueOf(node.get("generationId"));
                assertThatThrownBy(() -> store.load(file)).as("bind " + label).isInstanceOf(IndexingException.class);
                assertThatThrownBy(() -> store.generationId(file)).as("reader " + label)
                        .isInstanceOf(IndexingException.class);
            }
        }
    }

    @Test
    void inspectionOverAManifestWithoutAGenerationIsIncompleteNotUnindexed() throws Exception {
        try (var fixture = indexed()) {
            ObjectNode node = tree();
            node.remove("generationId");
            Files.write(manifestPath(), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(node));

            var state = GenerationPublication.inspect(root);
            assertThat(state.incomplete()).isTrue();
            assertThat(state.generation()).isNull();
            assertServedReadRefused();
        }
    }

    @Test
    void anEmptyObjectFailsForBoth() throws Exception {
        Path file = writeText("{}");

        assertThatThrownBy(() -> store.load(file)).isInstanceOf(IndexingException.class);
        assertThatThrownBy(() -> store.generationId(file)).isInstanceOf(IndexingException.class);
    }

    @Test
    void anAbsentFileIsNull() {
        Path file = scratch.resolve("missing.json");

        assertThat(Files.exists(file)).isFalse();
        assertThat(store.generationId(file)).isNull();
    }

    /**
     * Corrected at GREEN: the record bind is ORDER-DEPENDENT on a repeated generationId -- a repeat after the
     * creator properties are complete fails ("No fallback setter"), a repeat before them is overwritten in the
     * creator buffer (later value wins). The reader rejects both: equal to the bind for the first, stricter
     * (fail-closed) for the second. Both bind behaviours are asserted so the difference is pinned.
     */
    @Test
    void aDuplicatedTopLevelGenerationFailsTheReaderInEitherOrder() throws Exception {
        try (var fixture = indexed()) {
            String text = Files.readString(manifestPath());
            int close = text.lastIndexOf('}');
            Path appended = writeText(text.substring(0, close) + ", \"generationId\" : \"last\"}");
            Path prepended = writeText("{\"generationId\":\"first\"," + text.substring(text.indexOf('{') + 1));

            String real = store.generationId(manifestPath());

            assertThatThrownBy(() -> store.load(appended)).as("bind: repeat after the creator properties")
                    .isInstanceOf(IndexingException.class);
            assertThat(store.load(prepended).orElseThrow().generationId()).as("bind: repeat before them")
                    .isEqualTo(real);
            for (Path file : List.of(appended, prepended)) {
                assertThat(Files.readString(file).split("\"generationId\" ?:", -1).length - 1)
                        .as("the fixture really repeats the key").isGreaterThanOrEqualTo(2);
                assertThatThrownBy(() -> store.generationId(file)).isInstanceOf(IndexingException.class);
            }
        }
    }

    @Test
    void theGenerationIsFoundFirstBetweenLargeArraysAndLast() throws Exception {
        try (var fixture = indexed()) {
            ObjectNode original = tree();
            String real = original.path("generationId").textValue();
            for (int position : new int[] {0, -1, Integer.MAX_VALUE}) {
                ObjectNode reordered = reorder(original, position);
                Path file = write(reordered);

                assertThat(fieldNames(reordered).indexOf("generationId")).as("position " + position)
                        .isEqualTo(position == 0 ? 0 : position == -1
                                ? fieldNames(reordered).indexOf("pluginStatuses") + 1 : reordered.size() - 1);
                assertThat(store.load(file).orElseThrow().generationId()).isEqualTo(real);
                assertThat(store.generationId(file)).as("position " + position).isEqualTo(real);
            }
        }
    }

    @Test
    void aNestedGenerationIdKeyIsIgnored() throws Exception {
        try (var fixture = indexed()) {
            ObjectNode node = tree();
            String real = node.path("generationId").textValue();
            int before = Files.readString(write(node)).split("\"generationId\"", -1).length - 1;
            ((ObjectNode) node.path("pluginStatuses").get(0)).put("generationId", "nested-decoy");
            ObjectNode deeper = node.putObject("zz").putObject("inner");
            deeper.put("generationId", "deeper-decoy");
            Path file = write(node);
            String text = Files.readString(file);

            assertThat(text).contains("nested-decoy").contains("deeper-decoy");
            // The real manifest already carries nested generationId keys (found at RED); the two decoys add to them.
            assertThat(text.split("\"generationId\"", -1).length - 1).as("two more generationId keys")
                    .isEqualTo(before + 2);
            assertThat(store.generationId(file)).isEqualTo(real);
        }
    }

    // ---- US2: a damaged manifest is never served -----------------------------------------------

    @Test
    void everyProperPrefixOfARealManifestFails() throws Exception {
        try (var fixture = indexed()) {
            byte[] bytes = Files.readAllBytes(manifestPath());
            int lastBrace = new String(bytes, StandardCharsets.UTF_8).lastIndexOf('}');
            assertThat(lastBrace).as("ASCII manifest: char index is byte index").isEqualTo(lastByte(bytes, '}'));
            Path file = scratch.resolve("prefix.json");
            int checked = 0;
            // Lengths 0..lastBrace: every prefix that stops before the closing brace of the root object.
            for (int length = 0; length <= lastBrace; length++) {
                Files.write(file, java.util.Arrays.copyOf(bytes, length));
                final int at = length;
                assertThatThrownBy(() -> store.generationId(file)).as("prefix of " + at + " bytes")
                        .isInstanceOf(IndexingException.class);
                checked++;
            }
            assertThat(checked).as("every prefix 0..lastBrace was checked").isEqualTo(lastBrace + 1);
        }
    }

    @Test
    void inspectionOverATruncatedManifestIsIncompleteAndRecoversWhenRestored() throws Exception {
        try (var fixture = indexed()) {
            Path manifest = manifestPath();
            byte[] bytes = Files.readAllBytes(manifest);
            for (int length : new int[] {0, 1, bytes.length / 2, lastByte(bytes, '}')}) {
                Files.write(manifest, java.util.Arrays.copyOf(bytes, length));

                assertThat(GenerationPublication.inspect(root).incomplete()).as("truncated to " + length).isTrue();
                assertServedReadRefused();
            }
            Files.write(manifest, bytes);
            assertThat(GenerationPublication.inspect(root).incomplete()).as("control: restored").isFalse();
            assertThat(GenerationPublication.readVerified(root, () -> "served")).as("control: restored")
                    .isEqualTo("served");
        }
    }

    @Test
    void aRootThatIsNotAnObjectFails() throws Exception {
        for (String text : List.of("[]", "\"x\"", "42", "null", "")) {
            Path file = writeText(text);

            assertThatThrownBy(() -> store.generationId(file)).as("root " + text)
                    .isInstanceOf(IndexingException.class);
        }
    }

    @Test
    void trailingContentFailsWhereTheBindIgnoresItButWhitespaceIsAccepted() throws Exception {
        try (var fixture = indexed()) {
            String text = Files.readString(manifestPath());
            String real = store.generationId(manifestPath());
            for (String tail : List.of(" {}", " x", "]")) {
                Path file = writeText(text + tail);

                assertThat(store.load(file).orElseThrow().generationId()).as("bind ignores " + tail).isEqualTo(real);
                assertThatThrownBy(() -> store.generationId(file)).as("reader rejects " + tail)
                        .isInstanceOf(IndexingException.class);
            }
            assertThat(store.generationId(writeText(text + "\n  \n\t"))).isEqualTo(real);
        }
    }

    @Test
    void aGenerationThatIsNotAStringFailsWhereTheBindCoercesANumber() throws Exception {
        try (var fixture = indexed()) {
            ObjectNode number = tree();
            number.put("generationId", 42);
            Path numberFile = write(number);
            assertThat(store.load(numberFile).orElseThrow().generationId()).as("bind coerces").isEqualTo("42");
            assertThatThrownBy(() -> store.generationId(numberFile)).isInstanceOf(IndexingException.class);

            ObjectNode bool = tree();
            bool.put("generationId", true);
            ObjectNode object = tree();
            object.putObject("generationId").put("id", "g");
            ObjectNode array = tree();
            array.putArray("generationId").add("g");
            for (ObjectNode node : List.of(bool, object, array)) {
                Path file = write(node);
                assertThatThrownBy(() -> store.generationId(file)).as(node.path("generationId").toString())
                        .isInstanceOf(IndexingException.class);
            }
        }
    }

    @Test
    void aDirectoryAtTheManifestPathFailsRatherThanReadingAsAbsent() throws Exception {
        Path file = Files.createDirectories(scratch.resolve("dir.json"));

        assertThatThrownBy(() -> store.generationId(file)).isInstanceOf(IndexingException.class);
    }

    // ---- Edge case: the accepted, disclosed schema weakening ------------------------------------

    /**
     * Diff gate (Opus I1): the weakening is SCOPED to the served read's before/after inspection. The full-bind
     * {@code inspect(root)} every other caller uses (indexing reuse, bootstrap, snapshot import) still reads a
     * schema-invalid manifest as incomplete; only {@code readVerified} lets the read's own body meet it.
     */
    @Test
    void anUnknownTopLevelPropertyFailsTheBindButOnlyTheServedReadInspectionPassesIt() throws Exception {
        try (var fixture = indexed()) {
            ObjectNode node = tree();
            String real = node.path("generationId").textValue();
            node.put("notAManifestField", "x");
            Files.write(manifestPath(), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(node));

            assertThatThrownBy(() -> store.load(manifestPath())).isInstanceOf(IndexingException.class);
            assertThat(store.generationId(manifestPath())).isEqualTo(real);
            assertThat(GenerationPublication.inspect(root).incomplete()).as("full-bind inspection unchanged")
                    .isTrue();
            assertThat(GenerationPublication.readVerified(root, () -> "served"))
                    .as("the served read's inspection checks only the generation").isEqualTo("served");
        }
    }

    // ---- Diff gate (Opus I1): inspection also gates the INDEXING path -----------------------------

    /**
     * Before 451 a schema-invalid manifest made inspection incomplete, so a non-forced re-index could not reuse
     * the prior generation and rebuilt -- the documented recovery path. This pins what a non-forced re-index
     * does over such a manifest now: it must still recover and leave a bindable manifest.
     */
    @Test
    void aNonForcedReindexOverASchemaInvalidManifestStillRecovers() throws Exception {
        for (String variant : List.of("unknownProperty", "graphLinkCountAboveLinkCount")) {
            java.nio.file.Path project = scratch.resolve(variant);
            try (var fixture = new GenerationFixture(project)) {
                fixture.coordinator.index(project);
                assertThat(GenerationPublication.inspect(project).incomplete()).as(variant + ": baseline verifies")
                        .isFalse();
                Path manifest = IndexingCoordinator.manifestPath(project);
                ObjectNode node = (ObjectNode) JSON.readTree(manifest.toFile());
                if (variant.equals("unknownProperty")) {
                    node.put("notAManifestField", "x");
                } else {
                    node.put("graphLinkCount", node.path("linkCount").asInt() + 1);
                }
                Files.write(manifest, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(node));
                assertThatThrownBy(() -> store.load(manifest)).as(variant + ": the bind rejects it")
                        .isInstanceOf(IndexingException.class);

                fixture.coordinator.index(project);

                assertThat(store.load(manifest)).as(variant + ": re-index rewrote a bindable manifest").isPresent();
                assertThat(GenerationPublication.inspect(project).incomplete()).as(variant).isFalse();
            }
        }
    }

    // ---- fixture -----------------------------------------------------------------------------

    /** The served read's streaming inspection refuses: the operation never runs. */
    private void assertServedReadRefused() {
        boolean[] ran = {false};
        assertThatThrownBy(() -> GenerationPublication.readVerified(root, () -> ran[0] = true))
                .isInstanceOf(IndexAttemptFailure.class);
        assertThat(ran[0]).as("the read body did not run").isFalse();
    }

    private GenerationFixture indexed() throws IOException {
        var fixture = new GenerationFixture(root);
        fixture.coordinator.index(root);
        assertThat(GenerationPublication.inspect(root).incomplete()).as("baseline verifies").isFalse();
        assertThat(Files.isRegularFile(manifestPath())).isTrue();
        return fixture;
    }

    private Path manifestPath() {
        return IndexingCoordinator.manifestPath(root);
    }

    private ObjectNode tree() throws IOException {
        return (ObjectNode) JSON.readTree(manifestPath().toFile());
    }

    private Path write(ObjectNode node) throws IOException {
        Path file = Files.createTempFile(scratch, "manifest", ".json");
        Files.write(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(node));
        return file;
    }

    private Path writeText(String text) throws IOException {
        Path file = Files.createTempFile(scratch, "manifest", ".json");
        Files.writeString(file, text);
        return file;
    }

    private static int lastByte(byte[] bytes, char c) {
        for (int i = bytes.length - 1; i >= 0; i--) {
            if (bytes[i] == c) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> fieldNames(ObjectNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /** {@code generationId} moved to the front (0), right after pluginStatuses (-1), or to the end. */
    private static ObjectNode reorder(ObjectNode original, int position) {
        ObjectNode out = JSON.createObjectNode();
        var generation = original.get("generationId");
        if (position == 0) {
            out.set("generationId", generation);
        }
        Iterator<Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> fields = original.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (field.getKey().equals("generationId")) {
                continue;
            }
            out.set(field.getKey(), field.getValue());
            if (position == -1 && field.getKey().equals("pluginStatuses")) {
                out.set("generationId", generation);
            }
        }
        if (position == Integer.MAX_VALUE) {
            out.set("generationId", generation);
        }
        return out;
    }
}
