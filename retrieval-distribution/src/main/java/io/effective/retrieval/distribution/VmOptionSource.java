package io.effective.retrieval.distribution;

import com.sun.management.HotSpotDiagnosticMXBean;
import io.effective.retrieval.distribution.JvmMemoryGate.Observation;
import io.effective.retrieval.distribution.JvmMemoryGate.State;
import java.lang.management.ManagementFactory;

/**
 * Feature 368 (FR-003, G3) — the injectable seam over the JVM's own diagnostics.
 *
 * <p>Three states, and only the MEASURED {@link IllegalArgumentException} for an unknown name means
 * ABSENT. Bean unavailability, a {@link SecurityException}, any other {@link RuntimeException} and any
 * {@link Error} mean UNKNOWN — an unknown is not a proven violation, and reporting it as absent would
 * make ER recommend a flag the JVM may not even have.
 */
@FunctionalInterface
public interface VmOptionSource {

    Observation get(String name);

    /** FR-002 — recorded for the operator, never a tie-breaker and never an input to a decision. */
    default long runtimeMaxMemoryBytes() {
        return Runtime.getRuntime().maxMemory();
    }

    /** Reads one option as {@code {value, origin}}; any throw is classified by {@link #fromLookup}. */
    @FunctionalInterface
    interface OptionLookup {
        String[] read(String name);
    }

    static VmOptionSource platform() {
        return fromLookup(name -> {
            HotSpotDiagnosticMXBean bean =
                    ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            var option = bean.getVMOption(name);
            return new String[] {option.getValue(), option.getOrigin().name()};
        });
    }

    /** The classification itself, separately testable without a real bean (FR-021, sabotage ii). */
    static VmOptionSource fromLookup(OptionLookup lookup) {
        return name -> {
            try {
                String[] valueAndOrigin = lookup.read(name);
                return new Observation(name, State.PRESENT, valueAndOrigin[0], valueAndOrigin[1]);
            } catch (IllegalArgumentException absent) {
                return new Observation(name, State.ABSENT, null, null);
            } catch (RuntimeException | Error unknown) {
                return new Observation(name, State.UNKNOWN, null, null);
            }
        };
    }
}
