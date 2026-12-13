package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.distribution.JvmMemoryGate.Diagnostic;
import io.effective.retrieval.distribution.JvmMemoryGate.EntryPoint;
import io.effective.retrieval.distribution.JvmMemoryGate.Observation;
import io.effective.retrieval.distribution.JvmMemoryGate.Report;
import io.effective.retrieval.distribution.JvmMemoryGate.State;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 368 — the pure gate: FR-001/002/006/009/021/023, SC-013, and both remedy texts exactly. */
class JvmMemoryGateTest {

    private static final long FOUR_GIB = 4_294_967_296L;
    private static final long THREE_GIB = 3_221_225_472L;

    private static List<String> codes(Report report) {
        return report.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static Diagnostic only(Report report, String code) {
        List<Diagnostic> matches = report.diagnostics().stream()
                .filter(diagnostic -> diagnostic.code().equals(code)).toList();
        assertThat(matches).as("exactly one %s", code).hasSize(1);
        return matches.get(0);
    }

    // ------------------------------------------------------------------ FR-001 / FR-021: three states

    /**
     * FR-001 / G3 — ONLY the measured {@code IllegalArgumentException} for an unknown name yields ABSENT.
     * An implementation that catches {@code RuntimeException} and calls the result ABSENT is sabotage (ii)
     * and is the single most plausible-looking wrong implementation in this feature.
     */
    @Test
    void aFlagHasThreeStatesAndOnlyTheMeasuredExceptionMeansAbsent() {
        assertThat(VmOptionSource.fromLookup(name -> new String[] {"false", "DEFAULT"}).get("X"))
                .isEqualTo(new Observation("X", State.PRESENT, "false", "DEFAULT"));
        assertThat(VmOptionSource.fromLookup(name -> {
            throw new IllegalArgumentException("VM option \"" + name + "\" does not exist");
        }).get("X")).isEqualTo(new Observation("X", State.ABSENT, null, null));

        for (RuntimeException failure : List.of(new IllegalStateException("bean unavailable"),
                new SecurityException("denied"), new NullPointerException(),
                new UnsupportedOperationException("non-HotSpot JVM"))) {
            assertThat(VmOptionSource.fromLookup(name -> {
                throw failure;
            }).get("X"))
                    .as("%s is UNKNOWN, never ABSENT — an unknown is not a proven violation, and failing "
                            + "on it would break CI on any JVM whose diagnostics ER cannot read",
                            failure.getClass().getSimpleName())
                    .isEqualTo(new Observation("X", State.UNKNOWN, null, null));
        }
        assertThat(VmOptionSource.fromLookup(name -> {
            throw new NoClassDefFoundError("jdk.management");
        }).get("X"))
                .as("and the ERROR arm, which a `catch (Exception)` misses entirely — an absent "
                        + "jdk.management module is exactly how this reaches a real operator")
                .isEqualTo(new Observation("X", State.UNKNOWN, null, null));
    }

    /** FR-021.3 — at most ONE probe-unavailable line however many observations are unknown. */
    @Test
    void anUnknownObservationIsNeverAViolationAndIsReportedOnce() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION")
                .unknown(JvmMemoryGate.FLAG_COMPACT_OBJECT_HEADERS)
                .unknown(JvmMemoryGate.FLAG_STRING_DEDUPLICATION);
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);

