package ru.iopump.qa.allure.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.iopump.qa.allure.entity.UserEntity;
import ru.iopump.qa.allure.entity.UserRole;
import ru.iopump.qa.allure.repo.UserRepository;
import ru.iopump.qa.allure.service.ApiTokenService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/**
 * Helpers of the integration tests of the run API: a temp folder for the run files and users with API tokens.
 * The folder is made once for the JVM. The properties of the run folders are set for each context.
 */
public abstract class RunApiTestSupport {

    protected static final Path ROOT = createRoot();

    @Autowired
    protected UserRepository userRepository;
    @Autowired
    protected ApiTokenService apiTokenService;
    @Autowired
    protected PasswordEncoder passwordEncoder;

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("run-api-it");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void runFolders(DynamicPropertyRegistry registry) {
        registry.add("allure.run.dir", () -> ROOT.resolve("runs").toString());
        registry.add("allure.run.tmp-dir", () -> ROOT.resolve("tmp").toString());
        registry.add("allure.run.min-free-bytes", () -> "0");
        registry.add("allure.run.max-open-runs", () -> "100000");
    }

    /** Makes a user with the role and returns an API token of the user. */
    protected String tokenFor(UserRole role) {
        return tokenOf(newUser(role, "plain-password-1"));
    }

    protected String tokenOf(UserEntity user) {
        return apiTokenService.createToken(user, "run-it", null).plainToken();
    }

    protected UserEntity newUser(UserRole role, String password) {
        final String name = "run-it-" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(UserEntity.builder()
            .id(UUID.randomUUID())
            .username(name)
            .displayName(name)
            .role(role)
            .createdAt(Instant.now())
            .passwordHash(passwordEncoder.encode(password))
            .passwordTemporary(false)
            .blocked(false)
            .mainAdmin(false)
            .build());
    }
}
