CREATE TABLE curriculum_substitution (
    plan_id BIGINT NOT NULL,
    required_course_id BIGINT NOT NULL,
    approval_reference VARCHAR(200) NOT NULL,
    version BIGINT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (plan_id, required_course_id),
    CONSTRAINT fk_substitution_curriculum_course FOREIGN KEY (plan_id, required_course_id)
        REFERENCES curriculum_course (plan_id, course_id),
    CONSTRAINT ck_substitution_version CHECK (version > 0)
);

CREATE TABLE curriculum_substitution_course (
    plan_id BIGINT NOT NULL,
    required_course_id BIGINT NOT NULL,
    alternative_number SMALLINT NOT NULL,
    substitute_course_id BIGINT NOT NULL,
    PRIMARY KEY (plan_id, required_course_id, alternative_number, substitute_course_id),
    CONSTRAINT fk_substitution_course_rule FOREIGN KEY (plan_id, required_course_id)
        REFERENCES curriculum_substitution (plan_id, required_course_id),
    CONSTRAINT fk_substitution_course_catalog FOREIGN KEY (substitute_course_id) REFERENCES course (id),
    CONSTRAINT ck_substitution_course_alternative CHECK (alternative_number BETWEEN 1 AND 20),
    CONSTRAINT ck_substitution_course_distinct CHECK (required_course_id <> substitute_course_id)
);
