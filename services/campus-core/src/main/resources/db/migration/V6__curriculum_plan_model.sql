CREATE TABLE course (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(200) NOT NULL,
    CONSTRAINT uk_course_code UNIQUE (code)
);

CREATE TABLE curriculum_plan (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    grade_year SMALLINT NOT NULL,
    major_id BIGINT NOT NULL,
    plan_version VARCHAR(64) NOT NULL,
    effective_from DATE,
    effective_to DATE,
    total_credits DECIMAL(7, 3),
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    source_id VARCHAR(40) NOT NULL,
    source_url VARCHAR(2048) NOT NULL,
    fetched_at VARCHAR(40) NOT NULL,
    content_hash CHAR(64) NOT NULL,
    parser_version VARCHAR(64) NOT NULL,
    raw_file_id VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_curriculum_plan_version UNIQUE (grade_year, major_id, plan_version),
    CONSTRAINT fk_curriculum_plan_major FOREIGN KEY (major_id) REFERENCES major (id),
    CONSTRAINT ck_curriculum_plan_grade CHECK (grade_year BETWEEN 1900 AND 9999),
    CONSTRAINT ck_curriculum_plan_dates CHECK (effective_from <= effective_to),
    CONSTRAINT ck_curriculum_plan_credits CHECK (total_credits >= 0)
);

CREATE TABLE curriculum_category (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_id BIGINT NOT NULL,
    category_code VARCHAR(20) NOT NULL,
    category_name VARCHAR(100) NOT NULL,
    CONSTRAINT uk_curriculum_category_code UNIQUE (plan_id, category_code),
    CONSTRAINT uk_curriculum_category_plan_id UNIQUE (plan_id, id),
    CONSTRAINT fk_curriculum_category_plan FOREIGN KEY (plan_id) REFERENCES curriculum_plan (id)
);

CREATE TABLE curriculum_course (
    plan_id BIGINT NOT NULL,
    course_id BIGINT NOT NULL,
    category_id BIGINT,
    course_name_snapshot VARCHAR(200) NOT NULL,
    credits DECIMAL(7, 3) NOT NULL,
    total_hours SMALLINT,
    in_class_hours SMALLINT,
    out_class_hours SMALLINT,
    computer_hours SMALLINT,
    lab_hours SMALLINT,
    suggested_term_code CHAR(2) NOT NULL,
    course_nature VARCHAR(24),
    source_page INT,
    source_table INT,
    source_row INT,
    PRIMARY KEY (plan_id, course_id),
    CONSTRAINT fk_curriculum_course_plan FOREIGN KEY (plan_id) REFERENCES curriculum_plan (id),
    CONSTRAINT fk_curriculum_course_course FOREIGN KEY (course_id) REFERENCES course (id),
    CONSTRAINT fk_curriculum_course_category FOREIGN KEY (plan_id, category_id)
        REFERENCES curriculum_category (plan_id, id),
    CONSTRAINT ck_curriculum_course_credits CHECK (credits >= 0),
    CONSTRAINT ck_curriculum_course_hours CHECK (
        total_hours >= 0 AND in_class_hours >= 0 AND out_class_hours >= 0
        AND computer_hours >= 0 AND lab_hours >= 0
    ),
    CONSTRAINT ck_curriculum_course_term CHECK (
        suggested_term_code IN ('1A', '1B', '2A', '2B', '3A', '3B', '4A', '4B')
    ),
    CONSTRAINT ck_curriculum_course_nature CHECK (
        course_nature IN ('REQUIRED', 'ELECTIVE', 'RESTRICTED_ELECTIVE')
    ),
    CONSTRAINT ck_curriculum_course_location CHECK (source_page > 0 AND source_table > 0 AND source_row > 0)
);
