ALTER TABLE curriculum_plan
    ADD CONSTRAINT ck_curriculum_plan_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED'));
