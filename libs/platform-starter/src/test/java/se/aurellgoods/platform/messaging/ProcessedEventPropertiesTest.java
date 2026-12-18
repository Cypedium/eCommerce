package se.aurellgoods.platform.messaging;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class ProcessedEventPropertiesTest {

    @Test
    void rejectsSettingsThatWouldDeleteEverythingOrNeverRun() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ProcessedEventProperties(Duration.ZERO, Duration.ofHours(1), 100))
                .withMessageContaining("retention");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ProcessedEventProperties(Duration.ofDays(30), Duration.ofSeconds(-1), 100))
                .withMessageContaining("cleanup-interval");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ProcessedEventProperties(Duration.ofDays(30), Duration.ofHours(1), 0))
                .withMessageContaining("batch-size");
    }
}
