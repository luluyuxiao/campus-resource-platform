CREATE TABLE IF NOT EXISTS team_space (
  id BIGINT NOT NULL AUTO_INCREMENT,
  name VARCHAR(100) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS team_space_member (
  team_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  role VARCHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  accepted BOOLEAN NOT NULL DEFAULT FALSE,
  owner_team_id BIGINT GENERATED ALWAYS AS (CASE WHEN role = 'OWNER' THEN team_id ELSE NULL END) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (team_id, user_id),
  UNIQUE KEY uk_team_space_owner (owner_team_id),
  KEY idx_space_membership_user (user_id, accepted, team_id),
  CONSTRAINT fk_space_membership_team FOREIGN KEY (team_id) REFERENCES team_space(id),
  CONSTRAINT chk_space_member_role CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
  CONSTRAINT chk_space_invitation_role CHECK (accepted = TRUE OR role = 'MEMBER')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 搜索建议的旧索引是可选的。只删除已存在的同名索引，并在同一 ALTER 内创建新索引。
SET @drop_resource_status_title = IF(EXISTS (
  SELECT 1 FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'resource' AND INDEX_NAME = 'idx_resource_status_title'
), 'DROP INDEX idx_resource_status_title,', '');
SET @drop_resource_status_course = IF(EXISTS (
  SELECT 1 FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'resource' AND INDEX_NAME = 'idx_resource_status_course'
), 'DROP INDEX idx_resource_status_course,', '');

SET @resource_spaces_ddl = CONCAT('ALTER TABLE resource
  ADD COLUMN visibility VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT ''PUBLIC'',
  ADD COLUMN team_id BIGINT NULL,
  ADD COLUMN download_name VARCHAR(255) NULL,
  ADD COLUMN scope_key BIGINT GENERATED ALWAYS AS (COALESCE(team_id, 0)) STORED,
  DROP INDEX uk_resource_active_duplicate,
  ADD UNIQUE KEY uk_resource_active_duplicate (uploader_id, file_id, active_duplicate_guard, visibility, scope_key),
  ADD KEY idx_resource_team_status (team_id, visibility, status, id),
  ADD KEY idx_resource_private_status (uploader_id, visibility, status, id),
  ', @drop_resource_status_title, @drop_resource_status_course, '
  ADD KEY idx_resource_status_title (visibility, status, title),
  ADD KEY idx_resource_status_course (visibility, status, course_name),
  ADD CONSTRAINT fk_resource_team_space FOREIGN KEY (team_id) REFERENCES team_space(id),
  ADD CONSTRAINT chk_resource_scope CHECK (
      (visibility IN (''PUBLIC'', ''PRIVATE'') AND team_id IS NULL)
      OR (visibility = ''TEAM'' AND team_id IS NOT NULL)
  )');
PREPARE migrate_resource_spaces FROM @resource_spaces_ddl;
EXECUTE migrate_resource_spaces;
DEALLOCATE PREPARE migrate_resource_spaces;
