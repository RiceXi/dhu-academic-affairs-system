ALTER TABLE fr_academic_snapshot ADD UNIQUE (round_id, payload_sha256);

CREATE TABLE fr_draw (
    round_id BIGINT NOT NULL PRIMARY KEY,
    rule_version BIGINT NOT NULL,
    algorithm_version VARCHAR(60) NOT NULL,
    frozen_ms BIGINT NOT NULL,
    candidate_sha256 CHAR(64) NOT NULL,
    seed_hex CHAR(64) NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    drawn_ms BIGINT NOT NULL,
    drawn_by VARCHAR(255) NOT NULL,
    candidate_count INT NOT NULL,
    admitted_count INT NOT NULL,
    published_ms BIGINT,
    published_by VARCHAR(255),
    FOREIGN KEY (round_id, rule_version) REFERENCES fr_round (round_id, rule_version),
    FOREIGN KEY (round_id, payload_sha256) REFERENCES fr_academic_snapshot (round_id, payload_sha256),
    CHECK (admitted_count >= 0 AND candidate_count >= admitted_count),
    CHECK ((published_ms IS NULL AND published_by IS NULL) OR
           (published_ms IS NOT NULL AND published_by IS NOT NULL))
);

CREATE TABLE fr_draw_class (
    round_id BIGINT NOT NULL,
    class_id BIGINT NOT NULL,
    capacity INT NOT NULL,
    occupied_before INT NOT NULL,
    admitted INT NOT NULL,
    PRIMARY KEY (round_id, class_id),
    FOREIGN KEY (round_id) REFERENCES fr_draw (round_id),
    CHECK (occupied_before >= 0 AND admitted >= 0 AND admitted <= capacity - occupied_before)
);

CREATE TABLE fr_draw_result (
    round_id BIGINT NOT NULL,
    student_id BIGINT NOT NULL,
    class_id BIGINT NOT NULL,
    priority_tier INT,
    lottery_key CHAR(64) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    PRIMARY KEY (round_id, student_id, class_id),
    FOREIGN KEY (round_id, class_id) REFERENCES fr_draw_class (round_id, class_id),
    CHECK (outcome IN ('ADMITTED','WAITLISTED','REJECTED'))
);

CREATE INDEX ix_fr_draw_winners ON fr_draw_result(round_id, class_id, outcome, student_id);
