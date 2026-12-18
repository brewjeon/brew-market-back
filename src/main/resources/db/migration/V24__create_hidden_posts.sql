CREATE TABLE brew_market.hidden_posts (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES brew_market.users(id) ON DELETE CASCADE,
    post_id BIGINT NOT NULL REFERENCES brew_market.posts(id) ON DELETE CASCADE,
    UNIQUE (user_id, post_id)
);

CREATE INDEX hidden_posts_user_recent_idx ON brew_market.hidden_posts (user_id, id DESC);
