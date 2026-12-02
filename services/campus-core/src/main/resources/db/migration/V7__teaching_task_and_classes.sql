CREATE TABLE teaching_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    term_id BIGINT NOT NULL,
    course_id BIGINT NOT NULL,
    department_id BIGINT NOT NULL,
    course_name_snapshot VARCHAR(200) NOT NULL,
    source_id VARCHAR(40),
    source_url VARCHAR(2048),
    fetched_at VARCHAR(40),
    content_hash CHAR(64),
    parser_version VARCHAR(64),
    raw_file_id VARCHAR(255),
    fingerprint CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_teaching_task_term FOREIGN KEY (term_id) REFERENCES academic_term (id),
    CONSTRAINT fk_teaching_task_course FOREIGN KEY (course_id) REFERENCES course (id),
    CONSTRAINT fk_teaching_task_department FOREIGN KEY (department_id) REFERENCES department (id),
    CONSTRAINT uk_teaching_task_scope UNIQUE (term_id, course_id, department_id),
    CONSTRAINT uk_teaching_task_id_term UNIQUE (id, term_id)
);

CREATE TABLE teaching_class (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    term_id BIGINT NOT NULL,
    selection_no VARCHAR(64),
    class_no VARCHAR(64),
    capacity INT NOT NULL,
    applied_count INT,
    enrolled_count INT,
    major_priority VARCHAR(500),
    source_table INT,
    source_row INT,
    CONSTRAINT fk_teaching_class_task_term FOREIGN KEY (task_id, term_id)
        REFERENCES teaching_task (id, term_id),
    CONSTRAINT uk_teaching_class_selection UNIQUE (term_id, selection_no),
    CONSTRAINT uk_teaching_class_number UNIQUE (task_id, class_no),
    CONSTRAINT ck_teaching_class_identifiers CHECK (selection_no IS NOT NULL OR class_no IS NOT NULL),
    CONSTRAINT ck_teaching_class_counts CHECK (
        capacity >= 0 AND applied_count >= 0 AND enrolled_count >= 0 AND enrolled_count <= capacity
    ),
    CONSTRAINT ck_teaching_class_location CHECK (source_table > 0 AND source_row > 0)
);

CREATE TABLE teaching_class_teacher (
    teaching_class_id BIGINT NOT NULL,
    teacher_id BIGINT NOT NULL,
    PRIMARY KEY (teaching_class_id, teacher_id),
    CONSTRAINT fk_class_teacher_class FOREIGN KEY (teaching_class_id) REFERENCES teaching_class (id),
    CONSTRAINT fk_class_teacher_teacher FOREIGN KEY (teacher_id) REFERENCES teacher (id)
);

CREATE TABLE teaching_class_major (
    teaching_class_id BIGINT NOT NULL,
    major_id BIGINT NOT NULL,
    PRIMARY KEY (teaching_class_id, major_id),
    CONSTRAINT fk_class_major_class FOREIGN KEY (teaching_class_id) REFERENCES teaching_class (id),
    CONSTRAINT fk_class_major_major FOREIGN KEY (major_id) REFERENCES major (id)
);

CREATE TABLE class_meeting (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    teaching_class_id BIGINT NOT NULL,
    first_week SMALLINT NOT NULL,
    last_week SMALLINT NOT NULL,
    week_pattern VARCHAR(4) NOT NULL,
    day_of_week SMALLINT NOT NULL,
    campus VARCHAR(100),
    room VARCHAR(100),
    CONSTRAINT fk_class_meeting_class FOREIGN KEY (teaching_class_id) REFERENCES teaching_class (id),
    CONSTRAINT ck_class_meeting_weeks CHECK (
        first_week BETWEEN 1 AND 53 AND last_week BETWEEN first_week AND 53
        AND week_pattern IN ('ALL', 'ODD', 'EVEN')
    ),
    CONSTRAINT ck_class_meeting_day CHECK (day_of_week BETWEEN 1 AND 7)
);

CREATE TABLE class_meeting_period (
    meeting_id BIGINT NOT NULL,
    period_no SMALLINT NOT NULL,
    PRIMARY KEY (meeting_id, period_no),
    CONSTRAINT fk_meeting_period_meeting FOREIGN KEY (meeting_id) REFERENCES class_meeting (id),
    CONSTRAINT ck_meeting_period_number CHECK (period_no BETWEEN 1 AND 99)
);
