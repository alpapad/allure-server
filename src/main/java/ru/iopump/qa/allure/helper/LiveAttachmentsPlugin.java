package ru.iopump.qa.allure.helper;

import io.qameta.allure.Aggregator2;
import io.qameta.allure.ReportStorage;
import io.qameta.allure.core.Configuration;
import io.qameta.allure.core.LaunchResults;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Replaces the bundled attachments plugin in the live render (incremental mode). It copies no attachment bytes.
 * It writes one entry, {@value #ENTRY}: a JSON object that maps each attachment source to the name of the file in
 * the run storage. The server reads the map to serve {@code data/attachments/<source>} from the run segments.
 *
 * <p>Each source is written once. A source with no file in the results folder is not in the map. The keys are
 * sorted, so the same input gives the same bytes.
 *
 * <p>Thread safety: the class has no state.
 */
public class LiveAttachmentsPlugin implements Aggregator2 {

    /** The name of the zip entry with the map. */
    public static final String ENTRY = "data/live-attachments.json";

    @Override
    public void aggregate(final Configuration configuration,
                          final List<LaunchResults> launchesResults,
                          final ReportStorage storage) {
        final Map<String, String> sources = new TreeMap<>();
        for (LaunchResults launch : launchesResults) {
            for (Map.Entry<Path, io.qameta.allure.entity.Attachment> entry : launch.getAttachments().entrySet()) {
                final Path file = entry.getKey();
                final String source = entry.getValue().getSource();
                if (source == null || file.getFileName() == null || !Files.isRegularFile(file)) {
                    continue;
                }
                sources.putIfAbsent(source, file.getFileName().toString());
            }
        }
        storage.addDataJson(ENTRY, sources);
    }
}
