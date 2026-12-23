-- Add customers profile table using users.id as a shared primary key
-- so customer_id == users.id == JWT subject consistently.

CREATE TABLE customers (
    id           UUID         PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    display_name VARCHAR(255) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
