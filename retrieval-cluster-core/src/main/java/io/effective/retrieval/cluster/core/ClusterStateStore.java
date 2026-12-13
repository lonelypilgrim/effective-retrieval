package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterSnapshot;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Category.*;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Operation.*;

/** Single-writer store: only an atomic control replacement makes a complete slot eligible. */
public final class ClusterStateStore {
    public enum Availability { ABSENT, AVAILABLE, RECOVERED, UNAVAILABLE }
    public record Reference(int slot, String publicationId) { }
    public record LoadOutcome(Availability availability, ClusterSnapshot snapshot, List<ClusterLineageEntry> lineage,
                              String projectionSignature, Reference reference, ClusterSnapshotLoadException failure,
                              boolean pendingInvalidation, boolean intentionalReset) {
        public boolean available() { return availability == Availability.AVAILABLE || recovered(); }
        public boolean recovered() { return availability == Availability.RECOVERED; }
    }
    public record PublishOutcome(ClusterSnapshot snapshot, Reference reference, String projectionSignature,
                                 boolean intentionalReset, List<ClusterSnapshotLoadException> warnings) {
        public PublishOutcome { warnings = List.copyOf(warnings); }
        public boolean committed() { return true; }
    }
    public record InvalidationOutcome(boolean retired, boolean changed, boolean intentVisible, boolean intentDurable,
                                      List<ClusterSnapshotLoadException> warnings) {
        public InvalidationOutcome { warnings = List.copyOf(warnings); }
    }

    enum Phase {
        READ_CONTROL, READ_SLOT, READ_LEGACY, AFTER_CONTROL_READ, BEFORE_CONTROL_RECHECK,
        BEFORE_STAGE, AFTER_SLOT_FORCE, AFTER_SLOT_MOVE, BEFORE_ACTIVE_CONTROL, AFTER_ACTIVE_CONTROL,
        FORCE_DIRECTORY, BEFORE_INTENT_CONTROL, AFTER_INTENT_CONTROL, AFTER_INTENT_DURABLE,
        BEFORE_RETIRE, AFTER_RETIRE, WRITE_FILE, FORCE_FILE, MOVE_FILE, DELETE_FILE,
        BEFORE_RETIRED_CONTROL, AFTER_RETIRED_CONTROL
    }
    @FunctionalInterface
    interface Probe { void before(Phase phase, Path path) throws IOException; }
    private final Probe probe;
    private final ClusterStateCodec codec = new ClusterStateCodec();
    private static final List<String> TEMPS = List.of("slot.tmp", "snapshot-view.tmp", "lineage-view.tmp", "control.tmp");

    public ClusterStateStore() { this((phase, path) -> { }); }
    ClusterStateStore(Probe probe) { this.probe = Objects.requireNonNull(probe); }

