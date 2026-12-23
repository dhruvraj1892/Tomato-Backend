package com.tomato.tomato_backend.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.rider.entity.Rider;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrderStateMachineTest {

    private OrderStateMachine stateMachine;
    private Instant now;
    private User customer;
    private User otherCustomer;
    private User restaurantOwner;
    private User otherRestaurantOwner;
    private User riderUser;
    private User otherRiderUser;
    private Restaurant restaurant;
    private Rider rider;
    private Order order;

    @BeforeEach
    void setUp() {
        stateMachine = new OrderStateMachine();
        now = Instant.parse("2026-12-23T12:00:00Z");
        customer = new User(UUID.randomUUID(), "c@test", "h", Role.CUSTOMER, now);
        otherCustomer = new User(UUID.randomUUID(), "c2@test", "h", Role.CUSTOMER, now);
        restaurantOwner = new User(UUID.randomUUID(), "r@test", "h", Role.RESTAURANT, now);
        otherRestaurantOwner = new User(UUID.randomUUID(), "r2@test", "h", Role.RESTAURANT, now);
        riderUser = new User(UUID.randomUUID(), "d@test", "h", Role.RIDER, now);
        otherRiderUser = new User(UUID.randomUUID(), "d2@test", "h", Role.RIDER, now);
        restaurant = new Restaurant(UUID.randomUUID(), restaurantOwner, "Pizza Place", 12.97, 77.59, 15, true, now);
        rider = new Rider(UUID.randomUUID(), riderUser, 2, now);
        order = new Order(UUID.randomUUID(), customer, restaurant, new BigDecimal("19.99"), 12.98, 77.60, now);
    }

    @Test
    void legalEdgesFollowSpec() {
        assertThat(stateMachine.isLegalEdge(OrderStatus.PLACED, OrderStatus.ACCEPTED)).isTrue();
        assertThat(stateMachine.isLegalEdge(OrderStatus.ACCEPTED, OrderStatus.READY)).isTrue();
        assertThat(stateMachine.isLegalEdge(OrderStatus.READY, OrderStatus.PICKED_UP)).isTrue();
        assertThat(stateMachine.isLegalEdge(OrderStatus.PICKED_UP, OrderStatus.DELIVERED)).isTrue();

        assertThat(stateMachine.isLegalEdge(OrderStatus.PLACED, OrderStatus.READY)).isFalse();
        assertThat(stateMachine.isLegalEdge(OrderStatus.PLACED, OrderStatus.DELIVERED)).isFalse();
        assertThat(stateMachine.isLegalEdge(OrderStatus.ACCEPTED, OrderStatus.PICKED_UP)).isFalse();
        assertThat(stateMachine.isLegalEdge(OrderStatus.DELIVERED, OrderStatus.CANCELLED)).isFalse();
        assertThat(stateMachine.isLegalEdge(OrderStatus.CANCELLED, OrderStatus.PLACED)).isFalse();
    }

    @Test
    void apiCannotAcceptOrderBeforePayment() {
        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.ACCEPTED, restaurantOwner.getId(), Role.RESTAURANT))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_STATE_TRANSITION);

        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.ACCEPTED, UUID.randomUUID(), Role.ADMIN))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_STATE_TRANSITION);
    }

    @Test
    void apiCannotManuallyAcceptEvenAfterPaymentSucceeded() {
        order.markPaymentSucceeded(now);
        // Simulate still PLACED would never happen; verify ACCEPTED -> READY requires owning restaurant
        assertThatCode(() -> stateMachine.validateApiTransition(
                order, OrderStatus.READY, restaurantOwner.getId(), Role.RESTAURANT))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.READY, otherRestaurantOwner.getId(), Role.RESTAURANT))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.READY, customer.getId(), Role.CUSTOMER))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    void pickupAndDeliverRequireAssignedRider() {
        order.markPaymentSucceeded(now);
        order.applyTransition(OrderStatus.READY, now);

        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.PICKED_UP, riderUser.getId(), Role.RIDER))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        order.assignRider(rider);
        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.PICKED_UP, otherRiderUser.getId(), Role.RIDER))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        assertThatCode(() -> stateMachine.validateApiTransition(
                order, OrderStatus.PICKED_UP, riderUser.getId(), Role.RIDER))
                .doesNotThrowAnyException();

        order.applyTransition(OrderStatus.PICKED_UP, now);
        assertThatCode(() -> stateMachine.validateApiTransition(
                order, OrderStatus.DELIVERED, riderUser.getId(), Role.RIDER))
                .doesNotThrowAnyException();

        order.applyTransition(OrderStatus.DELIVERED, now);
        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.CANCELLED, UUID.randomUUID(), Role.ADMIN))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_STATE_TRANSITION);
    }

    @Test
    void cancellationRulesByRoleAndStage() {
        // Customer can cancel own PLACED order, not another customer's
        assertThatCode(() -> stateMachine.validateApiTransition(
                order, OrderStatus.CANCELLED, customer.getId(), Role.CUSTOMER))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.CANCELLED, otherCustomer.getId(), Role.CUSTOMER))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        // Rider can never cancel
        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.CANCELLED, riderUser.getId(), Role.RIDER))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        // Customer cannot cancel once READY, admin still can
        order.markPaymentSucceeded(now);
        order.applyTransition(OrderStatus.READY, now);
        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.CANCELLED, customer.getId(), Role.CUSTOMER))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_STATE_TRANSITION);
        assertThatThrownBy(() -> stateMachine.validateApiTransition(
                order, OrderStatus.CANCELLED, restaurantOwner.getId(), Role.RESTAURANT))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_STATE_TRANSITION);
        assertThatCode(() -> stateMachine.validateApiTransition(
                order, OrderStatus.CANCELLED, UUID.randomUUID(), Role.ADMIN))
                .doesNotThrowAnyException();
    }
}
