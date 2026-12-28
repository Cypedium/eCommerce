package se.aurellgoods.order.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

import se.aurellgoods.order.OrderProperties;
import se.aurellgoods.order.cart.CartStore;
import se.aurellgoods.order.catalog.CatalogClient;
import se.aurellgoods.order.order.OrderQueries;
import se.aurellgoods.order.order.OrderView;

class CheckoutServiceTest {

    private static final String CUSTOMER = "anna-sub";

    private final CartStore cart = mock(CartStore.class);
    private final InventoryClient inventory = mock(InventoryClient.class);
    private final OrderQueries queries = mock(OrderQueries.class);
    private final CheckoutService checkout = new CheckoutService(cart, mock(CatalogClient.class), inventory,
            mock(OrderWriter.class), queries, mock(OrderProperties.class));

    @Test
    void aRetryReturnsItsOrderEvenIfRedisIsDown() {
        OrderView order = new OrderView("order-1", "SO-1", CUSTOMER, null, null, null, null, List.of(), null, null, null,
                null, List.of());
        when(queries.customerOrder(any(), any())).thenReturn(Optional.of(order));
        when(cart.lines(CUSTOMER)).thenThrow(new QueryTimeoutException("Redis command timed out"));

        assertThat(checkout.checkout(CUSTOMER, null, UUID.randomUUID(), null)).isSameAs(order);

        verifyNoInteractions(inventory);
    }
}
