package io.effective.retrieval.distribution;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.distribution.JvmMemoryGate.Diagnostic;
import io.effective.retrieval.distribution.JvmMemoryGate.Observation;
import io.effective.retrieval.distribution.JvmMemoryGate.Report;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 368 — M2.0's STRUCTURED arm. It builds the production {@link VmOptionSource#platform()}, runs
 * the production {@link JvmMemoryGate} for the entry point named in {@code args[0]}, and writes the whole
 * {@link Report} to its own stdout as JSON.
 *
 * <p><b>Test scope. It adds no entry point, no class and no behaviour to the shipped jar</b> (FR-019,
 * SC-012) — it is launched on a classpath of {@code <shaded jar>:<target/test-classes>}, which is also
 * what supplies Jackson to this writer.
 *
 * <p>Why the oracle is split at all: FR-006 makes cells (ii) and (vi) SILENT and G9 keeps
 * {@code MaxRAMPercentage} off every diagnostic line, so a stderr-only jar IT reads identical bytes
 * whether the percentage observation exists or not — it could not fail sabotage (viii)'s "drop the
 * observation" direction at all. That reading is asserted from this record instead.
 */
public final class JvmGateProbeMain {

    private JvmGateProbeMain() {
    }

    public static void main(String[] args) throws Exception {
        JvmMemoryGate.EntryPoint entryPoint = JvmMemoryGate.EntryPoint.valueOf(args[0]);
        Report report = JvmMemoryGate.evaluate(VmOptionSource.platform(), entryPoint);
        System.out.println(new ObjectMapper().writeValueAsString(toMap(report)));
    }

    static Map<String, Object> toMap(Report report) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("entryPoint", report.entryPoint().name());
        List<Object> flags = new ArrayList<>();
        report.flags().forEach(flag -> flags.add(observation(flag)));
        root.put("flags", flags);
        Map<String, Object> heap = new LinkedHashMap<>();
        heap.put("maxHeapBytes", report.heap().maxHeapBytes());
        heap.put("origin", report.heap().origin());
        heap.put("runtimeMaxMemoryBytes", report.heap().runtimeMaxMemoryBytes());
        heap.put("belowAdvisoryThreshold", report.heap().belowAdvisoryThreshold());
        heap.put("maxRamPercentage", observation(report.heap().maxRamPercentage()));
        root.put("heap", heap);
        List<Object> diagnostics = new ArrayList<>();
        for (Diagnostic diagnostic : report.diagnostics()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("code", diagnostic.code());
            entry.put("message", diagnostic.message());
            entry.put("remedy", diagnostic.remedy());
            diagnostics.add(entry);
        }
        root.put("diagnostics", diagnostics);
        return root;
    }

    private static Map<String, Object> observation(Observation observation) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", observation.name());
        entry.put("state", observation.state().name());
        entry.put("value", observation.value());
        entry.put("origin", observation.origin());
        return entry;
    }
}
