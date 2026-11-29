-- 只建 note-service 自己的表；college / user / password_reset_token 归 jotang_user

-- 课程（预置数据，含一条固定的「其他」）
-- 不再记开课学院——学院挂在上传者身上，笔记的学院由 user.college_id 推导
CREATE TABLE IF NOT EXISTS `course` (
  `id`       BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `name`     VARCHAR(128)    NOT NULL,
  `is_other` TINYINT         NOT NULL DEFAULT 0 COMMENT '1=内置「其他」',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 笔记（软删除：status 含 DELETED，行不物理删除）
CREATE TABLE IF NOT EXISTS `note` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `uploader_id`    BIGINT UNSIGNED NOT NULL,
  `course_id`      BIGINT UNSIGNED NOT NULL,
  `title`          VARCHAR(128)    NOT NULL,
  `summary`        VARCHAR(512)    NULL COMMENT '简介，存原文',
  `teacher`        VARCHAR(64)     NULL,
  `status`         VARCHAR(16)     NOT NULL DEFAULT 'ONLINE' COMMENT 'ONLINE / OFFLINE / DELETED',
  `view_count`     INT UNSIGNED    NOT NULL DEFAULT 0,
  `download_count` INT UNSIGNED    NOT NULL DEFAULT 0,
  `favorite_count` INT UNSIGNED    NOT NULL DEFAULT 0,
  `created_at`     DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  -- 这里的语义是用户最后编辑笔记的时间。不能挂上 ON UPDATE
  `updated_at`     DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `deleted_at`     DATETIME        NULL COMMENT 'status=DELETED 时写入',
  PRIMARY KEY (`id`),
  KEY `idx_status_created`  (`status`, `created_at`),      -- 最新发布
  KEY `idx_status_updated`  (`status`, `updated_at`),      -- 最近更新（sort=latest 的排序键）
  KEY `idx_status_view`     (`status`, `view_count`),      -- 热门·浏览
  KEY `idx_status_download` (`status`, `download_count`),  -- 热门·下载
  KEY `idx_course_status`   (`course_id`, `status`),       -- 课程页
  KEY `idx_uploader_status` (`uploader_id`, `status`),     -- 我的上传
  -- uploader_id 跨服务引用 jotang_user.user，不建外键
  CONSTRAINT `fk_note_course`   FOREIGN KEY (`course_id`)   REFERENCES `course`(`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 笔记文件（一份笔记一个文件，独立成表为 V2 多附件留余地）
CREATE TABLE IF NOT EXISTS `note_file` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `note_id`       BIGINT UNSIGNED NOT NULL,
  `storage_key`   VARCHAR(255)    NOT NULL COMMENT 'OSS 对象键：notes/yyyy/MM/{uuid}.{ext}',
  `original_name` VARCHAR(255)    NOT NULL COMMENT '原始文件名，下载时还原',
  `size`          BIGINT UNSIGNED NOT NULL,
  `content_type`  VARCHAR(128)    NOT NULL COMMENT '服务端判定的类型',
  `is_purged`     TINYINT         NOT NULL DEFAULT 0 COMMENT '1=对象已物理清理',
  `created_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_note_id`     (`note_id`),
  UNIQUE KEY `uk_storage_key` (`storage_key`),
  CONSTRAINT `fk_file_note` FOREIGN KEY (`note_id`) REFERENCES `note`(`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 上传幂等记录：一次逻辑上传一行，主键 (uploader_id, request_key)
-- PROCESSING 超过租约可被接管；SUCCEEDED 保留到 retention 后由定时任务清理
CREATE TABLE IF NOT EXISTS `note_upload_idempotency` (
  `uploader_id`  BIGINT UNSIGNED NOT NULL,
  `request_key`  CHAR(36)        NOT NULL COMMENT '客户端 UUID，小写',
  `status`       VARCHAR(16)     NOT NULL COMMENT 'PROCESSING / SUCCEEDED',
  `claim_token`  CHAR(36)        NOT NULL COMMENT '当前持有者令牌，防过期持有者误写',
  `note_id`      BIGINT UNSIGNED NULL     COMMENT 'SUCCEEDED 时写入',
  `created_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '认领/完成时显式更新，供租约与清理使用',
  PRIMARY KEY (`uploader_id`, `request_key`),
  KEY `idx_updated` (`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 标签
CREATE TABLE IF NOT EXISTS `tag` (
  `id`   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `name` VARCHAR(32)     NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 笔记-标签 关联表（对应 NOTE }o--o{ TAG）
CREATE TABLE IF NOT EXISTS `note_tag` (
  `note_id` BIGINT UNSIGNED NOT NULL,
  `tag_id`  BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (`note_id`, `tag_id`),
  KEY `idx_tag` (`tag_id`),
  CONSTRAINT `fk_nt_note` FOREIGN KEY (`note_id`) REFERENCES `note`(`id`),
  CONSTRAINT `fk_nt_tag`  FOREIGN KEY (`tag_id`)  REFERENCES `tag`(`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 收藏（note_id 外键指向软删除的 note，永不悬空）
CREATE TABLE IF NOT EXISTS `favorite` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT UNSIGNED NOT NULL,
  `note_id`    BIGINT UNSIGNED NOT NULL,
  `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_note`   (`user_id`, `note_id`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_note`         (`note_id`),
  -- user_id 跨服务引用 jotang_user.user，不建外键
  CONSTRAINT `fk_fav_note` FOREIGN KEY (`note_id`) REFERENCES `note`(`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

