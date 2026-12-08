-- =====================================================================
-- V18 (Step 45): Login & Device Security.
--   login_history        gets device, browser, system, location and trust for every sign-in attempt
--   security_devices     every browser a person signs in from; TRUSTED / NEW / REVOKED
--   security_device_otps one-time codes (only their fingerprints) for a sign-in from a new device
--   security_alerts      things the Super Admin should look at (new device, many failed sign-ins...)
--   user_sessions        remembers which device each session belongs to (to end them on revoke)
-- Nothing is deleted. No password, code or token is ever stored in readable form.
-- Never edit this file after it has run.
-- =====================================================================

ALTER TABLE login_history DROP CONSTRAINT chk_login_history_event;
ALTER TABLE login_history ADD CONSTRAINT chk_login_history_event CHECK (event IN (
    'LOGIN_SUCCESS', 'LOGIN_FAILED', 'LOGIN_LOCKED', 'LOGIN_INACTIVE', 'LOGIN_NO_PASSWORD',
    'LOGOUT', 'PASSWORD_CHANGED', 'PASSWORD_RESET', 'ACCESS_REVOKED',
    'OTP_SENT', 'OTP_VERIFIED', 'OTP_FAILED', 'SESSIONS_ENDED'));

CREATE TABLE security_devices (
    id              BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES users (id),
    token_hash      CHAR(64)     NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    label           VARCHAR(120),
    browser         VARCHAR(40),
    os              VARCHAR(40),
    device_type     VARCHAR(10)  CHECK (device_type IS NULL OR device_type IN ('DESKTOP', 'MOBILE', 'TABLET')),
    first_ip        VARCHAR(64),
    last_ip         VARCHAR(64),
    last_location   VARCHAR(120),
    first_seen_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_seen_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    status          VARCHAR(10)  NOT NULL CHECK (status IN ('TRUSTED', 'NEW', 'REVOKED')),
    trusted_by      VARCHAR(10)  CHECK (trusted_by IS NULL OR trusted_by IN ('FIRST', 'OTP', 'ADMIN')),
    revoked_at      TIMESTAMPTZ,
    revoked_by_user_id BIGINT    REFERENCES users (id),
    revoke_reason   VARCHAR(200)
);
CREATE INDEX idx_security_devices_user ON security_devices (user_id, last_seen_at DESC);

ALTER TABLE login_history
    ADD COLUMN device_id       BIGINT REFERENCES security_devices (id),
    ADD COLUMN browser         VARCHAR(40),
    ADD COLUMN browser_version VARCHAR(20),
    ADD COLUMN os              VARCHAR(40),
    ADD COLUMN device_type     VARCHAR(10),
    ADD COLUMN location        VARCHAR(120),
    ADD COLUMN device_trust    VARCHAR(10);
CREATE INDEX idx_login_history_created ON login_history (created_at DESC);
CREATE INDEX idx_login_history_ip_time ON login_history (ip_address, created_at DESC);

ALTER TABLE user_sessions ADD COLUMN device_id BIGINT REFERENCES security_devices (id);
CREATE INDEX idx_user_sessions_device ON user_sessions (device_id) WHERE revoked_at IS NULL;

CREATE TABLE security_device_otps (
    id               BIGSERIAL   PRIMARY KEY,
    user_id          BIGINT      NOT NULL REFERENCES users (id),
    challenge_hash   CHAR(64)    NOT NULL UNIQUE,
    code_hash        CHAR(64)    NOT NULL,
    device_id        BIGINT      REFERENCES security_devices (id),
    expires_at       TIMESTAMPTZ NOT NULL,
    attempts         INTEGER     NOT NULL DEFAULT 0,
    resends          INTEGER     NOT NULL DEFAULT 0,
    last_sent_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    used_at          TIMESTAMPTZ,
    ip_address       VARCHAR(64),
    user_agent       VARCHAR(300),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_security_device_otps_user ON security_device_otps (user_id, created_at DESC);

CREATE TABLE security_alerts (
    id                  BIGSERIAL    PRIMARY KEY,
    user_id             BIGINT       REFERENCES users (id),
    email               VARCHAR(254),
    kind                VARCHAR(20)  NOT NULL CHECK (kind IN ('NEW_DEVICE', 'REVOKED_DEVICE', 'FAILED_BURST', 'OTP_FAILED', 'OTP_SKIPPED', 'NEW_NETWORK')),
    detail              VARCHAR(300) NOT NULL,
    ip_address          VARCHAR(64),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    reviewed_at         TIMESTAMPTZ,
    reviewed_by_user_id BIGINT       REFERENCES users (id),
    review_note         VARCHAR(300)
);
CREATE INDEX idx_security_alerts_open ON security_alerts (created_at DESC) WHERE reviewed_at IS NULL;

-- Switches on the Login & Device Security page (Super Admin): 0 = off, 1 = on
INSERT INTO system_settings (setting_key, setting_value) VALUES
 ('security.newDeviceOtp', '0'),
 ('security.geoLookup', '0')
ON CONFLICT (setting_key) DO NOTHING;

-- Who may open the Login & Device Security page. Super Admin always; others when given it.
-- Actions (revoke a device, end sessions, switches) stay Super Admin only.
INSERT INTO permissions (code, module, name, description, extendable, sort_order) VALUES
 ('SECURITY_MONITOR', 'Security', 'View login and device security',
  'See every sign-in with its IP address, device and browser, the devices of each person, and security alerts.', TRUE, 245);

INSERT INTO kb_articles (slug, category, title, summary, keywords, sort_order, body) VALUES (
 'login-device-security', 'Getting started', 'Sign-in records and new devices',
 'What is saved when you sign in, and why you may be asked for a code from your email.',
 'login sign in device laptop new device otp code email verify ip address browser security trusted device revoked',
 26,
$kb$## What is saved when you sign in
Every sign-in, good or wrong, saves: the time, the IP address, the browser (for example Chrome), the system (for example Windows) and the type of device. Your password is never saved in readable form.

## Your devices
The first browser you use becomes your trusted device. A sign-in from another laptop or browser is a new device. The Super Admin sees it on the Login & Device Security page.

## A code from your email
When the Super Admin switches on new-device codes, a sign-in from a new device asks for a 6-digit code. It is sent to your email and works for 10 minutes, one time only.
1. Sign in with your email and password.
2. Open your email and copy the code.
3. Type the code and press Verify.

Warning: Never give this code to anyone. Suma Soft staff will never ask you for it.

Tip: No code in your inbox? Look in Spam, then press Send a new code.$kb$);

INSERT INTO kb_article_versions (article_id, version_no, category, title, summary, body, keywords, status)
SELECT id, 1, category, title, summary, body, keywords, status FROM kb_articles WHERE slug = 'login-device-security';
