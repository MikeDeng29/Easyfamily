-- Shared weekly menu: one menu per family per ISO week (Monday).
-- family_id is the family head's user_id (see FamilyGroupService).
CREATE TABLE IF NOT EXISTS family_weekly_menu (
    id                  BIGINT       AUTO_INCREMENT PRIMARY KEY,
    family_id           VARCHAR(64)  NOT NULL,
    week_of             DATE         NOT NULL,
    city                VARCHAR(50)  DEFAULT NULL,
    season_tip          VARCHAR(500) DEFAULT NULL,
    key_vegetables_json TEXT         DEFAULT NULL,
    generated_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_family_weekly_menu (family_id, week_of)
);

-- Individual dishes on the shared menu. AUTO rows come from the Sunday
-- generation job; MANUAL rows are added by any family member in the app.
CREATE TABLE IF NOT EXISTS family_menu_item (
    id         BIGINT       AUTO_INCREMENT PRIMARY KEY,
    item_id    VARCHAR(64)  NOT NULL,
    family_id  VARCHAR(64)  NOT NULL,
    week_of    DATE         NOT NULL,
    menu_date  DATE         NOT NULL,
    meal_type  VARCHAR(16)  NOT NULL,
    dish_name  VARCHAR(200) NOT NULL,
    source     VARCHAR(16)  NOT NULL,
    created_by VARCHAR(64)  DEFAULT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_family_menu_item_item_id (item_id),
    INDEX idx_family_menu_item_family_week (family_id, week_of)
);
