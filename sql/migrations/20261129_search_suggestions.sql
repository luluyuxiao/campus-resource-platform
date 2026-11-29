-- 对存量应用库新增公开资料前缀查询索引。保留现有记录与索引。
ALTER TABLE `resource`
    ADD KEY `idx_resource_status_title` (`status`, `title`),
    ADD KEY `idx_resource_status_course` (`status`, `course_name`),
    ALGORITHM=INPLACE, LOCK=NONE;
