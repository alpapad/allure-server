package ru.iopump.qa.allure.config;

import jakarta.annotation.Nonnull;
import jakarta.servlet.http.HttpServletRequest;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.web.filter.UrlHandlerFilter;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;
import ru.iopump.qa.allure.properties.AllureProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static ru.iopump.qa.allure.helper.Util.join;

@Configuration
@Slf4j
public class RedirectConfiguration implements WebMvcConfigurer {

    private final String swaggerPath;
    private final AllureProperties cfg;

    public RedirectConfiguration(@Value("${springdoc.swagger-ui.path}") String swaggerPath,
                                 AllureProperties cfg) {
        this.swaggerPath = swaggerPath;
        this.cfg = cfg;
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("swagger", swaggerPath);
        registry.addRedirectViewController("api", swaggerPath);
        registry.addRedirectViewController("/", "/app/reports");
        // Legacy Vaadin /ui/* bookmarks -> current /app/* surface.
        registry.addRedirectViewController("/ui", "/app/reports");
        registry.addRedirectViewController("/ui/", "/app/reports");
        registry.addRedirectViewController("/ui/results", "/app/results");
        registry.addRedirectViewController("/ui/about", "/app/about");
        registry.addRedirectViewController("/ui/swagger", swaggerPath);
    }

    /**
     * Keeps the old trailing slash match ({@code /api/report/} is handled as {@code /api/report}).
     * Spring Framework 7 removed {@code PathMatchConfigurer#setUseTrailingSlashMatch}; its replacement is
     * {@link UrlHandlerFilter}. The filter wraps the request (no redirect) and runs before the Spring
     * Security filter chain, so the security matchers see the same path as the controllers.
     * It covers only the controller and redirect prefixes: report content under {@code /allure/reports/}
     * keeps its trailing slash, because the report index.html loads its plugins by relative paths.
     */
    @Bean
    public FilterRegistrationBean<UrlHandlerFilter> trailingSlashFilter() {
        final UrlHandlerFilter filter = UrlHandlerFilter
            .trailingSlashHandler("/api/**", "/app/**", "/ui/**", "/swagger/")
            .wrapRequest()
            .build();
        final FilterRegistrationBean<UrlHandlerFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry
            .addResourceHandler(join("/", cfg.reports().dir(), "**"))
            .addResourceLocations("file:" + cfg.reports().dir())
            .resourceChain(true)
            .addResolver(new PathResourceResolver() {

                @Override
                public Resource resolveResource(HttpServletRequest request,
                                                @Nonnull String requestPath,
                                                @Nonnull List<? extends Resource> locations,
                                                @Nonnull ResourceResolverChain chain) {
                    return super.resolveResource(request, requestPath, locations, chain);
                }

                @Override
                protected Resource getResource(@Nonnull String resourcePath,
                                               @Nonnull Resource location) throws IOException {
                    var res = super.getResource(resourcePath, location);
                    if (res == null) {
                        return getIndexHtml(resourcePath, location);
                    }
                    return res;

                }
            });
    }

    @SneakyThrows
    private Resource getIndexHtml(@Nonnull String resourcePath,
                                  @Nonnull Resource location) {
        final Path thisResource = location.getFile().toPath().resolve(resourcePath);
        if (Files.exists(thisResource) && Files.isDirectory(thisResource)) {
            return Files.walk(thisResource, 1)
                .skip(1)
                .filter(i -> "index.html".equals(i.getFileName().toString()))
                .map(i -> new FileSystemResource(i.toFile()))
                .findFirst()
                .orElse(null);
        }
        return null;
    }
}
