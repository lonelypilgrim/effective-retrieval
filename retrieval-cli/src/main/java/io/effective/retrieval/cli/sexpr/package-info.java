/**
 * Feature 184 — CLI S-expression encoding. Tokenizer, recursive-descent parser, AST, validator and
 * compiler for the 176-frozen Layer-1 grammar {@code (op target :key value …)}. The stack lives in the
 * CLI module (Decision D1) because the compiler emits CLI command names + {@code --flag} strings that
 * core must not know about; {@code retrieval-cli} already provides JUnit 5 + AssertJ (inherited from the
 * reactor parent) and jackson-databind (compile scope) — no new dependency is required.
 */
package io.effective.retrieval.cli.sexpr;
