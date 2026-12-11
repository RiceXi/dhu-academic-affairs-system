CREATE TABLE fr_academic_snapshot (
    round_id BIGINT NOT NULL PRIMARY KEY,
    term_id BIGINT NOT NULL,
    rule_version BIGINT NOT NULL,
    payload MEDIUMTEXT NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    FOREIGN KEY (round_id, rule_version) REFERENCES fr_round (round_id, rule_version),
    CHECK (term_id > 0)
);
