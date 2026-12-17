package se.aurellgoods.order.order;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads for shoppers (their own orders only, CLAUDE.md §7) and admins (every order). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OrderQueries {

    /** The contract has no paging yet; lists stop at the newest 200. */
    public static final int MAX_RESULTS = 200;
    /** Admin date filters are calendar days in the shop's time zone. */
    public static final ZoneId SHOP_ZONE = ZoneId.of("Europe/Stockholm");

    private final OrderRepository orders;

    public List<OrderView> customerOrders(String customerId) {
        return orders.findByCustomerIdOrderByCreatedAtDesc(customerId, PageRequest.of(0, MAX_RESULTS)).stream()
                .map(OrderView::of).toList();
    }

    /** Someone else's order looks exactly like a missing one. */
    public Optional<OrderView> customerOrder(String customerId, UUID orderId) {
        return orders.findByIdAndCustomerId(orderId, customerId).map(OrderView::of);
    }

    public Optional<OrderView> anyOrder(UUID orderId) {
        return orders.findById(orderId).map(OrderView::of);
    }

    /** {@code to} is inclusive: the whole day counts. */
    public List<OrderView> search(OrderStatus status, LocalDate from, LocalDate to) {
        Specification<Order> filter = Specification.allOf(
                OrderRepository.hasStatus(status),
                OrderRepository.createdFrom(from == null ? null : from.atStartOfDay(SHOP_ZONE).toInstant()),
                OrderRepository.createdBefore(to == null ? null : to.plusDays(1).atStartOfDay(SHOP_ZONE).toInstant()));
        return orders.findAll(filter, PageRequest.of(0, MAX_RESULTS, Sort.by(Sort.Direction.DESC, "createdAt")))
                .stream().map(OrderView::of).toList();
    }
}
