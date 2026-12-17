package se.aurellgoods.fulfillment.web;

import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.fulfillment.pick.PickJobService;
import se.aurellgoods.fulfillment.pick.PickJobView;

/** The warehouse UI's API (libs/contracts/openapi/fulfillment-service.v1.yaml). The worker is the token's sub. */
@RestController
@RequiredArgsConstructor
public class PickJobController {

    private final PickJobService pickJobs;

    @GetMapping("/v1/pick-jobs")
    @PreAuthorize("hasAnyRole('warehouse', 'admin')")
    public List<PickJobView> queue() {
        return pickJobs.queue();
    }

    @PostMapping("/v1/pick-jobs/{jobId}/claim")
    @PreAuthorize("hasRole('warehouse')")
    public PickJobView claim(@AuthenticationPrincipal Jwt jwt, @PathVariable String jobId) {
        return pickJobs.claim(parse(jobId), jwt.getSubject());
    }

    @PostMapping("/v1/pick-jobs/{jobId}/packed")
    @PreAuthorize("hasRole('warehouse')")
    public PickJobView packed(@AuthenticationPrincipal Jwt jwt, @PathVariable String jobId) {
        return pickJobs.pack(parse(jobId), jwt.getSubject());
    }

    /** Not a UUID: cannot exist, so 404 like any other unknown job. */
    private static UUID parse(String jobId) {
        try {
            return UUID.fromString(jobId);
        } catch (IllegalArgumentException e) {
            throw new ErrorResponseException(HttpStatus.NOT_FOUND,
                    ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Pick job not found."), null);
        }
    }
}
