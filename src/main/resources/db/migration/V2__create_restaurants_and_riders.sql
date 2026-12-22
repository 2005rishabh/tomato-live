CREATE TABLE restaurants (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    name VARCHAR(255) NOT NULL,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_restaurants_user UNIQUE (user_id),
    CONSTRAINT fk_restaurants_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_restaurants_latitude CHECK (latitude BETWEEN -90 AND 90),
    CONSTRAINT ck_restaurants_longitude CHECK (longitude BETWEEN -180 AND 180)
);

CREATE TABLE riders (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    capacity INTEGER NOT NULL,
    active_orders INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_riders_user UNIQUE (user_id),
    CONSTRAINT fk_riders_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_rider_capacity CHECK (
        capacity >= 0
        AND active_orders >= 0
        AND active_orders <= capacity
    )
);
