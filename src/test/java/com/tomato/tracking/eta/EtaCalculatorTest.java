package com.tomato.tracking.eta;

import com.tomato.order.state.OrderStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EtaCalculatorTest {

    private final EtaCalculator calculator = new EtaCalculator(25.0, 5.0, 2.0);

    @Test
    void estimatesBeforePickupFromRiderToRestaurantPlusPrepBuffer() {
        double distanceKm = EtaCalculator.haversineKm(28.4595, 77.0266, 28.4695, 77.0266);
        assertThat(distanceKm).isBetween(1.0, 1.2);

        int expected = (int) Math.ceil((distanceKm / 25.0) * 60.0 + 5.0);
        assertThat(calculator.estimateMinutes(
                OrderStatus.READY, true, 28.4595, 77.0266, 28.4695, 77.0266, null, null))
                .contains(expected);
    }

    @Test
    void estimatesAfterPickupOnlyWhenDestinationCoordinatesExist() {
        assertThat(calculator.estimateMinutes(
                OrderStatus.PICKED_UP, true, 28.4595, 77.0266, 28.4695, 77.0266, null, null))
                .isEmpty();

        double distanceKm = EtaCalculator.haversineKm(28.4595, 77.0266, 28.4895, 77.0266);
        int expected = (int) Math.ceil((distanceKm / 25.0) * 60.0 + 2.0);
        assertThat(calculator.estimateMinutes(
                OrderStatus.PICKED_UP, true, 28.4595, 77.0266, 28.4695, 77.0266, 28.4895, 77.0266))
                .contains(expected);
    }

    @Test
    void returnsEmptyForStaleMissingLocationOrTerminalStates() {
        assertThat(calculator.estimateMinutes(
                OrderStatus.READY, false, 28.4595, 77.0266, 28.4695, 77.0266, null, null))
                .isEmpty();
        assertThat(calculator.estimateMinutes(
                OrderStatus.READY, true, null, null, 28.4695, 77.0266, null, null))
                .isEmpty();
        assertThat(calculator.estimateMinutes(
                OrderStatus.DELIVERED, true, 28.4595, 77.0266, 28.4695, 77.0266, 28.4895, 77.0266))
                .isEmpty();
        assertThat(calculator.estimateMinutes(
                OrderStatus.CANCELLED, true, 28.4595, 77.0266, 28.4695, 77.0266, 28.4895, 77.0266))
                .isEmpty();
    }
}
