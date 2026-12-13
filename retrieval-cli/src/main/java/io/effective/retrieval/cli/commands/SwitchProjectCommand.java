package io.effective.retrieval.cli.commands;

import java.nio.file.Path;

/**
 * Feature 107 US3: parses the {@code switch-project <projectRoot>} CLI command's single positional argument.
 * The actual bind + status build is delegated by {@code JavaRetrievalCli} to the shared
 * {@code RetrievalCliFacade.switchProject(Path)} (MCP/CLI parity), so this command only owns argument
 * parsing.
 */
public record SwitchProjectCommand(Path projectRoot) {

    /** Returns the parsed command, or {@code null} when the required positional project root is missing. */
    public static SwitchProjectCommand parse(String[] args) {
        if (args == null || args.length == 0 || args[0] == null || args[0].isBlank()
                || args[0].startsWith("--")) {
            return null;
        }
        return new SwitchProjectCommand(Path.of(args[0]));
    }

    public static String usageLine() {
        return "switch-project <projectRoot> — bind the active project to a previously-indexed root";
    }
}
