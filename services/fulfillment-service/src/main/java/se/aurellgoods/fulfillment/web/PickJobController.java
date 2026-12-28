package se.aurellgoods.fulfillment.web;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.fulfillment.pick.PickJobService;
import se.aurellgoods.fulfillment.pick.PickJobView;
import se.aurellgoods.platform.web.ResourceIds;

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
        return pickJobs.claim(ResourceIds.uuid(jobId, PickJobService.PICK_JOB), jwt.getSubject());
    }

    @PostMapping("/v1/pick-jobs/{jobId}/release")
    @PreAuthorize("hasAnyRole('warehouse', 'admin')")
    public PickJobView release(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @PathVariable String jobId) {
        return pickJobs.release(ResourceIds.uuid(jobId, PickJobService.PICK_JOB), jwt.getSubject(),
                request.isUserInRole("admin"));
    }

    @PostMapping("/v1/pick-jobs/{jobId}/packed")
    @PreAuthorize("hasRole('warehouse')")
    public PickJobView packed(@AuthenticationPrincipal Jwt jwt, @PathVariable String jobId) {
        return pickJobs.pack(ResourceIds.uuid(jobId, PickJobService.PICK_JOB), jwt.getSubject());
    }
}
