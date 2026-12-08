-- The first migration of the database home-automation-boiler (HAS-573, epic HAS-570): the states of the furnace, for
-- the daily times of HAS-574. Its first run also proves the grant on the schema public: Flyway creates its history
-- table there.

-- One row a change of the state of the furnace, inserted only when the state read differs from the last row: off (the
-- enable output off), idle (enabled, the burner off), burning (enabled, the burner on) and unknown (the Pro 4 did not
-- answer the read, or answered without its power - never counted as idle or burning). A state lasts from its
-- changed_at to the changed_at of the next row. changed_at is the local time of the house, as the read saw it; no check
-- of the order of the times - the local time goes back an hour once a year
CREATE TABLE furnace_state
(
    id         BIGSERIAL PRIMARY KEY,
    state      VARCHAR(16) NOT NULL CHECK (state IN ('off', 'idle', 'burning', 'unknown')),
    changed_at TIMESTAMP   NOT NULL
);

-- the reads of HAS-574: the states over a period
CREATE INDEX furnace_state_changed_at ON furnace_state (changed_at);
