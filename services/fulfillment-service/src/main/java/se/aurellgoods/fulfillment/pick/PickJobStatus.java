package se.aurellgoods.fulfillment.pick;

/** OPEN → CLAIMED (by one worker) → PACKED. */
public enum PickJobStatus {
    OPEN, CLAIMED, PACKED
}
