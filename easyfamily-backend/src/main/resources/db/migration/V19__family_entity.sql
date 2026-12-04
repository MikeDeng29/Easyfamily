-- Family as its own entity (family assistant revamp). The head is just a
-- member with role HEAD. Legacy families (id = head user_id) are migrated at
-- startup by FamilyModelMigrator, which also rewrites menu rows to the new id.
CREATE TABLE IF NOT EXISTS family (
    id            BIGINT       AUTO_INCREMENT PRIMARY KEY,
    family_id     VARCHAR(64)  NOT NULL,
    name          VARCHAR(40)  NOT NULL,
    head_user_id  VARCHAR(64)  NOT NULL,
    city          VARCHAR(20)  DEFAULT NULL,
    cuisines      VARCHAR(200) DEFAULT NULL,
    legacy_head_id VARCHAR(64) DEFAULT NULL,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_family_family_id (family_id),
    UNIQUE KEY uk_family_legacy_head (legacy_head_id)
);

-- One row per person per family. user_id is null for members without the app.
-- status: ACTIVE | PENDING (invited, not confirmed) | LEFT | REMOVED
CREATE TABLE IF NOT EXISTS family_membership (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    member_id        VARCHAR(64)  NOT NULL,
    family_id        VARCHAR(64)  NOT NULL,
    user_id          VARCHAR(64)  DEFAULT NULL,
    display_name     VARCHAR(40)  NOT NULL,
    relation         VARCHAR(20)  DEFAULT NULL,
    age_band         VARCHAR(16)  DEFAULT NULL,
    phone            VARCHAR(32)  DEFAULT NULL,
    role             VARCHAR(16)  NOT NULL,
    status           VARCHAR(16)  NOT NULL,
    diet_avoid       VARCHAR(500) DEFAULT NULL,
    diet_allergies   VARCHAR(500) DEFAULT NULL,
    weekday_meals    VARCHAR(40)  DEFAULT NULL,
    weekend_meals    VARCHAR(40)  DEFAULT NULL,
    legacy_auto_join TINYINT      NOT NULL DEFAULT 0,
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_family_membership_member_id (member_id),
    INDEX idx_family_membership_family (family_id),
    INDEX idx_family_membership_user (user_id)
);

