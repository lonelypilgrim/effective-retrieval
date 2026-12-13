package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 486 (TQ-010, FR-007, FR-009): the mode decides both the trees and the budget, and they
 * always agree.
 *
 * <ul>
 *   <li>{@code er.parse.astCompaction=off}, exactly, forces {@code OFF} with nothing logged;
 *   <li>a failing capability check gives {@code OFF} and exactly one WARNING naming the field;
 *   <li>under {@code OFF} the trees are uncompacted, the budget divides by 24 and the INFO record
 *       says so; under {@code NODES} the budget divides by the compacted constant;
 *   <li>a run keeps the compactor its context was first resolved with, so its trees and its budget
 *       cannot disagree (plan gate r1).
 * </ul>
 * Every cache here is sized from a fixed 4 GiB heap; no test reads the live heap.
 */
class AstCompactionModeTest {

    private static final long HEAP = 4L << 30;

    @Test
    void onlyTheExactValueOffForcesOffAndNothingIsLogged() {
        List<LogRecord> records = new ArrayList<>();
        Logger logger = capturing(records);

        assertThat(AstCompaction.resolve("off", AstCompaction.PRIVATE_LOOKUP, logger).mode())
                .isEqualTo(AstCompaction.Mode.OFF);
        assertThat(AstCompaction.resolve("off", AstCompaction.PRIVATE_LOOKUP, logger)).isSameAs(AstCompaction.NONE);
        for (String other : new String[] {"OFF", "Off", "false", "", null}) {
            assertThat(AstCompaction.resolve(other, AstCompaction.PRIVATE_LOOKUP, logger).mode())
                    .as("property value %s", other).isEqualTo(AstCompaction.Mode.NODES);
        }
        assertThat(records).isEmpty();
    }

