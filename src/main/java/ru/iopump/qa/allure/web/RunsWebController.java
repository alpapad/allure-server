package ru.iopump.qa.allure.web;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.service.RunService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Server-rendered page of the runs at {@code /app/runs}. The grid is a fragment that htmx loads again every 5
 * seconds. The Abort and Complete buttons post here with the session login and the CSRF token. They are not calls of
 * the run API, so the rule "only an API token" does not apply to them. The security chain lets only a signed-in user
 * who is not a guest do these posts.
 */
@Controller
@RequestMapping("/app/runs")
@RequiredArgsConstructor
@Slf4j
public class RunsWebController {

    private static final String VIEW_INDEX = "runs/index";
    private static final String VIEW_GRID = "runs/grid";
    private static final int MAX_ROWS = 200;

    private final RunService runService;
    private final AllureProperties allureProperties;

    @GetMapping
    public String index(Model model) {
        model.addAttribute("title", "Runs");
        model.addAttribute("activeNav", "runs");
        model.addAttribute("rows", loadRows());
        return VIEW_INDEX;
    }

    @GetMapping("/grid")
    public String grid(Model model) {
        model.addAttribute("rows", loadRows());
        return VIEW_GRID;
    }

    @PostMapping("/{id}/abort")
    public String abort(@PathVariable("id") UUID id, Model model) {
        try {
            runService.abort(id);
            model.addAttribute("flash", toastMap("success", "Run '" + id + "' aborted"));
            log.info("Run {} aborted via /app/runs", id);
        } catch (ResponseStatusException ex) {
            model.addAttribute("flash", toastMap("error", reason(ex, "Abort failed")));
        }
        model.addAttribute("rows", loadRows());
        return VIEW_GRID;
    }

    @PostMapping("/{id}/complete")
    public String complete(@PathVariable("id") UUID id, Model model) {
        try {
            runService.complete(id);
            model.addAttribute("flash", toastMap("success", "Run '" + id + "' is completing"));
            log.info("Run {} completion requested via /app/runs", id);
        } catch (ResponseStatusException ex) {
            model.addAttribute("flash", toastMap("error", reason(ex, "Complete failed")));
        }
        model.addAttribute("rows", loadRows());
        return VIEW_GRID;
    }

    ///// PRIVATE /////

    private List<RunRow> loadRows() {
        final String reportsDir = allureProperties.reports().dir();
        return runService.list(null, null, null).stream()
            .limit(MAX_ROWS)
            .map(run -> RunRow.from(run, reportsDir))
            .toList();
    }

    private static String reason(ResponseStatusException ex, String fallback) {
        if (ex.getReason() != null) {
            return ex.getReason();
        }
        final HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        return status == null ? fallback : status.getReasonPhrase();
    }

    private static Map<String, String> toastMap(String level, String message) {
        final Map<String, String> map = new LinkedHashMap<>();
        map.put("level", level);
        map.put("message", message == null ? "" : message);
        return map;
    }
}
