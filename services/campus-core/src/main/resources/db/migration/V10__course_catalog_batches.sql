CREATE TABLE course_catalog_batch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    term_id BIGINT NOT NULL,
    source_id VARCHAR(40) NOT NULL,
    source_url VARCHAR(2048) NOT NULL,
    fetched_at VARCHAR(40) NOT NULL,
    content_hash CHAR(64) NOT NULL,
    parser_version VARCHAR(64) NOT NULL,
    raw_file_id VARCHAR(255) NOT NULL,
    fingerprint CHAR(64) NOT NULL,
    course_count INT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_catalog_batch_term FOREIGN KEY (term_id) REFERENCES academic_term (id),
    CONSTRAINT uk_catalog_batch_fingerprint UNIQUE (term_id, fingerprint),
    CONSTRAINT ck_catalog_batch_count CHECK (course_count > 0)
);

CREATE TABLE course_catalog_entry (
    batch_id BIGINT NOT NULL,
    course_code VARCHAR(64) NOT NULL,
    course_name VARCHAR(200) NOT NULL,
    credits DECIMAL(7, 3) NOT NULL,
    department_name VARCHAR(200) NOT NULL,
    source_table INT,
    source_row INT,
    PRIMARY KEY (batch_id, course_code),
    CONSTRAINT fk_catalog_entry_batch FOREIGN KEY (batch_id) REFERENCES course_catalog_batch (id),
    CONSTRAINT fk_catalog_entry_course FOREIGN KEY (course_code) REFERENCES course (code),
    CONSTRAINT ck_catalog_entry_credits CHECK (credits >= 0)
);