        assertThat(codes(report))
                .as("FR-021.3 / FR-009: one probe-unavailable line, and no flag recommendation — ER has "
                        + "proven nothing missing")
                .containsExactly(JvmMemoryGate.CODE_PROBE_UNAVAILABLE);
        assertThat(only(report, JvmMemoryGate.CODE_PROBE_UNAVAILABLE).remedy())
                .as("FR-021.3: it recommends NOTHING")
                .isEmpty();
        assertThat(only(report, JvmMemoryGate.CODE_PROBE_UNAVAILABLE).message())
                .as("FR-021.3: and it names what could not be read")
                .isEqualTo("could not read JVM options: UseCompactObjectHeaders, UseStringDeduplication");
    }

    /**
     * The defect the final review found (Important 1). {@code parseBytes} returns {@code -1} for THREE
     * shapes — {@code UNKNOWN}, {@code ABSENT}, and a {@code PRESENT} value that is not a long — but the
     * guard keyed on {@code UNKNOWN} alone, so the other two fell into the advisory branch and reported
     * <i>maximum heap is -1 bytes, below the 4294967296-byte advisory threshold</i>: a proven 3.99 GiB
     * deficit ER never measured. Because {@code LaunchDispatch.failsUnderOptIn} keys on that code, it also
     * made every {@code ER_JVM_GATE=strict} CLI launch exit 3 permanently, on a machine with any amount of
     * RAM — while G7's invariant is that an unread option never fails. {@code ABSENT} is reachable on a
     * JVM whose {@code HotSpotDiagnosticMXBean} answers but does not carry the option name; it is not
     * HotSpot/Temurin, where {@code MaxHeapSize} is always a present decimal.
     */
    @Test
    void aHeapReadingThatIsNotAPresentNumberIsUnreadableAndIsNeverADeficit() {
        List<StubVmOptionSource> unreadable = List.of(
                StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn()
                        .absent(JvmMemoryGate.OPTION_MAX_HEAP_SIZE),
                StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn()
                        .present(JvmMemoryGate.OPTION_MAX_HEAP_SIZE, "not-a-number", "ERGONOMIC"),
                StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn()
                        .unknown(JvmMemoryGate.OPTION_MAX_HEAP_SIZE));

        for (StubVmOptionSource source : unreadable) {
            Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);

            assertThat(codes(report))
                    .as("one probe-unavailable line and NO heap advisory: ER did not read the heap, so it "
                            + "has proven no deficit and recommends nothing")
                    .containsExactly(JvmMemoryGate.CODE_PROBE_UNAVAILABLE);
            assertThat(only(report, JvmMemoryGate.CODE_PROBE_UNAVAILABLE).message())
                    .isEqualTo("could not read JVM options: MaxHeapSize");
            assertThat(report.heap().maxHeapBytes())
                    .as("the sentinel is still carried on the record — it is the ONE reading that says "
                            + "'unread', and hiding it would make the three shapes indistinguishable from "
                            + "a zero-byte heap")
                    .isEqualTo(-1L);
            assertThat(report.heap().belowAdvisoryThreshold())
                    .as("and the STRUCTURED derivation says so too. The probe writes this field to its own "
                            + "stdout, so a `true` here is a published false claim that SC-004's structured "
                            + "arm reads as a real reading")
                    .isFalse();
        }
    }

    /** FR-009 — an ABSENT flag is never a violation: ER does not recommend a flag the JVM does not have. */
    @Test
    void anAbsentFlagIsNeverMentionedOrCountedAgainstTheOperator() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION")
                .absent(JvmMemoryGate.FLAG_COMPACT_OBJECT_HEADERS)
                .present(JvmMemoryGate.FLAG_STRING_DEDUPLICATION, "false", "DEFAULT");
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);

        assertThat(codes(report)).containsExactly(JvmMemoryGate.CODE_FLAG_ABSENT);
        assertThat(only(report, JvmMemoryGate.CODE_FLAG_ABSENT).message())
                .doesNotContain(JvmMemoryGate.FLAG_COMPACT_OBJECT_HEADERS)
                .contains(JvmMemoryGate.FLAG_STRING_DEDUPLICATION);
    }

    /** FR-009 — nor is a flag already satisfied, REGARDLESS of origin (a `true` via ENVIRON_VAR counts). */
    @Test
    void aSatisfiedFlagIsNeverMentionedWhateverItsOrigin() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION")
                .present(JvmMemoryGate.FLAG_COMPACT_OBJECT_HEADERS, "true", "ENVIRON_VAR")
                .present(JvmMemoryGate.FLAG_STRING_DEDUPLICATION, "true", "DEFAULT");
        assertThat(codes(JvmMemoryGate.evaluate(source, EntryPoint.CLI))).isEmpty();
    }

    // ------------------------------------------------------------------ FR-006 / the threshold

    /** FR-006, sabotage (iv) — no banner when nothing is wrong. A gate that always speaks is unread. */
    @Test
    void theGateIsSilentWhenEveryFlagIsSatisfiedAndTheHeapIsAtOrAboveThreshold() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn();
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.SERVE);

        assertThat(report.diagnostics()).as("FR-006: nothing at all").isEmpty();
        assertThat(report.heap().belowAdvisoryThreshold())
                .as("the threshold is STRICTLY <, so exactly 4294967296 does not warn — an off-by-one "
                        + "here is the difference between warning every 16 GiB laptop and warning none")
                .isFalse();
    }

    @Test
    void theAdvisoryThresholdIsStrictlyBelowFourGibibytes() {
        assertThat(StubHeap.report(FOUR_GIB - 1).heap().belowAdvisoryThreshold()).isTrue();
        assertThat(StubHeap.report(FOUR_GIB).heap().belowAdvisoryThreshold()).isFalse();
        assertThat(StubHeap.report(FOUR_GIB + 1).heap().belowAdvisoryThreshold()).isFalse();
    }

    /** Cell (v) in isolation — the heap arm must be able to fire with NO flag missing (sabotage v). */
    @Test
    void theHeapAdvisoryFiresOnItsOwnWithBothFlagsSatisfied() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOn();
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);

        assertThat(codes(report)).containsExactly(JvmMemoryGate.CODE_HEAP_BELOW_ADVISORY);
        assertThat(only(report, JvmMemoryGate.CODE_HEAP_BELOW_ADVISORY).message())
                .as("FR-002 / SC-005: the message quotes MaxHeapSize and the threshold, both exact")
                .isEqualTo("maximum heap is 3221225472 bytes, below the 4294967296-byte advisory threshold");
    }

    // ------------------------------------------------------------------ FR-002 — MaxHeapSize is authoritative

    /**
     * FR-002 — {@code Runtime.maxMemory()} is RECORDED and is never a tie-breaker. The explicit non-event:
     * a disagreement is not an error, produces no diagnostic, and changes no decision.
     */
    @Test
    void aRuntimeMaxMemoryDisagreementIsRecordedAndChangesNothing() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn()
                .runtimeMaxMemory(THREE_GIB);
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);

        assertThat(report.heap().maxHeapBytes()).isEqualTo(FOUR_GIB);
        assertThat(report.heap().runtimeMaxMemoryBytes()).isEqualTo(THREE_GIB);
        assertThat(report.heap().belowAdvisoryThreshold())
                .as("derived from MaxHeapSize ALONE — the disagreeing Runtime.maxMemory() does not enter it")
                .isFalse();
        assertThat(report.diagnostics()).as("and no diagnostic is produced by the disagreement").isEmpty();
    }

    // ------------------------------------------------------------------ FR-023 / G9 — MaxRAMPercentage

    /**
     * FR-023 — the bean returns a {@code double}-shaped string, so the value is asserted as a PARSED
     * NUMBER: {@code "50"} would fail against the measured {@code "50.0"}, and asserting {@code "50.0"}
     * pins a formatting detail of the bean rather than the launch.
     */
    @Test
    void maxRamPercentageIsRecordedAsAParsedNumberWithItsOrigin() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(FOUR_GIB, "ERGONOMIC").flagsOn()
                .present(JvmMemoryGate.OPTION_MAX_RAM_PERCENTAGE, "50.0", "VM_CREATION");
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);
        Observation percentage = report.heap().maxRamPercentage();

        assertThat(Double.parseDouble(percentage.value())).isEqualTo(50.0d);
        assertThat(percentage.origin())
                .as("cell (vii): =25 and unset return the IDENTICAL value and differ only in origin, "
                        + "which is why the origin is asserted and not just the number")
                .isEqualTo("VM_CREATION");
    }

    /** G9, sabotage (viii) both directions — recorded, and never a violation, a remedy or a decision. */
    @Test
    void maxRamPercentageIsNeverAViolationAndNeverNamedInARemedy() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(FOUR_GIB, "ERGONOMIC").flagsOff()
                .present(JvmMemoryGate.OPTION_MAX_RAM_PERCENTAGE, "50.0", "VM_CREATION");
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);

        assertThat(codes(report))
                .as("EXACTLY TWO flag-absent lines, one per closer flag, and no third. Promoting "
                        + "MaxRAMPercentage to a third closer adds one here (sabotage viii), which a "
                        + "presence-only assertion on the code would not notice")
                .containsExactly(JvmMemoryGate.CODE_FLAG_ABSENT, JvmMemoryGate.CODE_FLAG_ABSENT);
        for (Diagnostic diagnostic : report.diagnostics()) {
            assertThat(diagnostic.message() + " " + diagnostic.remedy())
                    .as("no diagnostic ever NAMES MaxRAMPercentage as an observation (FR-023, FR-009)")
                    .doesNotContain(JvmMemoryGate.OPTION_MAX_RAM_PERCENTAGE + " ")
                    .doesNotContain("MaxRAMPercentage is");
        }
        assertThat(report.heap().maxRamPercentage().state())
                .as("and dropping the observation entirely is the OTHER direction of sabotage (viii), "
                        + "catchable only on the structured reading")
                .isEqualTo(State.PRESENT);
    }

    // ------------------------------------------------------------------ FR-008 — the two remedy texts

    /** Sabotage (x) — swap the two entry-point remedy texts and this must fail on BOTH branches. */
    @Test
    void bothEntryPointRemedyTextsAreExactAndDistinct() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOff();

        Report cli = JvmMemoryGate.evaluate(source, EntryPoint.CLI);
        assertThat(only(cli, JvmMemoryGate.CODE_HEAP_BELOW_ADVISORY).remedy())
                .isEqualTo("add -XX:MaxRAMPercentage=50 to JAVA_OPTS, or launch through ./index.sh");
        assertThat(cli.diagnostics().get(0).remedy())
                .isEqualTo("add -XX:+UseCompactObjectHeaders to JAVA_OPTS, or launch through ./index.sh");

        Report serve = JvmMemoryGate.evaluate(source, EntryPoint.SERVE);
        assertThat(only(serve, JvmMemoryGate.CODE_HEAP_BELOW_ADVISORY).remedy())
                .isEqualTo("add \"-XX:MaxRAMPercentage=50\" to the MCP client config's args, "
                        + "or set JAVA_TOOL_OPTIONS");
        assertThat(serve.diagnostics().get(0).remedy())
                .isEqualTo("add \"-XX:+UseCompactObjectHeaders\" to the MCP client config's args, "
                        + "or set JAVA_TOOL_OPTIONS");
        assertThat(serve.entryPoint())
                .as("FR-003: the entry point is an INPUT carried on the result, so SC-004's structured arm "
                        + "can assert the remedy instead of substring-matching rendered text")
                .isEqualTo(EntryPoint.SERVE);
    }

    /** The diagnostics list is ORDERED: both flags in probe order, then the heap. */
    @Test
    void diagnosticsAreOrderedFlagsFirstInProbeOrderThenHeap() {
        StubVmOptionSource source = StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOff();
        Report report = JvmMemoryGate.evaluate(source, EntryPoint.CLI);

        assertThat(report.diagnostics().stream().map(Diagnostic::message).toList()).containsExactly(
                "UseCompactObjectHeaders is available on this JVM and is not enabled",
                "UseStringDeduplication is available on this JVM and is not enabled",
                "maximum heap is 3221225472 bytes, below the 4294967296-byte advisory threshold");
        assertThat(report.flags().stream().map(Observation::name).toList())
                .containsExactly(JvmMemoryGate.FLAG_COMPACT_OBJECT_HEADERS,
                        JvmMemoryGate.FLAG_STRING_DEDUPLICATION);
    }

    // ------------------------------------------------------------------ SC-013 — no System.exit, ever

    /**
     * SC-013 — asserted, not assumed. A {@code System.exit} anywhere in the gate would take the MCP server
     * down before it served a byte, for an installed base that changed nothing.
     */
    @Test
    void noFailureShapeExitsTheProcessOrEscapesAsAnUncheckedThrowable() {
        for (StubVmOptionSource source : List.of(
                new StubVmOptionSource(),
                StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOff(),
                StubVmOptionSource.withHeap(FOUR_GIB, "ERGONOMIC").flagsOn())) {
            assertThatCode(() -> JvmMemoryGate.evaluate(source, EntryPoint.SERVE)).doesNotThrowAnyException();
            // TQ-004: not-throwing cannot be this cell's ONLY verification — a gate that returned an
            // empty report for every shape would also never throw, and would satisfy R-2 vacuously.
            Report report = JvmMemoryGate.evaluate(source, EntryPoint.SERVE);
            assertThat(report.entryPoint()).isEqualTo(EntryPoint.SERVE);
            assertThat(report.flags()).hasSize(2);
            assertThat(report.heap()).isNotNull();
        }
    }

    /** The renderer is a pure formatter and never chooses a remedy — the Report already carries it. */
    @Test
    void theRendererEmitsOneLinePerDiagnosticAndNothingWhenSilent() {
        StubVmOptionSource silent = StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn();
        assertThat(JvmAdvisoryRenderer.standard().render(JvmMemoryGate.evaluate(silent, EntryPoint.CLI)))
                .as("FR-006: no banner, no 'all good' line, no version echo")
                .isEmpty();

        StubVmOptionSource speaking = StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOff();
        assertThat(JvmAdvisoryRenderer.standard().render(JvmMemoryGate.evaluate(speaking, EntryPoint.CLI)))
                .containsExactly(
                        "er.jvm.flag-absent: UseCompactObjectHeaders is available on this JVM and is not "
                                + "enabled. Remedy: add -XX:+UseCompactObjectHeaders to JAVA_OPTS, or launch "
                                + "through ./index.sh",
                        "er.jvm.flag-absent: UseStringDeduplication is available on this JVM and is not "
                                + "enabled. Remedy: add -XX:+UseStringDeduplication to JAVA_OPTS, or launch "
                                + "through ./index.sh",
                        "er.jvm.heap-below-advisory: maximum heap is 3221225472 bytes, below the "
                                + "4294967296-byte advisory threshold. Remedy: add -XX:MaxRAMPercentage=50 "
                                + "to JAVA_OPTS, or launch through ./index.sh");
    }

    /** FR-007's parse is a PURE predicate — the gate never calls System.getenv. */
    @Test
    void theOptInIsParsedCaseInsensitivelyAndTrimmed() {
        assertThat(JvmMemoryGate.strictOptIn("strict")).isTrue();
        assertThat(JvmMemoryGate.strictOptIn("  STRICT \t")).isTrue();
        assertThat(JvmMemoryGate.strictOptIn(null)).isFalse();
        assertThat(JvmMemoryGate.strictOptIn("")).isFalse();
        assertThat(JvmMemoryGate.strictOptIn("   ")).isFalse();
        assertThat(JvmMemoryGate.strictOptIn("1")).isFalse();
        assertThat(JvmMemoryGate.strictOptIn("true")).isFalse();
    }

    private static final class StubHeap {
        static Report report(long maxHeapBytes) {
            return JvmMemoryGate.evaluate(
                    StubVmOptionSource.withHeap(maxHeapBytes, "VM_CREATION").flagsOn(), EntryPoint.CLI);
        }
    }
}
