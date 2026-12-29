package com.demo.inventory.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 扣减台账。{@code deductionId} 唯一，用来让重试变成重放，并给补偿提供对账依据。
 */
@Entity
@Table(name = "inventory_deduction", uniqueConstraints = @UniqueConstraint(columnNames = "deduction_id"))
public class DeductionRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "deduction_id", nullable = false, unique = true, length = 64)
    private String deductionId;

    @Column(nullable = false, length = 32)
    private String sku;

    @Column(nullable = false)
    private int quantity;

    @Column(nullable = false)
    private int remaining;

    @Column(nullable = false)
    private boolean success;

    @Column(nullable = false, length = 64)
    private String reason;

    @Column(nullable = false)
    private boolean restored;

    @Column(nullable = false)
    private Instant createdAt;

    protected DeductionRecord() {
        // for JPA
    }

    public DeductionRecord(String deductionId, String sku, int quantity, int remaining,
                           boolean success, String reason, Instant createdAt) {
        this.deductionId = deductionId;
        this.sku = sku;
        this.quantity = quantity;
        this.remaining = remaining;
        this.success = success;
        this.reason = reason;
        this.restored = false;
        this.createdAt = createdAt;
    }

    public String getDeductionId() {
        return deductionId;
    }

    public String getSku() {
        return sku;
    }

    public int getQuantity() {
        return quantity;
    }

    public int getRemaining() {
        return remaining;
    }

    public boolean isSuccess() {
        return success;
    }

    public String getReason() {
        return reason;
    }

    public boolean isRestored() {
        return restored;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void markRestored(int remainingAfterRestore) {
        this.restored = true;
        this.remaining = remainingAfterRestore;
    }
}
