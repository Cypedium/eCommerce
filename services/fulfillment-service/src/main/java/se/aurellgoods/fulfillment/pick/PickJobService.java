package se.aurellgoods.fulfillment.pick;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

import se.aurellgoods.platform.web.NotFoundException;

/**
 * The warehouse's pick queue (FUL-1). A job is claimed by one worker at a time; packing it publishes
 * fulfillment.packed in the same transaction (outbox).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PickJobService {

    static final int QUEUE_LIMIT = 200;
    public static final String PICK_JOB = "Pick job";

    private final PickJobRepository jobs;
    private final FulfillmentEvents events;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<PickJobView> queue() {
        return jobs.findByStatusInOrderByCreatedAtAsc(List.of(PickJobStatus.OPEN, PickJobStatus.CLAIMED),
                Limit.of(QUEUE_LIMIT)).stream().map(PickJobView::of).toList();
    }

    /** Claiming a job the worker already holds returns it unchanged. */
    @Transactional
    public PickJobView claim(UUID jobId, String worker) {
        PickJob job = jobs.lockById(jobId).orElseThrow(PickJobService::notFound);
        switch (job.getStatus()) {
            case PACKED -> throw conflict("This job is already packed.");
            case CLAIMED -> {
                if (!job.isClaimedBy(worker)) {
                    throw conflict("Another worker has claimed this job.");
                }
            }
            case OPEN -> job.claim(worker, clock.instant());
        }
        return PickJobView.of(job);
    }

    /** Puts a claimed job back in the queue: the worker's own, or anyone's for an admin. An open job is returned unchanged. */
    @Transactional
    public PickJobView release(UUID jobId, String user, boolean admin) {
        PickJob job = jobs.lockById(jobId).orElseThrow(PickJobService::notFound);
        switch (job.getStatus()) {
            case PACKED -> throw conflict("This job is already packed.");
            case CLAIMED -> {
                if (!admin && !job.isClaimedBy(user)) {
                    throw conflict("Another worker has claimed this job.");
                }
                job.release(clock.instant());
                log.info("Pick job {} for order {} released", job.getId(), job.getOrderId());
            }
            case OPEN -> { }
        }
        return PickJobView.of(job);
    }

    /** Packing a packed job returns it unchanged and publishes nothing. */
    @Transactional
    public PickJobView pack(UUID jobId, String worker) {
        PickJob job = jobs.lockById(jobId).orElseThrow(PickJobService::notFound);
        if (job.getStatus() == PickJobStatus.PACKED) {
            return PickJobView.of(job);
        }
        if (job.getStatus() != PickJobStatus.CLAIMED || !job.isClaimedBy(worker)) {
            throw conflict("Claim the job before marking it packed.");
        }
        job.pack(clock.instant());
        events.packed(job);
        log.info("Pick job {} for order {} packed", job.getId(), job.getOrderId());
        return PickJobView.of(job);
    }

    /** False if the order already has a job. A concurrent duplicate fails on the unique order ID instead. */
    @Transactional
    public boolean open(UUID orderId, String orderNumber, List<PickJobLine> lines, ShippingAddress address) {
        if (jobs.existsByOrderId(orderId)) {
            return false;
        }
        PickJob job = jobs.saveAndFlush(PickJob.open(orderId, orderNumber, lines, address, clock.instant()));
        log.info("Pick job {} opened for order {}", job.getId(), orderId);
        return true;
    }

    private static NotFoundException notFound() {
        return new NotFoundException(PICK_JOB);
    }

    private static ErrorResponseException conflict(String detail) {
        return new ErrorResponseException(HttpStatus.CONFLICT,
                ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail), null);
    }
}
