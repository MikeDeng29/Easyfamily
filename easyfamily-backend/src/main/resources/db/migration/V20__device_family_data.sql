-- Family iPad may show the head's bills, assets and vehicles once the head sets a PIN
-- for it. No PIN (the default) = menu only. pin_set_by is the head whose data it shows:
-- after a change of head the PIN stops working until the new head sets their own.
ALTER TABLE family_device ADD COLUMN pin_hash VARCHAR(100) DEFAULT NULL;
ALTER TABLE family_device ADD COLUMN pin_set_by VARCHAR(64) DEFAULT NULL;
ALTER TABLE family_device ADD COLUMN pin_failures INT NOT NULL DEFAULT 0;
ALTER TABLE family_device ADD COLUMN pin_locked_until TIMESTAMP NULL DEFAULT NULL;
ALTER TABLE family_device ADD COLUMN unlock_token_hash VARCHAR(64) DEFAULT NULL;
ALTER TABLE family_device ADD COLUMN unlock_expires_at TIMESTAMP NULL DEFAULT NULL;
