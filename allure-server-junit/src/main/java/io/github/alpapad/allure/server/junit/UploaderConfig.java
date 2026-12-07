package io.github.alpapad.allure.server.junit;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

/**
 * Settings of the {@link Uploader}. {@link #fromEnvironment()} reads a system property first, then the
 * environment variable with the same name in upper case, where each dot is an underscore
 * (for example {@code ALLURE_SERVER_TOKEN}). This class does not import any Allure class.
 */
public final class UploaderConfig {

    static final long DEFAULT_BATCH_MILLIS = 2000;
    static final long DEFAULT_BATCH_BYTES = 5L * 1024 * 1024;
    static final long DEFAULT_BIG_FILE_BYTES = 5L * 1024 * 1024;
    static final int DEFAULT_FLUSH_TIMEOUT_SECONDS = 60;

    final String url;
    final String token;
    final String runId;
    final String batch;
    final String path;
    final String externalId;
    final String expectedBatches;
    final boolean live;
    final Path resultsDir;
    final long batchMillis;
    final long batchBytes;
    final long bigFileBytes;
    final int flushTimeoutSeconds;
    private final boolean enabledFlag;

    private UploaderConfig(final Builder b) {
        this.url = b.url == null ? null : b.url.replaceAll("/+$", "");
        this.token = b.token;
        this.runId = blankToNull(b.runId);
        this.batch = blankToNull(b.batch);
        this.path = blankToNull(b.path);
        this.externalId = blankToNull(b.externalId);
        this.expectedBatches = blankToNull(b.expectedBatches);
        this.live = b.live;
        this.resultsDir = b.resultsDir;
        this.batchMillis = b.batchMillis;
        this.batchBytes = b.batchBytes;
        this.bigFileBytes = b.bigFileBytes;
        this.flushTimeoutSeconds = b.flushTimeoutSeconds;
        this.enabledFlag = b.enabled;
    }

    /** Starts a builder. All values have the defaults of {@link #fromEnvironment()}. */
    public static Builder builder() {
        return new Builder();
    }

    /** Reads the settings from system properties and environment variables. */
    public static UploaderConfig fromEnvironment() {
        return builder()
            .url(read("allure.server.url"))
            .token(read("allure.server.token"))
            .runId(read("allure.server.runId"))
            .batch(read("allure.server.batch"))
            .path(read("allure.server.path"))
            .externalId(read("allure.server.externalId"))
            .expectedBatches(read("allure.server.expectedBatches"))
            .live(!"false".equalsIgnoreCase(read("allure.server.live")))
            .enabled(!"false".equalsIgnoreCase(read("allure.server.enabled")))
            .batchMillis(readLong("allure.server.batchMillis", DEFAULT_BATCH_MILLIS))
            .batchBytes(readLong("allure.server.batchBytes", DEFAULT_BATCH_BYTES))
            .bigFileBytes(readLong("allure.server.bigFileBytes", DEFAULT_BIG_FILE_BYTES))
            .flushTimeoutSeconds((int) readLong("allure.server.flushTimeoutSeconds", DEFAULT_FLUSH_TIMEOUT_SECONDS))
            .resultsDir(resultsDirectory())
            .build();
    }

    /** True when the open request asks for a live report. */
    public boolean live() {
        return live;
    }

    /** False when the URL or the token is missing, or when {@code allure.server.enabled} is false. */
    public boolean enabled() {
        return enabledFlag && url != null && !url.isBlank() && token != null && !token.isBlank();
    }

    private static String read(final String key) {
        final String property = System.getProperty(key);
        if (property != null && !property.isBlank()) {
            return property.trim();
        }
        final String env = System.getenv(key.toUpperCase(Locale.ROOT).replace('.', '_'));
        return env == null || env.isBlank() ? null : env.trim();
    }

    private static long readLong(final String key, final long fallback) {
        final String value = read(key);
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Path resultsDirectory() {
        String dir = System.getProperty("allure.results.directory");
        if (dir == null || dir.isBlank()) {
            dir = fromAllureProperties();
        }
        return Path.of(dir == null || dir.isBlank() ? "allure-results" : dir.trim()).toAbsolutePath();
    }

    private static String fromAllureProperties() {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            if (loader == null) {
                loader = UploaderConfig.class.getClassLoader();
            }
            try (InputStream in = loader.getResourceAsStream("allure.properties")) {
                if (in == null) {
                    return null;
                }
                final Properties properties = new Properties();
                properties.load(in);
                return properties.getProperty("allure.results.directory");
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String blankToNull(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Builder of {@link UploaderConfig}. */
    public static final class Builder {
        private String url;
        private String token;
        private String runId;
        private String batch;
        private String path;
        private String externalId;
        private String expectedBatches;
        private boolean live = true;
        private Path resultsDir = Path.of("allure-results").toAbsolutePath();
        private long batchMillis = DEFAULT_BATCH_MILLIS;
        private long batchBytes = DEFAULT_BATCH_BYTES;
        private long bigFileBytes = DEFAULT_BIG_FILE_BYTES;
        private int flushTimeoutSeconds = DEFAULT_FLUSH_TIMEOUT_SECONDS;
        private boolean enabled = true;

        public Builder url(final String value) {
            this.url = value;
            return this;
        }

        public Builder token(final String value) {
            this.token = value;
            return this;
        }

        public Builder runId(final String value) {
            this.runId = value;
            return this;
        }

        public Builder batch(final String value) {
            this.batch = value;
            return this;
        }

        /** Report path. Segments are separated by a slash or a comma. */
        public Builder path(final String value) {
            this.path = value;
            return this;
        }

        public Builder externalId(final String value) {
            this.externalId = value;
            return this;
        }

        public Builder expectedBatches(final String value) {
            this.expectedBatches = value;
            return this;
        }

        /** True (the default): the run is opened with a live report. The server reads it only at run creation. */
        public Builder live(final boolean value) {
            this.live = value;
            return this;
        }

        public Builder resultsDir(final Path value) {
            this.resultsDir = value;
            return this;
        }

        public Builder batchMillis(final long value) {
            this.batchMillis = value;
            return this;
        }

        public Builder batchBytes(final long value) {
            this.batchBytes = value;
            return this;
        }

        public Builder bigFileBytes(final long value) {
            this.bigFileBytes = value;
            return this;
        }

        public Builder flushTimeoutSeconds(final int value) {
            this.flushTimeoutSeconds = value;
            return this;
        }

        public Builder enabled(final boolean value) {
            this.enabled = value;
            return this;
        }

        public UploaderConfig build() {
            return new UploaderConfig(this);
        }
    }
}
