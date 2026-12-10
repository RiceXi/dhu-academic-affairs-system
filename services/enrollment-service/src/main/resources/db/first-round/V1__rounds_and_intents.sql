CREATE TABLE fr_round (
    round_id BIGINT NOT NULL PRIMARY KEY,
    term_id BIGINT NOT NULL,
    rule_version BIGINT NOT NULL,
    opens_ms BIGINT NOT NULL,
    closes_ms BIGINT NOT NULL,
    frozen_ms BIGINT,
    UNIQUE (round_id, rule_version),
    CHECK (round_id > 0 AND term_id > 0 AND rule_version > 0),
    CHECK (opens_ms < closes_ms),
    CHECK (frozen_ms IS NULL OR frozen_ms >= closes_ms)
);

CREATE INDEX ix_fr_due ON fr_round (frozen_ms, closes_ms);

CREATE TABLE fr_intent (
    round_id BIGINT NOT NULL,
    student_id BIGINT NOT NULL,
    class_id BIGINT NOT NULL,
    rule_version BIGINT NOT NULL,
    submitted_ms BIGINT NOT NULL,
    PRIMARY KEY (round_id, student_id, class_id),
    FOREIGN KEY (round_id, rule_version) REFERENCES fr_round (round_id, rule_version),
    CHECK (student_id > 0 AND class_id > 0)
);

CREATE VIEW fr_frozen_candidate AS
SELECT i.round_id, r.term_id, i.rule_version, i.student_id, i.class_id
FROM fr_round r JOIN fr_intent i ON r.round_id = i.round_id
WHERE r.frozen_ms IS NOT NULL;
