package ru.iopump.qa.allure.config;

import jakarta.servlet.MultipartConfigElement;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.iopump.qa.allure.properties.RunProperties;

/**
 * Multipart settings. The temporary files of a multipart upload go to {@code allure.run.tmp-dir}. A relative
 * location would be resolved against the temp folder of the servlet container, so the location is made absolute
 * here, at start. All other multipart settings stay as {@code spring.servlet.multipart.*} says.
 */
@Configuration
public class RunMultipartConfiguration {

    @Bean
    public MultipartConfigElement multipartConfigElement(MultipartProperties multipartProperties,
                                                         RunProperties runProperties) {
        multipartProperties.setLocation(runProperties.getTmpDir().toAbsolutePath().normalize().toString());
        return multipartProperties.createMultipartConfig();
    }
}
