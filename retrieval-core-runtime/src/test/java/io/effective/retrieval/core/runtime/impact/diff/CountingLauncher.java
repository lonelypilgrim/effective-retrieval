package io.effective.retrieval.core.runtime.impact.diff;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Feature 531: records every process the reader starts, then delegates (or answers with a fixed result). */
public final class CountingLauncher implements ProcessLauncher {

    /** One recorded call: the argument vector and the environment it was given. */
    public record Call(List<String> command, Map<String, String> env, byte[] stdin) {
    }

    private final ProcessLauncher delegate;
    private final List<Call> calls = Collections.synchronizedList(new ArrayList<>());

    public CountingLauncher(ProcessLauncher delegate) {
        this.delegate = delegate;
    }

    public static CountingLauncher system() {
        return new CountingLauncher(ProcessLauncher.system());
    }

    @Override
    public Result run(List<String> command, Path cwd, Map<String, String> env, byte[] stdin, Duration timeout,
            long maxStdoutBytes) {
        calls.add(new Call(List.copyOf(command), Map.copyOf(env), stdin));
        return delegate.run(command, cwd, env, stdin, timeout, maxStdoutBytes);
    }

    public List<Call> calls() {
        return List.copyOf(calls);
    }

    /** The git subcommand of each call (the first argument after the global options), in call order. */
    public List<String> subcommands() {
        List<String> names = new ArrayList<>();
        for (Call call : calls()) {
            List<String> args = call.command();
            for (int i = 1; i < args.size(); i++) {
                String arg = args.get(i);
                if (arg.equals("-C") || arg.equals("-c")) {
                    i++;
                } else if (!arg.startsWith("-")) {
                    names.add(arg);
                    break;
                }
            }
        }
        return names;
    }
}
