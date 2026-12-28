package se.aurellgoods.fulfillment.pick;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One order's pick-and-pack job (FUL-1): claimed by one warehouse worker, then packed. */
@Entity
@Table(name = "pick_job")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PickJob {

    @Id
    private UUID id;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "order_number")
    private String orderNumber;

    @Enumerated(EnumType.STRING)
    private PickJobStatus status;

    @Column(name = "claimed_by")
    private String claimedBy;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "packed_at")
    private Instant packedAt;

    @Embedded
    private ShippingAddress shippingAddress;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @ElementCollection
    @CollectionTable(name = "pick_job_line", joinColumns = @JoinColumn(name = "pick_job_id"))
    @OrderColumn(name = "line_no")
    private List<PickJobLine> lines = new ArrayList<>();

    public static PickJob open(UUID orderId, String orderNumber, List<PickJobLine> lines, ShippingAddress address,
            Instant now) {
        PickJob job = new PickJob();
        job.id = UUID.randomUUID();
        job.orderId = orderId;
        job.orderNumber = orderNumber;
        job.status = PickJobStatus.OPEN;
        job.lines.addAll(lines);
        job.shippingAddress = address;
        job.createdAt = now;
        job.updatedAt = now;
        return job;
    }

    boolean isClaimedBy(String worker) {
        return worker.equals(claimedBy);
    }

    void claim(String worker, Instant now) {
        status = PickJobStatus.CLAIMED;
        claimedBy = worker;
        claimedAt = now;
        updatedAt = now;
    }

    void release(Instant now) {
        status = PickJobStatus.OPEN;
        claimedBy = null;
        claimedAt = null;
        updatedAt = now;
    }

    void pack(Instant now) {
        status = PickJobStatus.PACKED;
        packedAt = now;
        updatedAt = now;
    }
}
