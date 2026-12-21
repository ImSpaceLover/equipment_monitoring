-- =====================================================================
--  Migration V4: separate role and demo user for launching emulator scenarios.
--  The engineer no longer starts scenarios; DEMO starts them and watches the TSN
--  cards (see docs/DECISIONS.md item 50). Password = login, BCrypt hash.
-- =====================================================================
SET search_path TO monitoring;

INSERT INTO role (code, name) VALUES
    ('DEMO', 'Демонстрация сценариев');

INSERT INTO app_user (login, full_name, role_id, password_hash)
SELECT 'demo', 'Демонстратор сценариев', r.id,
       '$2a$10$d4BXZkvVGsU2bXYPLcUDhO6uMxhrwVW.YlIL/6vRSv069A2LBKzuC'
FROM role r
WHERE r.code = 'DEMO';
