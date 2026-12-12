CREATE TABLE academic_notice (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    term_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    title VARCHAR(120) NOT NULL,
    notice_body VARCHAR(2000) NOT NULL,
    published_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_notice_term FOREIGN KEY (term_id) REFERENCES academic_term (id),
    CONSTRAINT uk_notice_request UNIQUE (term_id, request_id)
);

CREATE INDEX idx_notice_term_order ON academic_notice (term_id, id);

CREATE TABLE textbook_intention (
    user_id BIGINT NOT NULL,
    teaching_class_id BIGINT NOT NULL,
    wants_textbook BOOLEAN NOT NULL,
    PRIMARY KEY (user_id, teaching_class_id),
    CONSTRAINT fk_intention_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_intention_class FOREIGN KEY (teaching_class_id) REFERENCES teaching_class (id)
);

CREATE INDEX idx_intention_class_choice ON textbook_intention (teaching_class_id, wants_textbook);
