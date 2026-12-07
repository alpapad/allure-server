package ru.iopump.qa.allure.config;

import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import io.github.classgraph.ScanResult;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import ru.iopump.qa.allure.helper.AllureReportGenerator;

/**
 * Native image hints that Spring AOT cannot find itself. Spring uses this class only at build time
 * (processAot). The hints that the GraalVM tracing agent recorded (JVM in AOT mode, H2 and PostgreSQL) are in
 * {@code META-INF/native-image/ru.iopump.qa/allure-server-agent}. Two kinds of agent entries are removed from
 * that file: ByteBuddy entries (Hibernate does not generate classes in a native image) and the
 * {@code META-INF/services/*} resources (GraalVM registers the service files itself; a copy makes
 * ServiceLoader find the Hibernate ByteBuddy BytecodeProvider, which is not in the image, and the start fails).
 *
 * <ul>
 *   <li>Reflection for all classes of the Allure report generator, its models and its plugins. The
 *       generator reads the results and writes the report data with Jackson 2, and each result format
 *       (Allure 1 XML, JUnit XML, TRX, XCTest, ...) uses other model classes. The tracing agent records only
 *       the formats that a test run uses, so the build registers all of them here.</li>
 *   <li>Reflection for the YouTrack DTOs of the Feign client (Jackson).</li>
 *   <li>The array types of the REST models ({@code ru.iopump.qa.allure.model}). Jackson 3 builds the array
 *       type of a record component's element class (for example {@code PushResponse.RejectedEntry[]}) when it
 *       reads the record for an answer, and the AOT hints have only the element class.</li>
 *   <li>The constructors of the Hibernate dialects of H2 and PostgreSQL.</li>
 *   <li>The resources that the generator and the application read from the class path by name.</li>
 * </ul>
 */
public class NativeImageHints implements RuntimeHintsRegistrar {

    /** Packages whose classes are read or written by reflection (Jackson 2, FreeMarker, JAXB annotations). */
    private static final String[] REFLECTION_PACKAGES = {
        "io.qameta.allure",
        "ru.yandex.qatools.allure",
        "org.allurefw",
        "xmlwise",
        "org.brewcode.api.youtrack.model",
    };

    /** The REST models of the application. */
    static final String MODEL_PACKAGE = "ru.iopump.qa.allure.model";

    /** The databases that the application documents: H2 (default) and PostgreSQL. */
    private static final String[] HIBERNATE_DIALECTS = {
        "org.hibernate.dialect.H2Dialect",
        "org.hibernate.dialect.PostgreSQLDialect",
    };

    private static final String[] RESOURCE_PATTERNS = {
        // Allure report generator: web app, version and FreeMarker templates.
        "app.js",
        "styles.css",
        "favicon.ico",
        "allure-version.txt",
        "tpl/*",
        // Bundled Allure report plugins (folders without jars) and the list of their files.
        AllureReportGenerator.PLUGIN_INDEX,
        "plugins/**",
        // Application resources read by name.
        "icons/*",
        "config/*",
        // Flyway SQL migrations.
        "db/migration/*",
    };

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        try (ScanResult scan = new ClassGraph()
            .acceptPackages(REFLECTION_PACKAGES)
            .enableClassInfo()
            .ignoreClassVisibility()
            .scan()) {
            for (ClassInfo classInfo : scan.getAllClasses()) {
                if (classInfo.getName().endsWith("package-info")) {
                    continue;
                }
                hints.reflection().registerType(TypeReference.of(classInfo.getName()),
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                    MemberCategory.INVOKE_DECLARED_METHODS,
                    MemberCategory.ACCESS_DECLARED_FIELDS);
            }
        }
        try (ScanResult scan = new ClassGraph()
            .acceptPackages(MODEL_PACKAGE)
            .enableClassInfo()
            .ignoreClassVisibility()
            .scan()) {
            for (ClassInfo classInfo : scan.getAllClasses()) {
                if (!classInfo.getName().endsWith("package-info")) {
                    hints.reflection().registerType(TypeReference.of(classInfo.getName() + "[]"));
                }
            }
        }
        // spring.jpa.database sets hibernate.dialect. Hibernate calls the no-argument constructor of the dialect
        // when it cannot read the database metadata at start (the tracing agent records only the other one).
        for (String dialect : HIBERNATE_DIALECTS) {
            hints.reflection().registerType(TypeReference.of(dialect), MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        }
        for (String pattern : RESOURCE_PATTERNS) {
            hints.resources().registerPattern(pattern);
        }
    }
}