    @Test
    void aFailingCheckGivesOffAndOneWarningNamingTheField() {
        List<LogRecord> records = new ArrayList<>();
        AstCompaction.HandleFactory refusing = field -> {
            if (field.getName().equals("orphanComments")) {
                throw new IllegalAccessException("refused by test");
            }
            return AstCompaction.PRIVATE_LOOKUP.handle(field);
        };

        AstCompaction compaction = AstCompaction.resolve(null, refusing, capturing(records));

        assertThat(compaction).isSameAs(AstCompaction.NONE);
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().getLevel()).isEqualTo(Level.WARNING);
        assertThat(records.getFirst().getMessage())
                .contains("Node.orphanComments", "java.lang.IllegalAccessException: refused by test",
                        "parsed trees are not compacted", "24 retained bytes per source byte");
    }

    /**
     * Opus diff review: the probe exercises every handle, so any handle the probe cannot use — here a
     * read-only handle on another class's final field, which neither reads a node nor writes — falls
     * back to OFF with one WARNING naming that field, instead of failing inside every parse.
     * (JavaParser's {@code Node} has no final instance field, so a handle that reads a real node but
     * refuses only writes cannot be built; the probe's write-back check is defensive.)
     */
    @ParameterizedTest
    @ValueSource(strings = {"childNodes", "orphanComments", "observers"})
    void aHandleTheProbeCannotUseGivesOffAndOneWarning(String refused) throws ReflectiveOperationException {
        List<LogRecord> records = new ArrayList<>();
        VarHandle unusable = MethodHandles.lookup().unreflectVarHandle(FieldShapes.class.getDeclaredField("finalList"));
        AstCompaction.HandleFactory factory = field ->
                field.getName().equals(refused) ? unusable : AstCompaction.PRIVATE_LOOKUP.handle(field);

        AstCompaction compaction = AstCompaction.resolve(null, factory, capturing(records));

        assertThat(compaction).isSameAs(AstCompaction.NONE);
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().getMessage()).contains("(Node." + refused + ": ", "parsed trees are not compacted");
    }

    /** Sabotage 7: the check refuses a final, a static and a non-ArrayList field, and accepts the real ones. */
    @ParameterizedTest
    @ValueSource(strings = {"finalList", "staticList", "plainList"})
    void aFieldCompactionMustNotWriteIsRefused(String name) throws NoSuchFieldException {
        Field field = FieldShapes.class.getDeclaredField(name);

        assertThatThrownBy(() -> AstCompaction.requireCompactable(field))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Node." + name)
                .hasMessageContaining("expected a non-final, non-static ArrayList");
    }

    @ParameterizedTest
    @ValueSource(strings = {"childNodes", "orphanComments", "observers"})
    void theRealNodeFieldsAreAccepted(String name) throws NoSuchFieldException {
        AstCompaction.requireCompactable(Node.class.getDeclaredField(name));
    }

    @SuppressWarnings("unused")
    private static final class FieldShapes {
        private final ArrayList<Object> finalList = new ArrayList<>();
        private static ArrayList<Object> staticList = new ArrayList<>();
        private List<Object> plainList = new ArrayList<>();
    }

    @Test
    void forcedOffKeepsTreesUncompactedAndBudgetsWithTwentyFour(@TempDir Path dir) throws IOException {
        Path file = source(dir);

        ParseService service = forRun(dir, AstCompaction.NONE);
        CompilationUnit unit = service.parse(file).compilationUnit().orElseThrow();
        Diagnostic info = info(service);

        assertThat(sharedFields(unit)).isZero();
        assertThat(budget(service)).isEqualTo((long) Math.floor(HEAP * 0.4 / 24));
        assertThat(info.details()).containsEntry("astCompaction", "off")
                .containsEntry("retainedBytesPerSourceByte", 24)
                .containsEntry("budgetCeilingSourceBytes", (long) Math.floor(HEAP * 0.4 / 24));
        assertThat(info.message()).contains("÷ 24 retained bytes per source byte")
                .contains("; parsed trees are not compacted; ");
    }

    @Test
    void nodesCompactsTreesAndBudgetsWithTheCompactedConstant(@TempDir Path dir) throws IOException {
        Path file = source(dir);
        int compacted = ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED;

        ParseService service = forRun(dir, AstCompaction.forTesting(AstCompaction.Mode.NODES));
        CompilationUnit unit = service.parse(file).compilationUnit().orElseThrow();
        Diagnostic info = info(service);

        assertThat(compacted).isLessThan(ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED);
        assertThat(sharedFields(unit)).isPositive();
        assertThat(budget(service)).isEqualTo((long) Math.floor(HEAP * 0.4 / compacted));
        assertThat(info.details()).containsEntry("astCompaction", "nodes")
                .containsEntry("retainedBytesPerSourceByte", compacted);
        assertThat(info.message()).contains("÷ " + compacted + " retained bytes per source byte")
                .contains("; parsed trees share empty node lists; ");
    }

    @Test
    void theRatioFollowsTheMode() {
        assertThat(ParseService.retainedBytesPerSourceByte(AstCompaction.Mode.OFF)).isEqualTo(24);
        assertThat(ParseService.retainedBytesPerSourceByte(AstCompaction.Mode.NODES))
                .isEqualTo(ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED);
    }

    /** Plan gate r1: a later forRun in the same run cannot switch the trees away from the budget. */
    @Test
    void aRunKeepsTheCompactorItsContextWasResolvedWith(@TempDir Path dir) throws IOException {
        Path file = source(dir);
        ParseRunState runState = ParseRunState.create();

        ParseService first = ParseService.forRun(runState, profile(dir), Optional.of(21), 21, "gen-1",
                HeapProbe.fixed(HEAP), AstCompaction.NONE);
        ParseService second = ParseService.forRun(runState, profile(dir), Optional.of(21), 21, "gen-1",
                HeapProbe.fixed(HEAP), AstCompaction.forTesting(AstCompaction.Mode.NODES));
        Path other = Files.writeString(dir.resolve("Other.java"), "package p; class Other { void m() {} }");

        assertThat(sharedFields(second.parse(other).compilationUnit().orElseThrow())).isZero();
        assertThat(sharedFields(first.parse(file).compilationUnit().orElseThrow())).isZero();
        assertThat(budget(second)).isEqualTo((long) Math.floor(HEAP * 0.4 / 24));
    }

    private static ParseService forRun(Path dir, AstCompaction compaction) {
        return ParseService.forRun(ParseRunState.create(), profile(dir), Optional.of(21), 21, "gen-1",
                HeapProbe.fixed(HEAP), compaction);
    }

    private static ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(), Map.of(), List.of(), Map.of(), "gen-1");
    }

    private static Path source(Path dir) throws IOException {
        return Files.writeString(dir.resolve("A.java"), "package p;\n/** doc */\nclass A { int f; void m() { f++; } }\n");
    }

    private static Diagnostic info(ParseService service) {
        List<Diagnostic> matching = service.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.PARSE_CACHE.equals(d.code())).toList();
        assertThat(matching).hasSize(1);
        return matching.getFirst();
    }

    /** The budget at occupancy 0, which the INFO record carries as the ceiling. */
    private static long budget(ParseService service) {
        return (long) info(service).details().get("budgetCeilingSourceBytes");
    }

    private static int sharedFields(CompilationUnit unit) {
        int shared = 0;
        for (Node node : NodeListFields.allNodes(unit)) {
            shared += NodeListFields.sharedCount(node);
        }
        return shared;
    }

    private static Logger capturing(List<LogRecord> records) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }
}
