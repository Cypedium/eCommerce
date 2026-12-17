package se.aurellgoods.inventory;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param reservationTtl how long a reservation holds stock before it expires (CLAUDE.md §6: 15 minutes)
 */
@ConfigurationProperties("inventory")
public record InventoryProperties(@DefaultValue("15m") Duration reservationTtl) {
}
