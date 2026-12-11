
package app.vineflower;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.jetbrains.java.decompiler.api.Decompiler;
import org.jetbrains.java.decompiler.main.decompiler.DirectoryResultSaver;

public final class ArchiveDecompiler {

    private static final int MAX_DEPTH = 12;
    private static final int MAX_ENTRIES = 200_000;

    private static final long MAX_NESTED_JAR_BYTES =
            256L * 1024 * 1024;

    private static final long MAX_TOTAL_NESTED_BYTES =
            1024L * 1024 * 1024;

    private static final int BUFFER_SIZE = 64 * 1024;

    private ArchiveDecompiler() {
    }

    public static void decompileRecursively(
            File archive,
            Path outputDirectory,
            Path temporaryDirectory
    ) throws Exception {

        ProcessingBudget budget = new ProcessingBudget();

        decompileRecursively(
                archive,
                outputDirectory,
                temporaryDirectory,
                0,
                budget
        );
    }

    private static void decompileRecursively(
            File archive,
            Path outputDirectory,
            Path temporaryDirectory,
            int depth,
            ProcessingBudget budget
    ) throws Exception {

        if (archive == null
                || !archive.isFile()
                || !Files.isReadable(archive.toPath())) {

            throw new IOException(
                    "Unable to read JAR file: " + archive
            );
        }

        if (depth > MAX_DEPTH) {
            throw new IOException(
                    "Nested JAR depth limit exceeded"
            );
        }

        Files.createDirectories(outputDirectory);
        Files.createDirectories(temporaryDirectory);

        Path normalizedOutput =
                outputDirectory.toAbsolutePath().normalize();

        // 현재 JAR 디컴파일
        new Decompiler.Builder()
                .inputs(archive)
                .output(
                        new DirectoryResultSaver(
                                normalizedOutput.toFile()
                        )
                )
                .build()
                .decompile();

        // 중첩 JAR 검색 및 처리
        try (ZipFile zip = new ZipFile(archive)) {

            Enumeration<? extends ZipEntry> entries =
                    zip.entries();

            while (entries.hasMoreElements()) {

                if (++budget.entryCount > MAX_ENTRIES) {
                    throw new IOException(
                            "JAR entry count limit exceeded"
                    );
                }

                ZipEntry entry = entries.nextElement();

                String entryName =
                        safeEntryName(entry.getName());

                if (entry.isDirectory()
                        || entryName.isEmpty()
                        || !entryName.toLowerCase(Locale.ROOT)
                        .endsWith(".jar")) {
                    continue;
                }

                Path nestedOutput =
                        normalizedOutput.resolve(
                                removeJarExtension(entryName)
                        ).normalize();

                if (!nestedOutput.startsWith(normalizedOutput)) {
                    throw new IOException(
                            "Invalid path inside JAR"
                    );
                }

                Path copiedJar =
                        normalizedOutput.resolve(entryName).normalize();

                if (copiedJar.startsWith(normalizedOutput)) {
                    Files.deleteIfExists(copiedJar);
                }

                Path extractedJar =
                        Files.createTempFile(
                                temporaryDirectory,
                                "nested-",
                                ".jar"
                        );

                try {

                    long remaining =
                            MAX_TOTAL_NESTED_BYTES
                                    - budget.totalNestedBytes;

                    long limit = Math.min(
                            MAX_NESTED_JAR_BYTES,
                            remaining
                    );

                    if (limit <= 0) {
                        throw new IOException(
                                "Total nested JAR size limit exceeded"
                        );
                    }

                    long copied;

                    try (InputStream input =
                                 zip.getInputStream(entry)) {

                        copied = copyLimited(
                                input,
                                extractedJar,
                                limit
                        );
                    }

                    budget.totalNestedBytes += copied;

                    decompileRecursively(
                            extractedJar.toFile(),
                            nestedOutput,
                            temporaryDirectory,
                            depth + 1,
                            budget
                    );

                } finally {
                    Files.deleteIfExists(extractedJar);
                }
            }
        }
    }

    private static long copyLimited(
            InputStream input,
            Path target,
            long limit
    ) throws IOException {

        long total = 0;

        try (InputStream in = input;
             OutputStream out =
                     Files.newOutputStream(target)) {

            byte[] buffer = new byte[BUFFER_SIZE];

            int read;

            while ((read = in.read(buffer)) != -1) {

                total += read;

                if (total > limit) {
                    throw new IOException(
                            "JAR extraction size limit exceeded"
                    );
                }

                out.write(buffer, 0, read);
            }
        }

        return total;
    }

    private static String safeEntryName(String name) {

        String value = name.replace('\\', '/');

        while (value.startsWith("/")) {
            value = value.substring(1);
        }

        if (value.indexOf('\0') >= 0) {
            return "";
        }

        Path normalized = Path.of(value).normalize();

        if (normalized.startsWith("..")
                || normalized.isAbsolute()) {
            return "";
        }

        String result =
                normalized.toString()
                        .replace(File.separatorChar, '/');

        return result.equals(".") ? "" : result;
    }

    private static String removeJarExtension(String name) {

        return name.substring(0, name.length() - 4);
    }

    private static final class ProcessingBudget {

        private int entryCount;

        private long totalNestedBytes;
    }
}
