CREATE TABLE brew_market.neighborhood_activities (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    organizer_id BIGINT NOT NULL REFERENCES brew_market.users(id) ON DELETE CASCADE,
    neighborhood_id BIGINT NOT NULL REFERENCES brew_market.neighborhoods(id),
    title VARCHAR(100) NOT NULL,
    meeting_place VARCHAR(200) NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX neighborhood_activities_discovery_idx
    ON brew_market.neighborhood_activities (neighborhood_id, starts_at, id);

CREATE TABLE brew_market.activity_applications (
    activity_id BIGINT NOT NULL REFERENCES brew_market.neighborhood_activities(id) ON DELETE CASCADE,
    applicant_id BIGINT NOT NULL REFERENCES brew_market.users(id) ON DELETE CASCADE,
    accepted_at TIMESTAMPTZ,
    PRIMARY KEY (activity_id, applicant_id)
);

CREATE UNIQUE INDEX activity_one_accepted_application_idx
    ON brew_market.activity_applications (activity_id) WHERE accepted_at IS NOT NULL;
