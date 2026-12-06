package ru.iopump.qa.allure.security;

import org.springframework.test.context.TestPropertySource;

/** Run API security with {@code requireApiAuth} off: the run API still needs a token. */
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-sec-open;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunApiSecurityOpenApiTest extends RunApiSecurityTestBase {
}
