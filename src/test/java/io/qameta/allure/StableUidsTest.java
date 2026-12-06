package io.qameta.allure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.qameta.allure.core.Configuration;
import io.qameta.allure.golden.GoldenSupport;
import io.qameta.allure.output.DuplicatePolicy;
import io.qameta.allure.output.ZipReportOutput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/** Two generations of the same results give the same uids when the flag is on. */
class StableUidsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void sameResultsGiveSameUids(@TempDir Path dir) throws IOException {
        final Path results = results(dir);

        final Generated first = generate(true, results, dir.resolve("one.zip"));
        final Generated second = generate(true, results, dir.resolve("two.zip"));

        assertThat(first.testUids).hasSize(2).isEqualTo(second.testUids);
        assertThat(first.entries).isEqualTo(second.entries);
        assertThat(first.attachmentEntries).hasSize(1).isEqualTo(second.attachmentEntries);
        assertThat(first.testUids).allMatch(uid -> uid.matches("[0-9a-f]{16}"));
    }

    @Test
    void retryKeepsItsOwnUid(@TempDir Path dir) throws IOException {
        final Path results = dir.resolve("results");
        GoldenSupport.writeResult(results, "uuid-a", "same-history", "failed", "x", 1_700_000_000_000L, 1_700_000_000_010L);
        GoldenSupport.writeResult(results, "uuid-b", "same-history", "passed", null, 1_700_000_000_020L, 1_700_000_000_030L);

        final Generated generated = generate(true, results, dir.resolve("retry.zip"));

        assertThat(generated.testUids).hasSize(2);
    }

    @Test
    void flagOffGivesRandomUids(@TempDir Path dir) throws IOException {
        final Path results = results(dir);

        final Generated first = generate(false, results, dir.resolve("one.zip"));
        final Generated second = generate(false, results, dir.resolve("two.zip"));

        assertThat(first.testUids).isNotEqualTo(second.testUids);
    }

    @Test
    void resultWithoutUuidGetsARandomUid(@TempDir Path dir) throws IOException {
        final Path results = dir.resolve("results");
        Files.createDirectories(results);
        Files.writeString(results.resolve("no-uuid-result.json"),
            "{\"historyId\":\"h\",\"name\":\"n\",\"status\":\"passed\",\"start\":1,\"stop\":2}");

        final Generated generated = generate(true, results, dir.resolve("nouuid.zip"));

        assertThat(generated.testUids).hasSize(1).allMatch(uid -> !uid.isEmpty());
    }

    @Test
    void sameNameAttachmentWithSameContentInTwoDirectoriesIsWrittenOnce(@TempDir Path dir) throws IOException {
        final Path one = withAttachment(dir.resolve("one"), "1", "same");
        final Path two = withAttachment(dir.resolve("two"), "2", "same");

        final Path zip = dir.resolve("same.zip");
        generate(one, two, zip);

        final Set<String> attachments = attachmentEntries(zip);
        assertThat(attachments).hasSize(1);
        assertThat(attachmentSources(zip)).hasSize(1).containsExactlyInAnyOrderElementsOf(
            attachments.stream().map(e -> e.substring("data/attachments/".length())).toList());
    }

    @Test
    void sameNameAttachmentWithDifferentContentInTwoDirectoriesKeepsBothFiles(@TempDir Path dir) throws IOException {
        final Path one = withAttachment(dir.resolve("one"), "1", "first");
        final Path two = withAttachment(dir.resolve("two"), "2", "second!");

        final Path zip = dir.resolve("diff.zip");
        generate(one, two, zip);

        assertThat(attachmentEntries(zip)).hasSize(2);
        final Set<String> contents = new TreeSet<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (String source : attachmentSources(zip)) {
                try (InputStream in = file.getInputStream(file.getEntry("data/attachments/" + source))) {
                    contents.add(new String(in.readAllBytes()));
                }
            }
        }
        assertThat(attachmentSources(zip)).hasSize(2);
        assertThat(contents).containsExactly("first", "second!");
    }

    private static Path withAttachment(Path results, String id, String content) throws IOException {
        GoldenSupport.writeResult(results, "00000000-0000-0000-0000-00000000000" + id, "h-" + id, "passed", null,
            1_700_000_000_000L, 1_700_000_000_010L);
        final String resultFile = "00000000-0000-0000-0000-00000000000" + id + "-result.json";
        Files.writeString(results.resolve("shared-attachment.txt"), content);
        Files.writeString(results.resolve(resultFile),
            Files.readString(results.resolve(resultFile))
                .replaceFirst("\\}$", ",\"attachments\":[{\"name\":\"a\","
                    + "\"source\":\"shared-attachment.txt\",\"type\":\"text/plain\"}]}"));
        return results;
    }

    private static void generate(Path one, Path two, Path zip) throws IOException {
        final Configuration configuration = ConfigurationBuilder.bundled().withStableUids(true).build();
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            new ReportGenerator(configuration).generate(out, List.of(one, two));
            out.commit();
        }
    }

    private static Set<String> attachmentEntries(Path zip) throws IOException {
        final Set<String> names = new TreeSet<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : Collections.list(file.entries())) {
                if (entry.getName().startsWith("data/attachments/")) {
                    names.add(entry.getName());
                }
            }
        }
        return names;
    }

    /** The attachment sources that the test-case files of the zip name. */
    private static Set<String> attachmentSources(Path zip) throws IOException {
        final Set<String> sources = new TreeSet<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : Collections.list(file.entries())) {
                if (entry.getName().startsWith("data/test-cases/")) {
                    try (InputStream in = file.getInputStream(entry)) {
                        collect(MAPPER.readTree(in), sources);
                    }
                }
            }
        }
        return sources;
    }

    private static void collect(JsonNode node, Set<String> sources) {
        if (node.has("attachments") && node.get("attachments").isArray()) {
            node.get("attachments").forEach(a -> sources.add(a.get("source").asText()));
        }
        node.forEach(child -> collect(child, sources));
    }

    private static Path results(Path dir) throws IOException {
        final Path results = dir.resolve("results");
        GoldenSupport.writeResult(results, "00000000-0000-0000-0000-000000000001", "h-1", "passed", null,
            1_700_000_000_000L, 1_700_000_000_010L);
        GoldenSupport.writeResult(results, "00000000-0000-0000-0000-000000000002", "h-2", "failed", "boom",
            1_700_000_000_020L, 1_700_000_000_030L);
        Files.writeString(results.resolve("00000000-0000-0000-0000-0000000000a1-attachment.txt"), "hello");
        Files.writeString(results.resolve("00000000-0000-0000-0000-000000000001-result.json"),
            Files.readString(results.resolve("00000000-0000-0000-0000-000000000001-result.json"))
                .replaceFirst("\\}$", ",\"attachments\":[{\"name\":\"a\","
                    + "\"source\":\"00000000-0000-0000-0000-0000000000a1-attachment.txt\",\"type\":\"text/plain\"}]}"));
        return results;
    }

    private static Generated generate(boolean stable, Path results, Path zip) throws IOException {
        final Configuration configuration = ConfigurationBuilder.bundled().withStableUids(stable).build();
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            new ReportGenerator(configuration).generate(out, List.of(results));
            out.commit();
        }
        final Generated generated = new Generated();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : Collections.list(file.entries())) {
                final String name = entry.getName();
                if (name.startsWith("data/test-cases/")) {
                    generated.entries.add(name);
                    try (InputStream in = file.getInputStream(entry)) {
                        final JsonNode json = MAPPER.readTree(in);
                        generated.testUids.add(json.get("uid").asText());
                    }
                } else if (name.startsWith("data/attachments/")) {
                    generated.attachmentEntries.add(name);
                }
            }
        }
        return generated;
    }

    private static final class Generated {
        private final Set<String> entries = new TreeSet<>();
        private final Set<String> attachmentEntries = new TreeSet<>();
        private final Set<String> testUids = new TreeSet<>();
    }
}
