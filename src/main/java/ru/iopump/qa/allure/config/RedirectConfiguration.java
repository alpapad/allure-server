package ru.iopump.qa.allure.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.UrlHandlerFilter;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.service.ReportStore;
import ru.iopump.qa.allure.service.ZipEntryResource;

import static ru.iopump.qa.allure.helper.Util.join;

@Configuration
@Slf4j
public class RedirectConfiguration implements WebMvcConfigurer {

    private final String swaggerPath;
    private final AllureProperties cfg;
    private final ObjectProvider<ReportStore> store;

    public RedirectConfiguration(@Value("${springdoc.swagger-ui.path}") String swaggerPath,
                                 AllureProperties cfg,
                                 ObjectProvider<ReportStore> store) {
        this.swaggerPath = swaggerPath;
        this.cfg = cfg;
        this.store = store;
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
        // A report URL without the trailing slash: the report page loads its files by relative paths.
        registry.addRedirectViewController(join("/", cfg.reports().dir(), "{uuid:[0-9a-fA-F-]+}"),
            "/" + join(cfg.reports().dir(), "{uuid}") + "/").setKeepQueryParams(true);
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

    /**
     * Serves {@code /<reports dir>/<uuid>/**} from the zip file of the report. There is no resource location:
     * the resolver reads the zip file through the report store. The store is taken lazily, because web slice tests
     * have no store bean.
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry
            .addResourceHandler(join("/", cfg.reports().dir(), "**"))
            .setEtagGenerator(r -> r instanceof ZipEntryResource z ? z.etag() : null)
            .resourceChain(false)
            .addResolver(new ReportArchiveResolver(store));
    }
}
