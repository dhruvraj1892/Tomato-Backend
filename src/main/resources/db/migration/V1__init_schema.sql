-- Tomato Live initial schema (PostgreSQL)
-- Money is stored as NUMERIC(12,2) in major currency units consistently.

CREATE TABLE users (
    id            UUID         PRIMARY KEY,
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role          VARCHAR(32)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_users_role CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN'))
);

CREATE TABLE restaurants (
    id               UUID             PRIMARY KEY,
    owner_user_id    UUID             NOT NULL UNIQUE REFERENCES users(id),
    name             VARCHAR(255)     NOT NULL,
    lat              DOUBLE PRECISION NOT NULL,
    lng              DOUBLE PRECISION NOT NULL,
    avg_prep_minutes INT              NOT NULL DEFAULT 15,
    active           BOOLEAN          NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_restaurants_lat CHECK (lat BETWEEN -90 AND 90),
    CONSTRAINT chk_restaurants_lng CHECK (lng BETWEEN -180 AND 180),
    CONSTRAINT chk_restaurants_prep CHECK (avg_prep_minutes >= 0)
);

CREATE TABLE riders (
    id                 UUID             PRIMARY KEY,
    user_id            UUID             NOT NULL UNIQUE REFERENCES users(id),
    max_capacity       INT              NOT NULL DEFAULT 2,
    active_order_count INT              NOT NULL DEFAULT 0,
    status             VARCHAR(16)      NOT NULL DEFAULT 'OFFLINE',
    last_lat           DOUBLE PRECISION,
    last_lng           DOUBLE PRECISION,
    last_seen_at       TIMESTAMPTZ,
    version            BIGINT           NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_riders_status CHECK (status IN ('ONLINE', 'OFFLINE')),
    CONSTRAINT chk_riders_max_capacity CHECK (max_capacity >= 1),
    CONSTRAINT chk_riders_capacity_bounds CHECK (active_order_count >= 0 AND active_order_count <= max_capacity),
    CONSTRAINT chk_riders_lat CHECK (last_lat IS NULL OR last_lat BETWEEN -90 AND 90),
    CONSTRAINT chk_riders_lng CHECK (last_lng IS NULL OR last_lng BETWEEN -180 AND 180)
);

CREATE TABLE orders (
    id             UUID             PRIMARY KEY,
    customer_id    UUID             NOT NULL REFERENCES users(id),
    restaurant_id  UUID             NOT NULL REFERENCES restaurants(id),
    rider_id       UUID             REFERENCES riders(id),
    status         VARCHAR(24)      NOT NULL,
    payment_status VARCHAR(24)      NOT NULL DEFAULT 'PENDING',
    total          NUMERIC(12, 2)   NOT NULL,
    delivery_lat   DOUBLE PRECISION NOT NULL,
    delivery_lng   DOUBLE PRECISION NOT NULL,
    eta_seconds    INT,
    delay_reason   VARCHAR(64),
    placed_at      TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
    accepted_at    TIMESTAMPTZ,
    ready_at       TIMESTAMPTZ,
    picked_up_at   TIMESTAMPTZ,
    delivered_at   TIMESTAMPTZ,
    cancelled_at   TIMESTAMPTZ,
    version        BIGINT           NOT NULL DEFAULT 0,
    CONSTRAINT chk_orders_status CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    CONSTRAINT chk_orders_payment_status CHECK (payment_status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_orders_total_non_negative CHECK (total >= 0),
    CONSTRAINT chk_orders_delivery_lat CHECK (delivery_lat BETWEEN -90 AND 90),
    CONSTRAINT chk_orders_delivery_lng CHECK (delivery_lng BETWEEN -180 AND 180),
    CONSTRAINT chk_orders_eta_non_negative CHECK (eta_seconds IS NULL OR eta_seconds >= 0)
);

CREATE INDEX idx_orders_customer_id ON orders (customer_id);
CREATE INDEX idx_orders_restaurant_id ON orders (restaurant_id);
CREATE INDEX idx_orders_status_ready_at ON orders (status, ready_at);
CREATE INDEX idx_orders_rider_status ON orders (rider_id, status) WHERE rider_id IS NOT NULL;

CREATE TABLE order_status_history (
    id          UUID         PRIMARY KEY,
    order_id    UUID         NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    from_status VARCHAR(24),
    to_status   VARCHAR(24)  NOT NULL,
    actor_id    UUID,
    actor_role  VARCHAR(32),
    reason      VARCHAR(255),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_order_status_history_order_created ON order_status_history (order_id, created_at);

CREATE TABLE dispatch_offers (
    id              UUID             PRIMARY KEY,
    order_id        UUID             NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    rider_id        UUID             NOT NULL REFERENCES riders(id),
    status          VARCHAR(24)      NOT NULL,
    attempt_number  INT              NOT NULL,
    distance_meters DOUBLE PRECISION NOT NULL,
    offered_at      TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ      NOT NULL,
    responded_at    TIMESTAMPTZ,
    CONSTRAINT chk_dispatch_offers_status CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REJECTED', 'CANCELLED')),
    CONSTRAINT chk_dispatch_offers_attempt CHECK (attempt_number >= 1),
    CONSTRAINT uq_dispatch_offers_order_rider UNIQUE (order_id, rider_id)
);

-- Hard concurrency backstop: at most one ACCEPTED offer and one PENDING offer per order
CREATE UNIQUE INDEX uq_dispatch_offers_one_accepted_per_order
    ON dispatch_offers (order_id) WHERE status = 'ACCEPTED';

CREATE UNIQUE INDEX uq_dispatch_offers_one_pending_per_order
    ON dispatch_offers (order_id) WHERE status = 'PENDING';

CREATE INDEX idx_dispatch_offers_rider_status_expires
    ON dispatch_offers (rider_id, status, expires_at);

CREATE TABLE payment_events (
    id                UUID           PRIMARY KEY,
    provider_event_id VARCHAR(255)   NOT NULL UNIQUE,
    order_id          UUID           REFERENCES orders(id),
    event_type        VARCHAR(64)    NOT NULL,
    amount            NUMERIC(12, 2),
    status            VARCHAR(24)    NOT NULL,
    event_timestamp   TIMESTAMPTZ,
    received_at       TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_payment_events_status CHECK (status IN ('PROCESSED', 'IGNORED'))
);

CREATE INDEX idx_payment_events_order_id ON payment_events (order_id);

CREATE TABLE idempotency_keys (
    idempotency_key VARCHAR(255) NOT NULL,
    actor_id        UUID         NOT NULL,
    endpoint        VARCHAR(128) NOT NULL,
    request_hash    CHAR(64)     NOT NULL,
    resource_id     UUID,
    response_status INT          NOT NULL,
    response_body   JSONB        NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (actor_id, endpoint, idempotency_key)
);

CREATE INDEX idx_idempotency_keys_expires_at ON idempotency_keys (expires_at);

CREATE TABLE outbox_events (
    id             UUID         PRIMARY KEY,
    aggregate_type VARCHAR(64)  NOT NULL,
    aggregate_id   UUID         NOT NULL,
    event_type     VARCHAR(64)  NOT NULL,
    payload        JSONB        NOT NULL,
    status         VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at   TIMESTAMPTZ,
    CONSTRAINT chk_outbox_events_status CHECK (status IN ('PENDING', 'PUBLISHED'))
);

CREATE INDEX idx_outbox_events_pending ON outbox_events (status, created_at) WHERE status = 'PENDING';
