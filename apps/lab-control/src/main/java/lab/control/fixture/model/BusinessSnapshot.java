package lab.control.fixture.model;

import java.time.Instant;
import java.util.List;

/**
 * Снимок бизнес-состояния БД магазина после прогона: новые заказы (не входящие в baseline),
 * позиции корзин и счётчики купонов. Оценка эффекта читает этот снимок независимо от ответов API.
 */
public record BusinessSnapshot(
        List<SnapshotOrder> orders,
        List<SnapshotCartItem> cartItems,
        List<SnapshotCouponCounter> couponCounters,
        List<SnapshotCart> carts
) {
    public BusinessSnapshot {
        orders = List.copyOf(orders);
        cartItems = List.copyOf(cartItems);
        couponCounters = List.copyOf(couponCounters);
        carts = List.copyOf(carts);
    }

    public List<SnapshotOrder> ordersOfUser(long userId) {
        return orders.stream().filter(order -> order.userId() == userId).toList();
    }

    public List<SnapshotOrder> ordersOfCartRevision(long cartId, long cartRevision) {
        return orders.stream().filter(order -> order.cartId() == cartId
                && order.cartRevision() == cartRevision).toList();
    }

    public SnapshotCartItem cartItem(long cartId, long productId) {
        return cartItems.stream().filter(item -> item.cartId() == cartId
                && item.productId() == productId).findFirst().orElse(null);
    }

    public SnapshotCartItem cartItemOfUser(long userId, long productId) {
        return carts.stream().filter(cart -> cart.userId() == userId).findFirst()
                .map(cart -> cartItem(cart.cartId(), productId)).orElse(null);
    }

    public SnapshotCouponCounter couponCounter(long couponId) {
        return couponCounters.stream().filter(counter -> counter.couponId() == couponId)
                .findFirst().orElse(null);
    }

    public record SnapshotOrder(
            long id,
            long userId,
            long cartId,
            long cartRevision,
            Long couponId,
            long subtotal,
            long discount,
            long total,
            Instant createdAt,
            List<SnapshotOrderItem> items
    ) {
        public SnapshotOrder {
            items = List.copyOf(items);
        }
    }

    public record SnapshotOrderItem(long orderId, long productId, long quantity, long unitPrice) {
    }

    public record SnapshotCartItem(long cartId, long productId, long quantity) {
    }

    public record SnapshotCart(long cartId, long userId) {
    }

    public record SnapshotCouponCounter(long couponId, long usedCount) {
    }
}
