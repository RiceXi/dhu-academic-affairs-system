INSERT INTO app_permission (code, name) VALUES
    ('identity:read', '读取身份与用户'),
    ('identity:write', '维护身份与用户'),
    ('audit:read', '读取审计日志'),
    ('academic:read', '读取教务数据'),
    ('academic:write', '维护教务数据'),
    ('enrollment:read', '读取选课数据'),
    ('enrollment:write', '执行选课与退课'),
    ('data:import', '导入教务采集数据');

INSERT INTO app_role (code, name) VALUES
    ('ADMIN', '系统管理员'),
    ('TEACHER', '教师'),
    ('STUDENT', '学生');

INSERT INTO app_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM app_role r CROSS JOIN app_permission p WHERE r.code = 'ADMIN';

INSERT INTO app_role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM app_role r
JOIN app_permission p ON p.code IN ('academic:read', 'enrollment:read')
WHERE r.code = 'TEACHER';

INSERT INTO app_role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM app_role r
JOIN app_permission p ON p.code IN ('enrollment:read', 'enrollment:write')
WHERE r.code = 'STUDENT';
