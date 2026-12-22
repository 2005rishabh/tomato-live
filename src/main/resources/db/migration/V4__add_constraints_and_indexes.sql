-- Foreign keys
ALTER TABLE orders
    ADD CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES customers (id),
    ADD CONSTRAINT fk_orders_restaurant FOREIGN KEY (restaurant_id) REFERENCES restaurants (id),
    ADD CONSTRAINT fk_orders_rider FOREIGN KEY (rider_id) REFERENCES riders (id);

ALTER TABLE order_events
    ADD CONSTRAINT fk_order_events_order FOREIGN KEY (order_id) REFERENCES orders (id),
    ADD CONSTRAINT fk_order_events_actor FOREIGN KEY (actor_id) REFERENCES users (id);

ALTER TABLE payments
    ADD CONSTRAINT fk_payments_order FOREIGN KEY (order_id) REFERENCES orders (id);

ALTER TABLE idempotency_keys
    ADD CONSTRAINT fk_idempotency_keys_customer FOREIGN KEY (customer_id) REFERENCES customers (id),
    ADD CONSTRAINT fk_idempotency_keys_order FOREIGN KEY (order_id) REFERENCES orders (id) DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE rider_offers
    ADD CONSTRAINT fk_rider_offers_order FOREIGN KEY (order_id) REFERENCES orders (id),
    ADD CONSTRAINT fk_rider_offers_rider FOREIGN KEY (rider_id) REFERENCES riders (id);

ALTER TABLE dispatch_attempts
    ADD CONSTRAINT fk_dispatch_attempts_order FOREIGN KEY (order_id) REFERENCES orders (id),
    ADD CONSTRAINT fk_dispatch_attempts_rider FOREIGN KEY (rider_id) REFERENCES riders (id);

ALTER TABLE order_delay_assessments
    ADD CONSTRAINT fk_order_delay_assessments_order FOREIGN KEY (order_id) REFERENCES orders (id);

-- Check constraints
ALTER TABLE orders
    ADD CONSTRAINT ck_orders_status
        CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    ADD CONSTRAINT ck_orders_payment_status
        CHECK (payment_status IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED')),
    ADD CONSTRAINT ck_orders_amounts
        CHECK (subtotal >= 0 AND delivery_fee >= 0 AND total >= 0 AND total = subtotal + delivery_fee);

ALTER TABLE order_events
    ADD CONSTRAINT ck_order_events_to_status
        CHECK (to_status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED'));

ALTER TABLE payments
    ADD CONSTRAINT ck_payments_amount CHECK (amount >= 0),
    ADD CONSTRAINT ck_payments_status CHECK (status IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED'));

ALTER TABLE rider_offers
    ADD CONSTRAINT ck_rider_offers_status
        CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'SUPERSEDED')),
    ADD CONSTRAINT ck_rider_offers_round CHECK (round_number >= 1);

ALTER TABLE dispatch_attempts
    ADD CONSTRAINT ck_dispatch_attempts_number CHECK (attempt_number >= 1);

ALTER TABLE outbox_events
    ADD CONSTRAINT ck_outbox_events_status
        CHECK (status IN ('PENDING', 'PROCESSING', 'PROCESSED', 'FAILED')),
    ADD CONSTRAINT ck_outbox_events_attempts CHECK (attempts >= 0);

ALTER TABLE order_delay_assessments
    ADD CONSTRAINT ck_order_delay_assessments_reason
        CHECK (reason IN (
            'RESTAURANT_PREP_DELAY',
            'NO_RIDER_AVAILABLE',
            'RIDER_TRANSIT_DELAY',
            'PAYMENT_PENDING',
            'ON_TIME',
            'UNKNOWN'
        ));

-- Unique indexes (idempotency and webhook replay protection)
CREATE UNIQUE INDEX uq_idempotency_customer_key
    ON idempotency_keys (customer_id, idempotency_key);

CREATE UNIQUE INDEX uq_webhook_provider_event
    ON webhook_events (provider_event_id);

-- Operational and query indexes
CREATE INDEX ix_outbox_pending_available
    ON outbox_events (available_at, created_at)
    WHERE status = 'PENDING';

CREATE INDEX ix_outbox_processing_lease
    ON outbox_events (lease_until)
    WHERE status = 'PROCESSING';

CREATE INDEX ix_orders_customer_created
    ON orders (customer_id, created_at DESC);

CREATE INDEX ix_orders_restaurant_status
    ON orders (restaurant_id, status);

CREATE INDEX ix_offers_rider_status_expiry
    ON rider_offers (rider_id, status, expires_at);

CREATE INDEX ix_order_events_order_created
    ON order_events (order_id, created_at);

CREATE INDEX ix_payments_order
    ON payments (order_id);

CREATE INDEX ix_dispatch_attempts_order_attempt
    ON dispatch_attempts (order_id, attempt_number);

CREATE INDEX ix_delay_assessments_order_classified
    ON order_delay_assessments (order_id, classified_at DESC);
