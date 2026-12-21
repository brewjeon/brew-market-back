CREATE TABLE brew_market.member_contact_blocks (
    blocker_id BIGINT NOT NULL REFERENCES brew_market.users(id) ON DELETE CASCADE,
    blocked_id BIGINT NOT NULL REFERENCES brew_market.users(id) ON DELETE CASCADE,
    PRIMARY KEY (blocker_id, blocked_id),
    CHECK (blocker_id <> blocked_id)
);

CREATE INDEX member_contact_blocks_blocked_idx ON brew_market.member_contact_blocks (blocked_id);
