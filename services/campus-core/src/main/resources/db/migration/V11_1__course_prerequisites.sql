ALTER TABLE course ADD COLUMN prerequisite_version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE course_prerequisite (
    course_id BIGINT NOT NULL,
    prerequisite_id BIGINT NOT NULL,
    PRIMARY KEY (course_id, prerequisite_id),
    CONSTRAINT fk_course_prerequisite_course FOREIGN KEY (course_id) REFERENCES course (id),
    CONSTRAINT fk_course_prerequisite_required FOREIGN KEY (prerequisite_id) REFERENCES course (id),
    CONSTRAINT ck_course_prerequisite_distinct CHECK (course_id <> prerequisite_id)
);

CREATE TABLE course_prerequisite_graph (
    id INT PRIMARY KEY,
    CONSTRAINT ck_course_prerequisite_graph_singleton CHECK (id = 1)
);

INSERT INTO course_prerequisite_graph (id) VALUES (1);
