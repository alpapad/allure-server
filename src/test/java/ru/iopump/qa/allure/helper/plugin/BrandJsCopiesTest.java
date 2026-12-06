package ru.iopump.qa.allure.helper.plugin;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The brand icon of the report plugin must stay the same file as the icon of the server UI. The brand
 * service copies the plugin icon into an uploaded report, and the server UI uses {@code static/icon.svg}.
 */
class BrandJsCopiesTest {

    private static final String PLUGIN = "plugins/zz-brew-brand-plugin/static/";

    @Test
    void iconIsTheSameFileAsTheServerIcon() throws IOException {
        assertThat(read(PLUGIN + "favicon.svg")).isEqualTo(read("static/icon.svg"));
    }

    private static byte[] read(String resource) throws IOException {
        try (InputStream in = BrandJsCopiesTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return in.readAllBytes();
        }
    }
}
