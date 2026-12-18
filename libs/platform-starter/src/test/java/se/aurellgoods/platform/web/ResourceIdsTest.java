package se.aurellgoods.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ResourceIdsTest {

    @Test
    void parsesUuids() {
        UUID id = UUID.randomUUID();

        assertThat(ResourceIds.uuid(id.toString(), "Order")).isEqualTo(id);
    }

    @Test
    void anythingElseIsNotFound() {
        for (String id : new String[] {"not-a-uuid", "", "123", UUID.randomUUID() + "x"}) {
            assertThatThrownBy(() -> ResourceIds.uuid(id, "Pick job"))
                    .isInstanceOfSatisfying(NotFoundException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(e.getBody().getDetail()).isEqualTo("Pick job not found.");
                    });
        }
    }
}
