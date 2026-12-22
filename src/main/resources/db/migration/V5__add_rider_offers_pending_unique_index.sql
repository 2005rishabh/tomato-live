-- Allow offer history (re-offering the same rider in a later round),
-- while preventing duplicate simultaneous PENDING offers for the same (order_id, rider_id) pair.
CREATE UNIQUE INDEX uq_rider_offers_pending_order_rider
    ON rider_offers (order_id, rider_id)
    WHERE status = 'PENDING';
