-- =====================================================================
-- V19 (Step 46): Login & Device Security - clean-up and internet IP.
--  1. Sign-in history stays add-only (no UPDATE ever). New: the Super Admin may permanently
--     delete rows OLDER THAN 30 DAYS, only through the clean-up action of the app
--     (which sets suma.history_cleanup = 'on' for that one transaction and writes the audit log).
--  2. Devices can be deleted permanently: history keeps its own copy of the device details,
--     sessions forget the device, unused email codes of the device go with it.
--  3. reported_ip: the internet (public) IP address the browser found for itself. Only shown, never trusted.
-- Never edit this file after it has run.
-- =====================================================================

CREATE FUNCTION public.login_history_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE'
       AND current_setting('suma.history_cleanup', true) = 'on'
       AND OLD.created_at < now() - interval '30 days' THEN
        RETURN OLD;
    END IF;
    RAISE EXCEPTION '% is not allowed on %.%: sign-in history is add-only (only rows older than 30 days can be cleaned up)',
        TG_OP, TG_TABLE_SCHEMA, TG_TABLE_NAME;
END;
$$;

DROP TRIGGER trg_login_history_no_update_delete ON public.login_history;
CREATE TRIGGER trg_login_history_no_update_delete
    BEFORE UPDATE OR DELETE ON public.login_history
    FOR EACH ROW EXECUTE FUNCTION public.login_history_guard();
-- (trg_login_history_no_truncate from V5 stays: emptying the whole table at once is never allowed)

ALTER TABLE login_history DROP CONSTRAINT login_history_device_id_fkey;

ALTER TABLE user_sessions DROP CONSTRAINT user_sessions_device_id_fkey;
ALTER TABLE user_sessions ADD CONSTRAINT user_sessions_device_id_fkey
    FOREIGN KEY (device_id) REFERENCES security_devices (id) ON DELETE SET NULL;

ALTER TABLE security_device_otps DROP CONSTRAINT security_device_otps_device_id_fkey;
ALTER TABLE security_device_otps ADD CONSTRAINT security_device_otps_device_id_fkey
    FOREIGN KEY (device_id) REFERENCES security_devices (id) ON DELETE CASCADE;

ALTER TABLE login_history ADD COLUMN reported_ip VARCHAR(45);
ALTER TABLE security_devices ADD COLUMN last_reported_ip VARCHAR(45);
CREATE INDEX idx_login_history_user_reported ON login_history (user_id, reported_ip);
