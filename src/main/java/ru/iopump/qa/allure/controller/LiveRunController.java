package ru.iopump.qa.allure.controller;

import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.LiveVersionResponse;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.service.LiveRenderService;
import ru.iopump.qa.allure.service.LiveStatus;
import ru.iopump.qa.allure.service.PathUtil;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import static ru.iopump.qa.allure.helper.Util.join;

/**
 * The live surface of a run: the entry {@code /allure/runs/{id}/} and {@code version.json}. The content of a
 * version is served by the resource handler with {@code LiveArchiveResolver}.
 *
 * <p>Each method answers at once. A call never waits for a render, and a call writes nothing to the database. A
 * bad id, an unknown run, a run without live and a dead run give 404 and start nothing. The answer has no path
 * and no exception text.
 *
 * <p>The class does not use the completion service or the final generator (W09, AC 3).
 */
@Hidden
@RestController
@RequiredArgsConstructor
public class LiveRunController {

    private static final Pattern UUID_SEGMENT = Pattern.compile(PathUtil.UUID_PATTERN, Pattern.CASE_INSENSITIVE);
    private static final String PREFIX = "/allure/runs/";
    private static final String REFRESH_SECONDS = "3";
    /** The page before the first render. The only dynamic value is a number. */
    private static final String RENDERING_PAGE = """
        <!DOCTYPE html>
        <html lang="en">
        <head>
        <meta charset="utf-8">
        <meta http-equiv="refresh" content="3">
        <title>Allure report is rendering</title>
        </head>
        <body>
        <p>Rendering, %d results so far</p>
        </body>
        </html>
        """;

    private final LiveRenderService liveService;
    private final AllureProperties allureProperties;

    @GetMapping("/allure/runs/{id}/")
    public ResponseEntity<?> entry(@PathVariable("id") String id) {
        final LiveStatus live = liveService.signal(parse(id)).orElseThrow(LiveRunController::notFound);
        if (live.status() == RunStatus.ABORTED || live.status() == RunStatus.EXPIRED) {
            throw notFound();
        }
        if (live.status() == RunStatus.COMPLETED && live.reportUuid() != null) {
            return redirect("/" + join(allureProperties.reports().dir(), live.reportUuid()) + "/");
        }
        if (live.version() > 0) {
            return redirect(PREFIX + parse(id) + "/v" + live.version() + "/");
        }
        final String page = String.format(Locale.ROOT, RENDERING_PAGE, live.resultsNow());
        return ResponseEntity.ok()
            .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
            .cacheControl(CacheControl.noStore())
            .header("Refresh", REFRESH_SECONDS)
            .body(page);
    }

    @GetMapping("/allure/runs/{id}/version.json")
    public ResponseEntity<LiveVersionResponse> version(@PathVariable("id") String id) {
        final LiveStatus live = liveService.signal(parse(id)).orElseThrow(LiveRunController::notFound);
        if (live.status() == RunStatus.ABORTED || live.status() == RunStatus.EXPIRED) {
            throw notFound();
        }
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(LiveVersionResponse.from(live, allureProperties.reports().dir()));
    }

    private static ResponseEntity<Void> redirect(String path) {
        return ResponseEntity.status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, path)
            .cacheControl(CacheControl.noStore())
            .build();
    }

    private static UUID parse(String id) {
        if (!UUID_SEGMENT.matcher(id).matches()) {
            throw notFound();
        }
        return UUID.fromString(id.toLowerCase(Locale.ROOT));
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found");
    }
}
