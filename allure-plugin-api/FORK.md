# Fork of the Allure plugin API

## Origin

- Project: Allure 2 (`allure-plugin-api`).
- Repository: https://github.com/allure-framework/allure2
- Tag: `2.39.0`
- Commit: `224d3dd5d6f6df30e8f9cbace62696d2c24d688f`

## Licence

Apache License 2.0. The file `LICENSE` is the file from the upstream repository. Each copied source file
keeps its licence header. A file that we change has the line "Modified by allure-server" under its header.

## Our changes

| Change | Detail |
| --- | --- |
| Build | Gradle Groovy DSL, the Java 25 toolchain of the root project and `io.freefair.lombok`. No `release 8`. No Checkstyle, Spotless, SpotBugs or PMD. No publishing. Library versions are in `gradle/dependencies.gradle`. |
| Tests | The upstream tests are not copied. |
| Source changes | None. All Java files are equal to upstream. |

See also `../allure-generator/FORK.md`.
