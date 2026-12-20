BEGIN;

ALTER TABLE users ADD COLUMN IF NOT EXISTS email VARCHAR(254);
CREATE UNIQUE INDEX IF NOT EXISTS users_email_key ON users(email);

-- Preserve legacy IDs and their references, while requiring email for future inserts.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conrelid = 'users'::regclass AND conname = 'users_email_required'
    ) THEN
        ALTER TABLE users ADD CONSTRAINT users_email_required CHECK (email IS NOT NULL) NOT VALID;
    END IF;
END $$;
ALTER TABLE users DROP COLUMN IF EXISTS phone;

-- Old phone codes have no email identity and cannot be carried forward.
DROP TABLE IF EXISTS auth;

CREATE TABLE IF NOT EXISTS email_otp (
    email VARCHAR(254) PRIMARY KEY,
    challenge_id UUID NOT NULL UNIQUE,
    code_mac BYTEA,
    expires_at TIMESTAMP WITH TIME ZONE,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_request_at TIMESTAMP WITH TIME ZONE NOT NULL,
    window_start TIMESTAMP WITH TIME ZONE NOT NULL,
    request_count INTEGER NOT NULL
);

COMMIT;
