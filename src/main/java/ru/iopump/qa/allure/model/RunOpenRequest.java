package ru.iopump.qa.allure.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Body of {@code POST /api/run}: opens a run, or joins the run with the same path and external id.
 * Unknown fields are ignored (an old client can still send {@code idleTimeoutMinutes}).
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class RunOpenRequest {

    /** Report path, as in a report request. At most 32 segments. */
    @NotEmpty(message = "path must not be empty")
    @Size(max = 32, message = "path must contain at most 32 segments")
    private List<@NotBlank(message = "path segments must not be blank") String> path;

    /** Id of the CI build. The pair path and external id identifies the run. */
    @NotBlank(message = "externalId must not be blank")
    @Size(max = 128, message = "externalId must have at most 128 characters")
    private String externalId;

    /** Id of the batch (the client, or the shard) that opens or joins. Optional. */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,64}", message = "batch must match [A-Za-z0-9_-]{1,64}")
    private String batch;

    /** Number of batches that the build will send. The first value wins. */
    @Min(value = 0, message = "expectedBatches must not be negative")
    private Integer expectedBatches;

    /** Enables live pages. Used only when the run is created. */
    private Boolean live;

    @Valid
    private ExecutorInfo executorInfo;

    /** Information about the CI build. The first value wins. */
    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ExecutorInfo {
        @Size(max = 1024)
        private String name;
        @Size(max = 1024)
        private String type;
        @Size(max = 1024)
        private String buildName;
        @Size(max = 1024)
        private String buildUrl;
        @Size(max = 1024)
        private String reportName;
    }
}
