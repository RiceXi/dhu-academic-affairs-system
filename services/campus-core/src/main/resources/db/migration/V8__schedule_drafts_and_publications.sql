CREATE TABLE schedule_draft (
    term_id BIGINT PRIMARY KEY,
    revision BIGINT NOT NULL,
    draft_body LONGTEXT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_schedule_draft_term FOREIGN KEY (term_id) REFERENCES academic_term (id),
    CONSTRAINT ck_schedule_draft_revision CHECK (revision > 0)
);

CREATE TABLE schedule_publish_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    term_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    actor VARCHAR(64) NOT NULL,
    entry_count INT NOT NULL,
    published_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_schedule_publish_term FOREIGN KEY (term_id) REFERENCES academic_term (id),
    CONSTRAINT uk_schedule_publish_revision UNIQUE (term_id, revision)
);

CREATE TABLE schedule_entry (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    publication_id BIGINT NOT NULL,
    teaching_class_id BIGINT NOT NULL,
    week_no SMALLINT NOT NULL,
    teaching_date DATE NOT NULL,
    first_period SMALLINT NOT NULL,
    last_period SMALLINT NOT NULL,
    starts_at TIME NOT NULL,
    ends_at TIME NOT NULL,
    room_code VARCHAR(100) NOT NULL,
    campus_code VARCHAR(40) NOT NULL,
    CONSTRAINT fk_schedule_entry_publication FOREIGN KEY (publication_id) REFERENCES schedule_publish_log (id),
    CONSTRAINT fk_schedule_entry_class FOREIGN KEY (teaching_class_id) REFERENCES teaching_class (id),
    CONSTRAINT uk_schedule_entry_slot UNIQUE (publication_id, teaching_class_id, teaching_date, first_period),
    CONSTRAINT ck_schedule_entry_time CHECK (first_period <= last_period AND starts_at < ends_at)
);

CREATE INDEX idx_schedule_entry_week ON schedule_entry (publication_id, week_no, teaching_date, first_period);

CREATE TABLE schedule_published_teacher (
    publication_id BIGINT NOT NULL,
    teaching_class_id BIGINT NOT NULL,
    teacher_id BIGINT NOT NULL,
    PRIMARY KEY (publication_id, teacher_id, teaching_class_id),
    CONSTRAINT fk_published_teacher_log FOREIGN KEY (publication_id) REFERENCES schedule_publish_log (id),
    CONSTRAINT fk_published_teacher_class FOREIGN KEY (teaching_class_id) REFERENCES teaching_class (id),
    CONSTRAINT fk_published_teacher_teacher FOREIGN KEY (teacher_id) REFERENCES teacher (id)
);

CREATE TABLE schedule_published_group (
    publication_id BIGINT NOT NULL,
    teaching_class_id BIGINT NOT NULL,
    class_group_id BIGINT NOT NULL,
    PRIMARY KEY (publication_id, class_group_id, teaching_class_id),
    CONSTRAINT fk_published_group_log FOREIGN KEY (publication_id) REFERENCES schedule_publish_log (id),
    CONSTRAINT fk_published_group_class FOREIGN KEY (teaching_class_id) REFERENCES teaching_class (id),
    CONSTRAINT fk_published_group_group FOREIGN KEY (class_group_id) REFERENCES class_group (id)
);

CREATE TABLE timetable_account (
    user_id BIGINT PRIMARY KEY,
    teacher_id BIGINT,
    student_id BIGINT,
    CONSTRAINT uk_timetable_account_teacher UNIQUE (teacher_id),
    CONSTRAINT uk_timetable_account_student UNIQUE (student_id),
    CONSTRAINT fk_timetable_account_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_timetable_account_teacher FOREIGN KEY (teacher_id) REFERENCES teacher (id),
    CONSTRAINT fk_timetable_account_student FOREIGN KEY (student_id) REFERENCES student (id),
    CONSTRAINT ck_timetable_account_person CHECK (
        (teacher_id IS NOT NULL AND student_id IS NULL) OR (teacher_id IS NULL AND student_id IS NOT NULL)
    )
);
