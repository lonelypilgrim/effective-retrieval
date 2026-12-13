# Historical compatibility binaries

These exact frozen binaries are used by the rolling-upgrade tests. Keep their
bytes unchanged; each JAR retains its original dependency licences and notices.

| Fixture | SHA-256 |
|---|---|
| pre-054-baseline.jar | a2e3e2d40091ff034ae2d5b0fbc3c7a3404b202348473e3253f8512d03a530ea |
| pre-055-baseline.jar | 5816f704d95715eae4b9198bda61bf3997c5d90317c08b1627cec5cd64ec8cc1 |

The tests pin these digests independently and exercise the historical readers
against snapshots written by the current implementation.
