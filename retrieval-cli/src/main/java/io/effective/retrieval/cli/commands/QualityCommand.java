package io.effective.retrieval.cli.commands;

public record QualityCommand(String projectRoot, String baseRef, boolean json) {
    public QualityCommand {
        projectRoot = projectRoot == null || projectRoot.isBlank() ? "." : projectRoot.trim();
        baseRef = baseRef == null || baseRef.isBlank() ? "explicit-base-required" : baseRef.trim();
    }
}
