package com.demo.order.domain;

import java.time.Instant;

import com.demo.common.OrderStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** 订单。降级订单也落库（status=DEGRADED + reason），不静默丢弃。 */
@Entity
@Table(name = "orders", uniqueConstraints = {
        @UniqueConstraint(name = "uk_orders_order_no", columnNames = "order_no"),
        @UniqueConstraint(name = "uk_orders_idempotency_key", columnNames = "idempotency_key")
})
public class OrderEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_no", nullable = false, unique = true, length = 40)
    private String orderNo;

    @Column(nullable = false, length = 32)
    private String sku;

    @Column(nullable = false)
    private int quantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private OrderStatus status;

    @Column(length = 64)
    private String reason;

    @Column(length = 64)
    private String errorType;

    /** 上游扣减后剩余量；失败时为 -1（未知），不用 0 冒充已知。 */
    @Column(nullable = false)
    private int remaining;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    /** 客户端幂等键；未传则为 null。H2 / 多数数据库的 UNIQUE 允许多个 NULL。 */
    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    /** sku:quantity，用来发现「同一把键配了不同请求体」。 */
    @Column(length = 64)
    private String requestFingerprint;

    protected OrderEntity() {
        // for JPA
    }

    public OrderEntity(String orderNo, String sku, int quantity, OrderStatus status,
                       String reason, int remaining, Instant createdAt) {
        this(orderNo, sku, quantity, status, reason, null, remaining, createdAt, null, null);
    }

    public OrderEntity(String orderNo, String sku, int quantity, OrderStatus status,
                       String reason, String errorType, int remaining, Instant createdAt,
                       String idempotencyKey, String requestFingerprint) {
        this.orderNo = orderNo;
        this.sku = sku;
        this.quantity = quantity;
        this.status = status;
        this.reason = reason;
        this.errorType = errorType;
        this.remaining = remaining;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = requestFingerprint;
    }

    public void transition(OrderStatus status, String reason, String errorType, int remaining) {
        this.status = status;
        this.reason = reason;
        this.errorType = errorType;
        this.remaining = remaining;
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public String getSku() {
        return sku;
    }

    public int getQuantity() {
        return quantity;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public String getReason() {
        return reason;
    }

    public String getErrorType() {
        return errorType;
    }

    public int getRemaining() {
        return remaining;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }
}
