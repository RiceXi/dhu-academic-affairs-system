CREATE TABLE rt_class (
    class_id BIGINT PRIMARY KEY,
    round_id BIGINT NOT NULL,
    capacity INT NOT NULL,
    occupied INT NOT NULL,
    credit_cost INT NOT NULL DEFAULT 0,
    CHECK (occupied >= 0 AND occupied <= capacity AND credit_cost >= 0)
);

CREATE TABLE rt_student (
    student_id VARCHAR(128) PRIMARY KEY,
    max_credits INT NOT NULL,
    used_credits INT NOT NULL,
    CHECK (used_credits >= 0 AND used_credits <= max_credits)
);

CREATE TABLE rt_permission (
    student_id VARCHAR(128) NOT NULL REFERENCES rt_student(student_id),
    class_id BIGINT NOT NULL REFERENCES rt_class(class_id),
    can_register BOOLEAN NOT NULL,
    can_withdraw BOOLEAN NOT NULL,
    PRIMARY KEY (student_id,class_id)
);

CREATE TABLE rt_class_token (
    class_id BIGINT NOT NULL REFERENCES rt_class(class_id),
    conflict_token VARCHAR(128) NOT NULL,
    PRIMARY KEY (class_id,conflict_token)
);

CREATE TABLE rt_enrollment (
    enrollment_id VARCHAR(128) PRIMARY KEY,
    student_id VARCHAR(128) NOT NULL REFERENCES rt_student(student_id),
    round_id BIGINT NOT NULL,
    class_id BIGINT NOT NULL REFERENCES rt_class(class_id),
    active BOOLEAN NOT NULL
);
CREATE INDEX rt_enrollment_student ON rt_enrollment(student_id,active,class_id);
CREATE INDEX rt_enrollment_class ON rt_enrollment(class_id,active);

CREATE TABLE rt_waitlist (
    student_id VARCHAR(128) NOT NULL,
    class_id BIGINT NOT NULL,
    join_id VARCHAR(128) NOT NULL UNIQUE,
    PRIMARY KEY (student_id,class_id)
);

-- One committed audit row per accepted event; insertion and business writes share a transaction.
CREATE TABLE rt_event (
    event_id VARCHAR(128) PRIMARY KEY,
    student_id VARCHAR(128) NOT NULL,
    trace_id VARCHAR(64) NOT NULL,
    event_json TEXT NOT NULL,
    redis_synced BOOLEAN NOT NULL DEFAULT FALSE,
    sync_after BIGINT NOT NULL DEFAULT 0,
    committed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE INDEX rt_event_sync ON rt_event(redis_synced,sync_after);

CREATE TABLE rt_release (
    withdrawal_id VARCHAR(128) PRIMARY KEY REFERENCES rt_event(event_id),
    class_id BIGINT NOT NULL REFERENCES rt_class(class_id),
    due_at BIGINT NOT NULL,
    sql_released BOOLEAN NOT NULL DEFAULT FALSE,
    redis_released BOOLEAN NOT NULL DEFAULT FALSE,
    retry_after BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX rt_release_due ON rt_release(redis_released,retry_after,due_at);

CREATE TABLE rt_repair (
    repair_key VARCHAR(250) PRIMARY KEY,
    reason VARCHAR(40) NOT NULL,
    event_id VARCHAR(128),
    student_id VARCHAR(128),
    event_json TEXT,
    detail VARCHAR(250) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    retry_after BIGINT NOT NULL DEFAULT 0,
    resolved BOOLEAN NOT NULL DEFAULT FALSE,
    detected_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    resolved_at TIMESTAMP(3)
);
CREATE INDEX rt_repair_retry ON rt_repair(resolved,reason,retry_after);
CREATE INDEX rt_repair_request ON rt_repair(event_id,student_id);
