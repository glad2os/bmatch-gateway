-- New accounts prove their address before the mail is trusted. Accounts that existed before
-- this migration keep working and are marked verified.
ALTER TABLE users ADD COLUMN IF NOT EXISTS email_verified BOOLEAN NOT NULL DEFAULT false;
UPDATE users SET email_verified = true;
