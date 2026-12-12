ALTER TABLE course_catalog_batch ADD COLUMN rolled_back_at TIMESTAMP NULL;

CREATE INDEX idx_catalog_batch_effective ON course_catalog_batch (term_id, rolled_back_at, id);
