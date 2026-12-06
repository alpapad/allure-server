package ru.iopump.qa.allure.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.helper.Util;
import ru.iopump.qa.allure.model.PushResponse;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.model.RunResponse;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.service.RunCompletionService;
import ru.iopump.qa.allure.service.RunOpenResult;
import ru.iopump.qa.allure.service.RunService;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Run API: open or join a run, push result files into it, mark batches done, complete it, read it and abort it. Only an API token
 * (USER or ADMIN) is accepted, see {@code RunApiGuardFilter}. The controller has no business rule: it parses
 * the input, reads the request streams and builds the DTOs.
 */
@RestController
@RequestMapping("/api/run")
@Validated
@RequiredArgsConstructor
@Tag(name = "Run", description = "Runs: many clients push result files into one report build")
public class RunController {

    private static final String BATCH_HEADER = "X-Allure-Batch";

    private final RunService runService;
    private final RunCompletionService completionService;
    private final AllureProperties allureProperties;

    @Operation(summary = "Open a run, or join the run with the same path and externalId. 201 when new, 200 when joined")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RunResponse> open(@Valid @RequestBody RunOpenRequest request) {
        final RunOpenResult result = runService.openOrJoin(request, principalName(), Util.url(allureProperties));
        final RunResponse body = toResponse(result.run(), result.warnings());
        if (result.created()) {
            return ResponseEntity.created(URI.create("/api/run/" + result.run().getId())).body(body);
        }
        return ResponseEntity.ok(body);
    }

    @Operation(summary = "Get a run")
    @GetMapping("/{runId}")
    public RunResponse get(@PathVariable UUID runId) {
        return toResponse(runService.get(runId), List.of());
    }

    @Operation(summary = "List runs, newest first, at most 200")
    @GetMapping
    public List<RunResponse> list(@RequestParam(required = false) String path,
                                  @RequestParam(required = false) String externalId,
                                  @RequestParam(required = false) String status) {
        return runService.list(path, externalId, parseStatus(status)).stream()
            .map(run -> toResponse(run, List.of()))
            .toList();
    }

    @Operation(summary = "Push one file (raw body). 201 for a new name, 200 when the file replaces an older one")
    @PutMapping("/{runId}/files/{name}")
    public ResponseEntity<PushResponse> putFile(@PathVariable UUID runId, @PathVariable String name,
                                                @RequestHeader(value = BATCH_HEADER, required = false) String batch,
                                                HttpServletRequest request) throws IOException {
        final PushResponse response = runService.pushOne(runId, name, request.getContentLengthLong(),
            request.getInputStream(), batch);
        return response.replaced() > 0
            ? ResponseEntity.ok(response)
            : ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @Operation(summary = "Push files as multipart: parts 'file' and one zip part 'archive'")
    @PostMapping(value = "/{runId}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public PushResponse postFiles(@PathVariable UUID runId,
                                  @RequestPart(value = "file", required = false) List<MultipartFile> files,
                                  @RequestPart(value = "archive", required = false) MultipartFile archive,
                                  @RequestHeader(value = BATCH_HEADER, required = false) String batchHeader,
                                  @RequestParam(value = "batch", required = false) String batchParam) {
        return runService.pushMany(runId, files, archive, batchHeader != null ? batchHeader : batchParam);
    }

    @Operation(summary = "Abort a run and delete its files. A second call returns the run again")
    @PostMapping("/{runId}/abort")
    public RunResponse abort(@PathVariable UUID runId) {
        return toResponse(runService.abort(runId), List.of());
    }

    @Operation(summary = "A batch is done. When all expected batches are done, the final report starts")
    @PostMapping("/{runId}/batches/{batchId}/done")
    public RunResponse batchDone(@PathVariable UUID runId, @PathVariable String batchId) {
        return toResponse(runService.batchDone(runId, batchId), List.of());
    }

    @Operation(summary = "Ask for the final report. 202 while it is made, 200 when it is ready. "
        + "With waitSeconds the call waits for the result (at most allure.run.max-wait-seconds)")
    @PostMapping("/{runId}/complete")
    public ResponseEntity<RunResponse> complete(@PathVariable UUID runId,
                                                @RequestParam(value = "waitSeconds", defaultValue = "0") int waitSeconds) {
        if (waitSeconds < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "waitSeconds must not be negative");
        }
        RunEntity run = runService.complete(runId);
        if (waitSeconds > 0 && run.getStatus() == RunStatus.COMPLETING) {
            final RunStatus last = completionService.awaitCompletion(runId, waitSeconds);
            run = runService.get(runId);
            if (last == RunStatus.FAILED) {
                // The text is generic: the error of the run is in the status of the run, the details are in the log.
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "the final report failed");
            }
        }
        final RunResponse body = toResponse(run, List.of());
        return run.getStatus() == RunStatus.COMPLETING
            ? ResponseEntity.accepted().body(body)
            : ResponseEntity.ok(body);
    }

    private RunResponse toResponse(RunEntity run, List<String> warnings) {
        return RunResponse.from(run, warnings, allureProperties.reports().dir(), allureProperties.reports().path());
    }

    private static RunStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return RunStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "status must be one of " + List.of(RunStatus.values()));
        }
    }

    private static String principalName() {
        final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication == null ? "unknown" : authentication.getName();
    }
}