    /** A failed slot/legacy read must still recheck control before returning its failure or fallback. */
    public LoadOutcome load(Path workspace) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Observation first = observe(workspace);
            LoadOutcome outcome;
            try {
                probe.before(Phase.AFTER_CONTROL_READ, control(workspace));
                outcome = first.failure() == null ? readSelected(workspace, first.bytes()) : unavailable(first.failure(), false);
            } catch (ClusterSnapshotLoadException ex) {
                outcome = unavailable(ex, false);
            } catch (IOException ex) {
                outcome = unavailable(failure(LOAD, IO, ex, false, false, false), false);
            }
            try { probe.before(Phase.BEFORE_CONTROL_RECHECK, control(workspace)); }
            catch (IOException ex) { outcome = unavailable(failure(LOAD, IO, ex, false, false, false), false); }
            Observation last = observe(workspace);
            if (first.same(last)) { return outcome; }
        }
        return unavailable(failure(LOAD, TRANSIENT_CHANGED, null, false, false, false), false);
    }

    public PublishOutcome publish(Path workspace, ClusterSnapshot snapshot, List<ClusterLineageEntry> lineage,
                                  String projectionSignature) {
        LoadOutcome previous = load(workspace);
        if (previous.availability() == Availability.UNAVAILABLE) {
            throw failure(PUBLISH, previous.failure().category(), previous.failure(), false,
                    previous.pendingInvalidation(), false);
        }
        return publishVerified(workspace, snapshot, lineage, projectionSignature, previous);
    }

    /** Only the enabled step may finish pending retirement directly into a new ACTIVE commit. */
    PublishOutcome resetPending(Path workspace, ClusterSnapshot snapshot, List<ClusterLineageEntry> lineage,
                                String projectionSignature) {
        LoadOutcome pending = load(workspace);
        if (!pending.pendingInvalidation()) {
            throw failure(PUBLISH, INCOMPLETE, pending.failure(), false, false, false);
        }
        var retirement = retire(workspace, pending, true);
        if (!retirement.warnings().isEmpty()) { throw retirement.warnings().getFirst(); }
        // No caller supplies this prior. Old data and both directories have been forced under intent.
        try { return publishVerified(workspace, snapshot, lineage, projectionSignature, absent(true)); }
        catch (ClusterSnapshotLoadException ex) { throw failure(PUBLISH, ex.category(), ex, false, true, true); }
    }

    private PublishOutcome publishVerified(Path workspace, ClusterSnapshot snapshot, List<ClusterLineageEntry> lineage,
                                           String projectionSignature, LoadOutcome previous) {
        String id = UUID.randomUUID().toString();
        byte[] candidate;
        try { candidate = codec.encodeState(id, snapshot, lineage, projectionSignature); }
        catch (ClusterSnapshotLoadException ex) { throw failure(PUBLISH, ex.category(), ex, false, false, false); }
        ClusterStateCodec.State decoded = codec.state(candidate, id);
        Reference prior = previous.reference();
        Reference next;
        boolean created;
        try {
            created = ensureDirectory(workspace);
            Observation observed = observe(workspace);
            if (observed.failure() != null) { throw observed.failure(); }
            var active = observed.bytes() == null ? null : codec.control(observed.bytes());
            int free = freeSlot(active);
            if (previous.available() && prior == null) {
                prior = new Reference(free, UUID.randomUUID().toString());
                stage(workspace, prior.slot(), codec.encodeState(prior.publicationId(), previous.snapshot(), previous.lineage(), null));
                free = (free + 1) % 3;
            }
            next = new Reference(free, id);
            stage(workspace, free, candidate);
            byte[] controlBytes = codec.encodeControl(new ClusterStateCodec.Control("ACTIVE", next, prior));
            writeForced(directory(workspace).resolve("control.tmp"), controlBytes);
            probe.before(Phase.BEFORE_ACTIVE_CONTROL, control(workspace));
            move(directory(workspace).resolve("control.tmp"), control(workspace));
        } catch (ClusterSnapshotLoadException ex) {
            throw failure(PUBLISH, ex.category(), ex, false, false, false);
        } catch (IOException ex) {
            throw failure(PUBLISH, IO, ex, false, false, false);
        }
        // The atomic rename above is the commit, even if a subsequent force or view refresh fails.
        List<ClusterSnapshotLoadException> warnings = new ArrayList<>();
        try {
            probe.before(Phase.AFTER_ACTIVE_CONTROL, control(workspace));
            forceDirectory(directory(workspace));
            if (created) { forceDirectory(workspace); }
        } catch (IOException ex) { warn(warnings, CLEANUP, ex, true); }
        Reference retained = prior;
        for (int slot = 0; slot < 3; slot++) {
            if (slot != next.slot() && (retained == null || slot != retained.slot())) {
                try { delete(slot(workspace, slot)); }
                catch (IOException ex) { warn(warnings, CLEANUP, ex, true); }
            }
        }
        refreshView(workspace, "snapshot-view.tmp", "cluster-snapshot.json", codec.snapshotBytes(decoded.snapshot()), warnings);
        refreshView(workspace, "lineage-view.tmp", "cluster-lineage.json",
                codec.lineageBytes(decoded.snapshot(), decoded.lineage()), warnings);
        try { forceDirectory(workspace); }
        catch (IOException ex) { warn(warnings, CLEANUP, ex, true); }
        return new PublishOutcome(decoded.snapshot(), next, projectionSignature, previous.intentionalReset(), warnings);
    }

    /** A visible but unforced INVALIDATING record is kept; no retirement happens until force succeeds. */
    public InvalidationOutcome invalidate(Path workspace) {
        return retire(workspace, load(workspace), false);
    }

    private InvalidationOutcome retire(Path workspace, LoadOutcome loaded, boolean keepIntent) {
        if (loaded.availability() == Availability.ABSENT) {
            return new InvalidationOutcome(true, false, loaded.intentionalReset(), loaded.intentionalReset(), List.of());
        }
        boolean visible = loaded.pendingInvalidation();
        try {
            boolean created = ensureDirectory(workspace);
            if (!visible) {
                writeForced(directory(workspace).resolve("control.tmp"),
                        codec.encodeControl(new ClusterStateCodec.Control("INVALIDATING", null, null)));
                probe.before(Phase.BEFORE_INTENT_CONTROL, control(workspace));
                move(directory(workspace).resolve("control.tmp"), control(workspace));
                visible = true;
                probe.before(Phase.AFTER_INTENT_CONTROL, control(workspace));
            }
            // Also required on every fresh retry: a visible intent does not prove its directory was forced.
            forceDirectory(directory(workspace));
            if (created) { forceDirectory(workspace); }
        } catch (IOException ex) {
            throw failure(INVALIDATE, IO, ex, false, visible, false);
        }
        List<ClusterSnapshotLoadException> warnings = new ArrayList<>();
        boolean retired = false;
        try {
            probe.before(Phase.AFTER_INTENT_DURABLE, control(workspace));
            List<Path> paths = new ArrayList<>();
            paths.add(workspace.resolve("cluster-snapshot.json"));
            paths.add(workspace.resolve("cluster-lineage.json"));
            for (int slot = 2; slot >= 0; slot--) { paths.add(slot(workspace, slot)); }
            for (String temp : TEMPS) { paths.add(directory(workspace).resolve(temp)); }
            for (Path path : paths) {
                probe.before(Phase.BEFORE_RETIRE, path);
                delete(path);
                probe.before(Phase.AFTER_RETIRE, path);
            }
            forceDirectory(workspace);
            forceDirectory(directory(workspace));
            if (!keepIntent) {
                writeForced(directory(workspace).resolve("control.tmp"),
                        codec.encodeControl(new ClusterStateCodec.Control("RETIRED", null, null)));
                probe.before(Phase.BEFORE_RETIRED_CONTROL, control(workspace));
                move(directory(workspace).resolve("control.tmp"), control(workspace));
                retired = true;
                probe.before(Phase.AFTER_RETIRED_CONTROL, control(workspace));
                forceDirectory(directory(workspace));
            }
        } catch (IOException ex) { warn(warnings, INVALIDATE, ex, false); }
        return new InvalidationOutcome(retired, true, true, true, warnings);
    }

    private LoadOutcome readSelected(Path workspace, byte[] controlBytes) throws IOException {
        if (controlBytes == null) { return legacy(workspace); }
        var control = codec.control(controlBytes);
        if (control.mode().equals("RETIRED")) { return absent(true); }
        if (control.mode().equals("INVALIDATING")) {
            return unavailable(failure(LOAD, INCOMPLETE, null, false, true, false), true);
        }
        ClusterSnapshotLoadException currentFailure;
        try { return available(readSlot(workspace, control.current()), control.current(), false); }
        catch (ClusterSnapshotLoadException ex) { currentFailure = ex; }
        if (control.previous() != null) {
            try { return available(readSlot(workspace, control.previous()), control.previous(), true); }
            catch (ClusterSnapshotLoadException ignored) { /* No other reference is committed. */ }
        }
        return unavailable(currentFailure, false);
    }

    private ClusterStateCodec.State readSlot(Path workspace, Reference reference) {
        try {
            byte[] bytes = read(slot(workspace, reference.slot()), Phase.READ_SLOT);
            if (bytes == null) { throw failure(LOAD, ABSENT_COMPONENT, null, false, false, false); }
            return codec.state(bytes, reference.publicationId());
        } catch (IOException ex) { throw failure(LOAD, IO, ex, false, false, false); }
    }

    private LoadOutcome legacy(Path workspace) throws IOException {
        byte[] snapshot = read(workspace.resolve("cluster-snapshot.json"), Phase.READ_LEGACY);
        byte[] lineage = read(workspace.resolve("cluster-lineage.json"), Phase.READ_LEGACY);
        if (snapshot == null && lineage == null) {
            if (hasEntries(directory(workspace))) {
                return unavailable(failure(LOAD, INCOMPLETE, null, false, false, false), false);
            }
            return absent(false);
        }
        if (snapshot == null || lineage == null) {
            return unavailable(failure(LOAD, INCOMPLETE, null, false, false, false), false);
        }
        return available(codec.legacy(snapshot, lineage), null, false);
    }

    private record Observation(byte[] bytes, ClusterSnapshotLoadException failure) {
        boolean same(Observation other) {
            return Arrays.equals(bytes, other.bytes) && (failure == null ? other.failure == null
                    : other.failure != null && failure.category() == other.failure.category());
        }
    }
    private Observation observe(Path workspace) {
        try {
            checkDirectory(workspace);
            checkDirectory(directory(workspace));
            return new Observation(read(control(workspace), Phase.READ_CONTROL), null);
        } catch (IOException ex) { return new Observation(null, failure(LOAD, IO, ex, false, false, false)); }
    }

    private int freeSlot(ClusterStateCodec.Control active) {
        for (int slot = 0; slot < 3; slot++) {
            if (active == null || (active.current() == null || slot != active.current().slot())
                    && (active.previous() == null || slot != active.previous().slot())) { return slot; }
        }
        throw new IllegalStateException("Three slots must include an unreferenced candidate slot");
    }
    private void stage(Path workspace, int slot, byte[] bytes) throws IOException {
        Path temp = directory(workspace).resolve("slot.tmp");
        probe.before(Phase.BEFORE_STAGE, slot(workspace, slot));
        writeForced(temp, bytes);
        probe.before(Phase.AFTER_SLOT_FORCE, temp);
        move(temp, slot(workspace, slot));
        probe.before(Phase.AFTER_SLOT_MOVE, slot(workspace, slot));
        forceDirectory(directory(workspace));
    }
    private void refreshView(Path workspace, String tempName, String viewName, byte[] bytes,
                             List<ClusterSnapshotLoadException> warnings) {
        try {
            Path temp = directory(workspace).resolve(tempName);
            writeForced(temp, bytes);
            move(temp, workspace.resolve(viewName));
        } catch (IOException ex) { warn(warnings, CLEANUP, ex, true); }
    }
    private boolean ensureDirectory(Path workspace) throws IOException {
        checkDirectory(workspace);
        Files.createDirectories(workspace);
        Path dir = directory(workspace);
        checkDirectory(dir);
        boolean created = attributes(dir) == null;
        Files.createDirectories(dir);
        if (created) { forceDirectory(workspace); }
        return created;
    }
    private byte[] read(Path path, Phase phase) throws IOException {
        probe.before(phase, path);
        BasicFileAttributes attrs = attributes(path);
        if (attrs == null) { return null; }
        regular(attrs);
        try (var input = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return input.readAllBytes();
        } catch (NoSuchFileException ex) { return null; }
    }
    private void writeForced(Path path, byte[] bytes) throws IOException {
        probe.before(Phase.WRITE_FILE, path);
        BasicFileAttributes attrs = attributes(path);
        if (attrs != null) { regular(attrs); }
        try (var channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) { channel.write(buffer); }
            probe.before(Phase.FORCE_FILE, path);
            channel.force(true);
        }
    }
    private void move(Path source, Path target) throws IOException {
        probe.before(Phase.MOVE_FILE, target);
        BasicFileAttributes attrs = attributes(target);
        if (attrs != null) { regular(attrs); }
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    private void delete(Path path) throws IOException {
        probe.before(Phase.DELETE_FILE, path);
        BasicFileAttributes attrs = attributes(path);
        if (attrs != null) { regular(attrs); }
        Files.deleteIfExists(path);
    }
    private void forceDirectory(Path path) throws IOException {
        probe.before(Phase.FORCE_DIRECTORY, path);
        checkDirectory(path);
        try (var channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
    }
    private BasicFileAttributes attributes(Path path) throws IOException {
        try { return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException ex) { return null; }
    }
    private void checkDirectory(Path path) throws IOException {
        BasicFileAttributes attrs = attributes(path);
        if (attrs != null && (attrs.isSymbolicLink() || !attrs.isDirectory())) {
            throw new IOException("Cluster storage directory must be a directory, not a link");
        }
    }
    private void regular(BasicFileAttributes attrs) throws IOException {
        if (attrs.isSymbolicLink() || !attrs.isRegularFile()) { throw new IOException("Cluster storage file must be a regular file"); }
    }
    private boolean hasEntries(Path directory) throws IOException {
        if (attributes(directory) == null) { return false; }
        checkDirectory(directory);
        try (var stream = Files.newDirectoryStream(directory)) { return stream.iterator().hasNext(); }
    }
    private Path directory(Path workspace) { return workspace.resolve("cluster-state"); }
    private Path control(Path workspace) { return directory(workspace).resolve("control.json"); }
    private Path slot(Path workspace, int slot) { return directory(workspace).resolve("slot-" + slot + ".json"); }
    private LoadOutcome absent(boolean reset) {
        return new LoadOutcome(Availability.ABSENT, null, List.of(), null, null, null, false, reset);
    }
    private LoadOutcome available(ClusterStateCodec.State state, Reference reference, boolean recovered) {
        return new LoadOutcome(recovered ? Availability.RECOVERED : Availability.AVAILABLE,
                state.snapshot(), state.lineage(), state.projectionSignature(), reference, null, false, false);
    }
    private LoadOutcome unavailable(ClusterSnapshotLoadException failure, boolean pending) {
        return new LoadOutcome(Availability.UNAVAILABLE, null, List.of(), null, null, failure, pending, false);
    }
    private void warn(List<ClusterSnapshotLoadException> warnings, ClusterSnapshotLoadException.Operation operation,
                      IOException cause, boolean committed) {
        if (warnings.isEmpty()) { warnings.add(failure(operation, IO, cause, committed, operation == INVALIDATE, operation == INVALIDATE)); }
    }
    private ClusterSnapshotLoadException failure(ClusterSnapshotLoadException.Operation operation,
                                                ClusterSnapshotLoadException.Category category, Throwable cause,
                                                boolean committed, boolean visible, boolean durable) {
        return new ClusterSnapshotLoadException(operation, category, "Cluster storage " + operation.name().toLowerCase()
                + " failed: " + category.name().toLowerCase(), cause, committed, visible, durable);
    }
}
