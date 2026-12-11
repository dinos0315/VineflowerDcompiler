# Vineflower Decompiler

Java 21 / JavaFX desktop application for browsing and decompiling `.class` and `.jar` files with Vineflower.

## Build and run

```bash
gradle run
```

Or build a distribution with:

```bash
gradle installDist
```

## Included hardening update

- Validates the input archive before starting.
- Limits archive entry count to 200,000.
- Limits each extracted nested JAR to 256 MiB.
- Limits nested-JAR extraction to 1 GiB per archive level.
- Copies nested archives with a bounded streaming buffer rather than an unbounded `Files.copy`.
- Normalizes output paths and rejects absolute / parent-traversal archive entry names.
- Uses `Locale.ROOT` for case-insensitive JAR extension checks.

These limits are conservative defaults. Increase them only if you intentionally work with larger trusted archives.

## Recommended next improvements

1. **Bounded extraction for every archive read path**: `Main` currently reads the selected archive and nested archive contents into byte arrays for preview/export. Apply streaming limits there too, and avoid `Files.readAllBytes` for large input archives.
2. **Cancellation**: expose a Cancel button for the background decompile task and check cancellation between nested archives.
3. **Progress reporting**: report current archive, entry count, and completion state through JavaFX `Task.updateProgress` / `updateMessage`.
4. **Output safety**: decompile into a fresh temporary output directory, then atomically move it into the chosen destination after success; ask before overwriting.
5. **Input validation**: verify archive signatures and report corrupt / unsupported archives distinctly.
6. **Tests**: add tests for `../` and absolute entry names, oversized nested JARs, excessive entry counts, corrupt ZIPs, duplicate paths, and cancellation.
7. **UI improvements**: add a destination chooser, recent-file list, file-type filters, source export, and configurable preview-size limits.

The hardening change in this update is limited to `ArchiveDecompiler`; the recommended items above are not yet implemented.


## Metadata dashboard update

The lower-left pane now displays:
- Selected JAR filename and file size
- Presence/absence of JAR signature artifacts under `META-INF`
- Number of `.class` entries in the selected outer JAR
- A rough ZIP-size estimate based on class uncompressed bytes and compressed resource sizes

**Important:** the signature indicator detects signature-related files; it does not cryptographically validate the signer, certificate chain, or current trust status. The class count currently covers the selected outer JAR, not classes inside nested JARs. The ZIP size is only a heuristic and can differ substantially from the final decompiled output.

ZIP export now stages the archive beside the destination and moves it into place after successful creation, reducing the chance of leaving a partial output file.
