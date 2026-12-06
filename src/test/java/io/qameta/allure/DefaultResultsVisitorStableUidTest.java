package io.qameta.allure;

import io.qameta.allure.core.Configuration;
import io.qameta.allure.entity.Attachment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultResultsVisitorStableUidTest {

    private static final String NAME = "x-attachment.txt";

    @Test
    void sameNameAndSameContentGiveOneUid(@TempDir Path dir) throws IOException {
        final Recording visitor = visitor();
        final Path one = file(dir, "a", NAME, "same");
        final Path two = file(dir, "b", NAME, "same");

        final Attachment first = visitor.visitAttachmentFile(one);
        final Attachment second = visitor.visitAttachmentFile(two);

        assertThat(second.getUid()).isEqualTo(first.getUid());
        assertThat(second.getSource()).isEqualTo(first.getSource());
        assertThat(visitor.errors).isEmpty();
    }

    @Test
    void sameNameAndDifferentContentGiveTwoUids(@TempDir Path dir) throws IOException {
        final Recording visitor = visitor();

        final Attachment first = visitor.visitAttachmentFile(file(dir, "a", NAME, "one"));
        final Attachment second = visitor.visitAttachmentFile(file(dir, "b", NAME, "two!"));

        assertThat(second.getUid()).isNotEqualTo(first.getUid()).matches("[0-9a-f]{16}");
        assertThat(second.getSource()).endsWith(".txt");
        assertThat(visitor.errors).hasSize(1);
    }

    @Test
    void parallelCallsWithSameContentGiveOneUid(@TempDir Path dir) throws IOException {
        final Recording visitor = visitor();
        final List<Path> files = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            files.add(file(dir, "d" + i, NAME, "same"));
        }

        final List<String> uids = files.parallelStream()
            .map(visitor::visitAttachmentFile)
            .map(Attachment::getUid)
            .collect(Collectors.toList());

        assertThat(uids).hasSize(20).containsOnly(uids.get(0));
        assertThat(visitor.errors).isEmpty();
        assertThat(Collections.max(uids)).matches("[0-9a-f]{16}");
    }

    @Test
    void sameFileTwiceGivesTheSameAttachment(@TempDir Path dir) throws IOException {
        final Recording visitor = visitor();
        final Path one = file(dir, "a", NAME, "same");

        assertThat(visitor.visitAttachmentFile(one)).isSameAs(visitor.visitAttachmentFile(one));
    }

    private static Recording visitor() {
        final Configuration configuration = ConfigurationBuilder.bundled().withStableUids(true).build();
        return new Recording(configuration);
    }

    private static Path file(Path dir, String sub, String name, String content) throws IOException {
        final Path folder = Files.createDirectories(dir.resolve(sub));
        return Files.writeString(folder.resolve(name), content);
    }

    private static final class Recording extends DefaultResultsVisitor {
        private final List<String> errors = Collections.synchronizedList(new ArrayList<>());

        Recording(Configuration configuration) {
            super(configuration);
        }

        @Override
        public void error(String message) {
            errors.add(message);
        }
    }
}
