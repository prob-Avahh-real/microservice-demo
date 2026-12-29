package com.demo.order.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.demo.common.OrderStatus;

import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<OrderEntity, Long> {

    Optional<OrderEntity> findByOrderNo(String orderNo);

    Optional<OrderEntity> findByIdempotencyKey(String idempotencyKey);

    List<OrderEntity> findAllByOrderByIdDesc();

    List<OrderEntity> findByStatusInAndUpdatedAtBefore(Collection<OrderStatus> statuses, Instant cutoff);
}