CREATE TABLE IF NOT EXISTS user_family_setting (
    user_id            VARCHAR(64) NOT NULL PRIMARY KEY,
    default_family_id  VARCHAR(64) DEFAULT NULL,
    diet_avoid         VARCHAR(500) DEFAULT NULL,
    diet_allergies     VARCHAR(500) DEFAULT NULL,
    diet_consent_at    TIMESTAMP    NULL DEFAULT NULL,
    updated_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Single-use, short-lived invite links (confirmed in WeChat; phone not checked yet).
CREATE TABLE IF NOT EXISTS family_invite (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    code             VARCHAR(64)  NOT NULL,
    family_id        VARCHAR(64)  NOT NULL,
    member_id        VARCHAR(64)  NOT NULL,
    created_member   TINYINT      NOT NULL DEFAULT 0,
    invited_by       VARCHAR(64)  NOT NULL,
    phone            VARCHAR(32)  DEFAULT NULL,
    status           VARCHAR(16)  NOT NULL,
    expires_at       TIMESTAMP    NOT NULL,
    responded_by     VARCHAR(64)  DEFAULT NULL,
    responded_at     TIMESTAMP    NULL DEFAULT NULL,
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_family_invite_code (code),
    INDEX idx_family_invite_family (family_id),
    INDEX idx_family_invite_phone (phone)
);

-- One-off changes to who eats at home.
CREATE TABLE IF NOT EXISTS meal_change (
    id            BIGINT       AUTO_INCREMENT PRIMARY KEY,
    change_id     VARCHAR(64)  NOT NULL,
    family_id     VARCHAR(64)  NOT NULL,
    change_type   VARCHAR(16)  NOT NULL,
    member_id     VARCHAR(64)  DEFAULT NULL,
    guest_count   INT          DEFAULT NULL,
    start_date    DATE         NOT NULL,
    end_date      DATE         NOT NULL,
    meals         VARCHAR(40)  NOT NULL,
    note          VARCHAR(100) DEFAULT NULL,
    created_by_member VARCHAR(64) NOT NULL,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_meal_change_id (change_id),
    INDEX idx_meal_change_family_dates (family_id, start_date, end_date)
);

-- Menu item extensions.
ALTER TABLE family_menu_item ADD COLUMN category VARCHAR(16) DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN cook_minutes INT DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN reason VARCHAR(100) DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN created_by_member VARCHAR(64) DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN previous_dish_name VARCHAR(200) DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN swapped_by_member VARCHAR(64) DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN adjustment_id VARCHAR(64) DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN via_device VARCHAR(64) DEFAULT NULL;

-- Server-side likes: one per member per dish, cancellable.
CREATE TABLE IF NOT EXISTS menu_item_like (
    id         BIGINT      AUTO_INCREMENT PRIMARY KEY,
    item_id    VARCHAR(64) NOT NULL,
    member_id  VARCHAR(64) NOT NULL,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_menu_item_like (item_id, member_id)
);

-- Generation attempts, so the app can tell "not yet" from "failed".
CREATE TABLE IF NOT EXISTS menu_generation_attempt (
    id          BIGINT       AUTO_INCREMENT PRIMARY KEY,
    family_id   VARCHAR(64)  NOT NULL,
    week_of     DATE         NOT NULL,
    status      VARCHAR(16)  NOT NULL,
    error       VARCHAR(300) DEFAULT NULL,
    started_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_menu_generation_attempt (family_id, week_of)
);

-- Shared iPads bound to a family.
CREATE TABLE IF NOT EXISTS family_device (
    id            BIGINT       AUTO_INCREMENT PRIMARY KEY,
    device_id     VARCHAR(64)  NOT NULL,
    family_id     VARCHAR(64)  DEFAULT NULL,
    device_name   VARCHAR(40)  NOT NULL,
    pairing_code  VARCHAR(16)  DEFAULT NULL,
    poll_secret   VARCHAR(64)  DEFAULT NULL,
    pairing_expires_at TIMESTAMP NULL DEFAULT NULL,
    token_issued  TINYINT      NOT NULL DEFAULT 0,
    status        VARCHAR(16)  NOT NULL,
    bound_by      VARCHAR(64)  DEFAULT NULL,
    bound_at      TIMESTAMP    NULL DEFAULT NULL,
    last_seen_at  TIMESTAMP    NULL DEFAULT NULL,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_family_device_id (device_id),
    UNIQUE KEY uk_family_device_pairing (pairing_code)
);

-- Soft delete so 移出菜单 can be undone for a few minutes.
ALTER TABLE family_menu_item ADD COLUMN deleted_at TIMESTAMP NULL DEFAULT NULL;
ALTER TABLE family_menu_item ADD COLUMN deleted_by_member VARCHAR(64) DEFAULT NULL;

-- Dish details (ingredients per person, steps), shared by every family.
CREATE TABLE IF NOT EXISTS dish_detail_cache (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    dish_name        VARCHAR(200) NOT NULL,
    ingredients_json TEXT         NOT NULL,
    steps_json       TEXT         NOT NULL,
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_dish_detail_cache_name (dish_name)
);

-- "按人数补菜" runs, so they can be shown and undone.
CREATE TABLE IF NOT EXISTS menu_adjustment (
    id                BIGINT      AUTO_INCREMENT PRIMARY KEY,
    adjustment_id     VARCHAR(64) NOT NULL,
    family_id         VARCHAR(64) NOT NULL,
    menu_date         DATE        NOT NULL,
    meal_type         VARCHAR(16) NOT NULL,
    headcount         INT         NOT NULL,
    created_by_member VARCHAR(64) DEFAULT NULL,
    undone            TINYINT     NOT NULL DEFAULT 0,
    created_at        TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_menu_adjustment_id (adjustment_id),
    INDEX idx_menu_adjustment_meal (family_id, menu_date)
);
