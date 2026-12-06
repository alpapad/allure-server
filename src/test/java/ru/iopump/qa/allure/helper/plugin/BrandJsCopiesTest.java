package ru.iopump.qa.allure.helper.plugin;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The plugin copy of the brand files and the folder copy (used by BrandingService) must stay in step until W05
 * removes the folder copy. The plugin script differs only in the lines of the icon URL.
 */
class BrandJsCopiesTest {

    private static final String FOLDER = "brew-brand/";
    private static final String PLUGIN = "plugins/zz-brew-brand-plugin/static/";

    @Test
    void cssFilesAreEqualByteForByte() throws IOException {
        assertThat(read(PLUGIN + "brew-brand.css")).isEqualTo(read(FOLDER + "brew-brand.css"));
    }

    @Test
    void scriptsDifferOnlyInTheIconLines() throws IOException {
        final String folder = normalize(new String(read(FOLDER + "brew-brand.js"), StandardCharsets.UTF_8));
        final String plugin = normalize(new String(read(PLUGIN + "brew-brand.js"), StandardCharsets.UTF_8));

        assertThat(plugin).isEqualTo(folder);
    }

    @Test
    void iconIsTheSameFileAsTheServerIcon() throws IOException {
        assertThat(read(PLUGIN + "favicon.svg")).isEqualTo(read("static/icon.svg"));
    }

    /** Removes the comments, the lines of the icon URL and the function that sets the tab icon. */
    private static String normalize(String script) {
        final String withoutTabIcon = script
            .replaceAll("(?s)  function setTabIcon\\(\\) \\{.*?\\n  \\}\\n\\n", "")
            .replace("    setTabIcon();\n", "");
        return Arrays.stream(withoutTabIcon.split("\n"))
            .filter(line -> !line.strip().startsWith("//"))
            .filter(line -> !line.contains("favicon.svg") && !line.contains("iconUrl"))
            .collect(Collectors.joining("\n"));
    }

    private static byte[] read(String resource) throws IOException {
        try (InputStream in = BrandJsCopiesTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return in.readAllBytes();
        }
    }
}
