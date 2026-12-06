package ru.iopump.qa.allure.api.youtrack;

import org.springframework.cloud.openfeign.FeignClient;

/**
 * YouTrack issues API. The URL is in application.yaml
 * ({@code spring.cloud.openfeign.client.config.youtrack-issues.url}, from {@code tms.api-base-url}), not in this
 * annotation: Spring AOT (native image) writes the annotation URL into the generated code at build time, but it
 * reads the client configuration at run time, so {@code TMS_API_BASE_URL} and {@code TMS_HOST} keep working.
 */
@FeignClient(name = "youtrack-issues")
public interface IssuesClient extends org.brewcode.api.youtrack.IssuesApi {
}
