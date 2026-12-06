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
| Source changes | `RandomUidContext` has the new methods `uid(String key)` (returns a random uid, the key is ignored) and `isStable()` (false). It has the line "Modified by allure-server". |
| Stable uids | New class `StableUidContext` extends `RandomUidContext`. The uid is the first 8 bytes of the SHA-256 hash of the key, as 16 lower-case hex characters. A null key gives a random uid. See `../allure-generator/FORK.md`. |

See also `../allure-generator/FORK.md`.
