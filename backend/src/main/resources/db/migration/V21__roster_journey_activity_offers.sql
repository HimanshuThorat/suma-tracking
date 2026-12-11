-- =====================================================================
-- V21 (Step 48): Roster, weekly roster import, People Journey (onboarding / offboarding),
-- live shift activity, and salary offers in PCM.
--
--  roster_shift_types     the shift codes a roster cell can hold (08:00 - 17:00, OFF, LEAVE, UPL ...)
--  rosters                one roster per project per month: DRAFT changes, PUBLISHED copy for the team
--  roster_entries         one cell: person + date. draft_code = what the lead is editing,
--                         published_code = what the team sees
--  roster_acks            "I have seen the roster" from each team member, per published version
--  roster_imports         every weekly Excel import (who, when, which week, how many changes)
--  roster_name_links      "Pratik B" in the Excel sheet = this employee (remembered per project)
--  employee_journey       joining and exit details of each employee (kept for ever)
--  journey_events         timeline: joined, moved project, exit started, left ...
--  assignment_periods     from-to of every project assignment (filled by a trigger, kept for ever)
--  attendance_pulses      5-minute slots: was Suma Tracking open, and was the person active
--  pcm_ctc_templates      salary structures (Basic %, HRA %, PF ...) for offers
--  pcm_offers             offers made with a template: CTC, monthly in-hand, components
-- Nothing here is ever hard-deleted. Never edit this file after it has run.
-- =====================================================================

-- ---------------------------------------------------------------- roster
CREATE TABLE roster_shift_types (
    code        VARCHAR(20)  PRIMARY KEY,                -- '08:00-17:00', 'OFF', 'LEAVE' ...
    label       VARCHAR(60)  NOT NULL,
    kind        VARCHAR(10)  NOT NULL,                   -- WORK, OFF, LEAVE, ABSENT
    start_time  TIME,
    end_time    TIME,                                    -- may be the next day (night shift)
    color       VARCHAR(7)   NOT NULL DEFAULT '#3D5AFE',
    sort_order  INTEGER      NOT NULL DEFAULT 100,
    active      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT chk_rst_code CHECK (code ~ '^[A-Z0-9:/_ -]{1,20}$'),
    CONSTRAINT chk_rst_kind CHECK (kind IN ('WORK', 'OFF', 'LEAVE', 'ABSENT')),
    CONSTRAINT chk_rst_times CHECK ((kind = 'WORK') = (start_time IS NOT NULL AND end_time IS NOT NULL)),
    CONSTRAINT chk_rst_color CHECK (color ~ '^#[0-9A-Fa-f]{6}$')
);

INSERT INTO roster_shift_types (code, label, kind, start_time, end_time, color, sort_order) VALUES
 ('06:30-15:30', 'Early 06:30 - 15:30', 'WORK', '06:30', '15:30', '#0EA5A4', 10),
 ('08:00-17:00', 'Morning 08:00 - 17:00', 'WORK', '08:00', '17:00', '#F5B301', 20),
 ('09:00-18:00', 'General 09:00 - 18:00', 'WORK', '09:00', '18:00', '#84CC16', 30),
 ('10:00-19:00', 'General 10:00 - 19:00', 'WORK', '10:00', '19:00', '#22C55E', 40),
 ('14:00-23:00', 'Afternoon 14:00 - 23:00', 'WORK', '14:00', '23:00', '#F97316', 50),
 ('15:00-00:00', 'Evening 15:00 - 00:00', 'WORK', '15:00', '00:00', '#EF6C4A', 60),
 ('21:30-06:30', 'Night 21:30 - 06:30', 'WORK', '21:30', '06:30', '#6366F1', 70),
 ('23:00-08:00', 'Night 23:00 - 08:00', 'WORK', '23:00', '08:00', '#4F46E5', 80),
 ('OT', 'Extra shift (OT)', 'WORK', '09:00', '18:00', '#DB2777', 85),
 ('OFF', 'Week off', 'OFF', NULL, NULL, '#94A3B8', 90),
 ('LEAVE', 'Leave', 'LEAVE', NULL, NULL, '#38BDF8', 91),
 ('UPL', 'Unpaid leave (UPL)', 'LEAVE', NULL, NULL, '#F43F5E', 92),
 ('HOLIDAY', 'Holiday', 'OFF', NULL, NULL, '#A78BFA', 93),
 ('ABSENT', 'Absent', 'ABSENT', NULL, NULL, '#DC2626', 94);

CREATE TABLE rosters (
    id                   BIGSERIAL    PRIMARY KEY,
    project_id           BIGINT       NOT NULL REFERENCES projects (id),
    month                DATE         NOT NULL,          -- first day of the month
    status               VARCHAR(12)  NOT NULL DEFAULT 'DRAFT',
    version              INTEGER      NOT NULL DEFAULT 0, -- +1 on every publish
    note                 VARCHAR(500),
    published_at         TIMESTAMPTZ,
    published_by_user_id BIGINT       REFERENCES users (id),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by_user_id   BIGINT       REFERENCES users (id),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uq_roster_project_month UNIQUE (project_id, month),
    CONSTRAINT chk_roster_month CHECK (EXTRACT(DAY FROM month) = 1),
    CONSTRAINT chk_roster_status CHECK (status IN ('DRAFT', 'PUBLISHED'))
);

CREATE TABLE roster_entries (
    roster_id       BIGINT      NOT NULL REFERENCES rosters (id),
    user_id         BIGINT      NOT NULL REFERENCES users (id),
    work_date       DATE        NOT NULL,
    draft_code      VARCHAR(20) REFERENCES roster_shift_types (code),
    published_code  VARCHAR(20) REFERENCES roster_shift_types (code),
    note            VARCHAR(200),
    source          VARCHAR(10) NOT NULL DEFAULT 'MANUAL',
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by_user_id BIGINT   REFERENCES users (id),

    PRIMARY KEY (roster_id, user_id, work_date),
    CONSTRAINT chk_re_source CHECK (source IN ('MANUAL', 'IMPORT', 'COPY'))
);
CREATE INDEX idx_roster_entries_user_date ON roster_entries (user_id, work_date);

CREATE TABLE roster_acks (
    roster_id  BIGINT      NOT NULL REFERENCES rosters (id),
    user_id    BIGINT      NOT NULL REFERENCES users (id),
    version    INTEGER     NOT NULL,
    acked_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (roster_id, user_id, version)
);

CREATE TABLE roster_imports (
    id              BIGSERIAL    PRIMARY KEY,
    project_id      BIGINT       NOT NULL REFERENCES projects (id),
    file_name       VARCHAR(200) NOT NULL,
    sheet_name      VARCHAR(60)  NOT NULL,
    week_from       DATE         NOT NULL,
    week_to         DATE         NOT NULL,
    rows_read       INTEGER      NOT NULL DEFAULT 0,
    cells_changed   INTEGER      NOT NULL DEFAULT 0,
    unmatched       VARCHAR(1000),
    summary         TEXT,                                -- JSON: results per person for that week
    imported_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    imported_by_user_id BIGINT   REFERENCES users (id)
);
CREATE INDEX idx_roster_imports_project ON roster_imports (project_id, imported_at DESC);

CREATE TABLE roster_name_links (
    project_id  BIGINT      NOT NULL REFERENCES projects (id),
    sheet_name  VARCHAR(80) NOT NULL,                    -- lower case name as written in the Excel file
    user_id     BIGINT      NOT NULL REFERENCES users (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, sheet_name)
);

INSERT INTO permissions (code, module, name, description, extendable, sort_order) VALUES
 ('ROSTER_MANAGE', 'Roster', 'Make and publish rosters', 'Create, change, publish and import the shift roster of projects where this person is Project Manager or Team Leader.', TRUE, 250),
 ('EMPLOYEE_JOURNEY', 'People', 'Onboarding and offboarding', 'Open People Journey: joining and exit details and the full history of every employee.', TRUE, 255);

INSERT INTO permission_defaults (profile, permission_code) VALUES
 ('PROJECT_MANAGER', 'ROSTER_MANAGE'),
 ('TEAM_LEADER', 'ROSTER_MANAGE'),
 ('GROUP_PROJECT_MANAGER', 'ROSTER_MANAGE')
ON CONFLICT DO NOTHING;

-- roles whose permissions were already changed by hand also get the new roster permission
INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, 'ROSTER_MANAGE' FROM roles r
WHERE r.code IN ('PROJECT_MANAGER', 'TEAM_LEADER') AND EXISTS (SELECT 1 FROM role_permission_sets s WHERE s.role_id = r.id)
ON CONFLICT DO NOTHING;

INSERT INTO system_settings (setting_key, setting_value) VALUES
 ('roster.reminderDay', 'FRI'),
 ('roster.reminderHour', '10'),
 ('attendance.pulseMinutes', '5')
ON CONFLICT (setting_key) DO NOTHING;

-- ---------------------------------------------------------------- People Journey
CREATE TABLE employee_journey (
    user_id              BIGINT       PRIMARY KEY REFERENCES users (id),
    joined_on            DATE,
    employment_type      VARCHAR(12)  NOT NULL DEFAULT 'FULL_TIME',
    probation_end        DATE,
    onboarding           TEXT         NOT NULL DEFAULT '{}',    -- JSON checklist {"laptop":true,...}
    onboarding_note      VARCHAR(1000),
    exit_status          VARCHAR(12)  NOT NULL DEFAULT 'NONE',  -- NONE, NOTICE, LEFT
    resigned_on          DATE,
    last_working_day     DATE,
    exit_type            VARCHAR(16),
    exit_reason          VARCHAR(1000),
    rehire               VARCHAR(8),                            -- YES, NO, MAYBE
    offboarding          TEXT         NOT NULL DEFAULT '{}',    -- JSON checklist
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by_user_id   BIGINT       REFERENCES users (id),

    CONSTRAINT chk_ej_type CHECK (employment_type IN ('FULL_TIME', 'CONTRACT', 'INTERN', 'CONSULTANT')),
    CONSTRAINT chk_ej_exit_status CHECK (exit_status IN ('NONE', 'NOTICE', 'LEFT')),
    CONSTRAINT chk_ej_exit_type CHECK (exit_type IS NULL OR exit_type IN ('RESIGNED', 'TERMINATED', 'CONTRACT_END', 'ABSCONDED', 'RETIRED', 'OTHER')),
    CONSTRAINT chk_ej_rehire CHECK (rehire IS NULL OR rehire IN ('YES', 'NO', 'MAYBE')),
    CONSTRAINT chk_ej_dates CHECK (last_working_day IS NULL OR joined_on IS NULL OR last_working_day >= joined_on)
);

CREATE TABLE journey_events (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users (id),
    event_date  DATE         NOT NULL,
    kind        VARCHAR(20)  NOT NULL,
    title       VARCHAR(200) NOT NULL,
    detail      VARCHAR(1000),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by_user_id BIGINT REFERENCES users (id),
    CONSTRAINT chk_je_kind CHECK (kind IN ('JOINED', 'CONFIRMED', 'ROLE_CHANGE', 'SALARY', 'PROJECT', 'NOTE', 'NOTICE', 'LEFT', 'REJOINED'))
);
CREATE INDEX idx_journey_events_user ON journey_events (user_id, event_date DESC);

-- every period a person was on a project, kept for ever (project_assignments only keeps the latest state)
CREATE TABLE assignment_periods (
    id          BIGSERIAL   PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES users (id),
    project_id  BIGINT      NOT NULL REFERENCES projects (id),
    project_role VARCHAR(30),
    started_on  DATE        NOT NULL,
    ended_on    DATE,
    CONSTRAINT chk_ap_dates CHECK (ended_on IS NULL OR ended_on >= started_on)
);
CREATE INDEX idx_assignment_periods_user ON assignment_periods (user_id, started_on);
CREATE UNIQUE INDEX uq_assignment_periods_open ON assignment_periods (user_id, project_id) WHERE ended_on IS NULL;

-- what we know so far: when each assignment was made, and when it was ended
INSERT INTO assignment_periods (user_id, project_id, project_role, started_on, ended_on)
SELECT user_id, project_id, project_role, (created_at AT TIME ZONE 'Asia/Kolkata')::date,
       CASE WHEN active THEN NULL ELSE GREATEST((updated_at AT TIME ZONE 'Asia/Kolkata')::date, (created_at AT TIME ZONE 'Asia/Kolkata')::date) END
FROM project_assignments;

CREATE FUNCTION public.track_assignment_period() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE today DATE := (now() AT TIME ZONE 'Asia/Kolkata')::date;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.active THEN
            INSERT INTO assignment_periods (user_id, project_id, project_role, started_on)
            VALUES (NEW.user_id, NEW.project_id, NEW.project_role, today) ON CONFLICT DO NOTHING;
        END IF;
    ELSIF NEW.active AND NOT OLD.active THEN
        INSERT INTO assignment_periods (user_id, project_id, project_role, started_on)
        VALUES (NEW.user_id, NEW.project_id, NEW.project_role, today) ON CONFLICT DO NOTHING;
    ELSIF OLD.active AND NOT NEW.active THEN
        UPDATE assignment_periods SET ended_on = GREATEST(today, started_on)
        WHERE user_id = NEW.user_id AND project_id = NEW.project_id AND ended_on IS NULL;
    ELSIF NEW.active AND NEW.project_role IS DISTINCT FROM OLD.project_role THEN
        UPDATE assignment_periods SET project_role = NEW.project_role
        WHERE user_id = NEW.user_id AND project_id = NEW.project_id AND ended_on IS NULL;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_assignment_period
    AFTER INSERT OR UPDATE ON project_assignments
    FOR EACH ROW EXECUTE FUNCTION public.track_assignment_period();

-- everybody already here gets a journey row (joining date = the day the account was made; correct it on the page)
INSERT INTO employee_journey (user_id, joined_on, exit_status)
SELECT id, (created_at AT TIME ZONE 'Asia/Kolkata')::date, CASE WHEN status = 'ACTIVE' THEN 'NONE' ELSE 'LEFT' END FROM users;

-- ---------------------------------------------------------------- live activity (5-minute slots)
CREATE TABLE attendance_pulses (
    user_id     BIGINT      NOT NULL REFERENCES users (id),
    slot        TIMESTAMPTZ NOT NULL,                    -- start of the 5-minute slot
    day_id      BIGINT      REFERENCES attendance_days (id),
    active      BOOLEAN     NOT NULL DEFAULT FALSE,      -- keyboard / mouse used in this slot
    visible     BOOLEAN     NOT NULL DEFAULT FALSE,      -- Suma Tracking was on the screen
    PRIMARY KEY (user_id, slot)
);
CREATE INDEX idx_attendance_pulses_day ON attendance_pulses (day_id);

-- ---------------------------------------------------------------- PCM offers
CREATE TABLE pcm_ctc_templates (
    id           BIGSERIAL    PRIMARY KEY,
    name         VARCHAR(80)  NOT NULL,
    rules        TEXT         NOT NULL,                  -- JSON: basicPct, hraPct, pf, pt, gratuity, bonus ...
    is_default   BOOLEAN      NOT NULL DEFAULT FALSE,
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by_user_id BIGINT REFERENCES users (id)
);
CREATE UNIQUE INDEX uq_pcm_ctc_templates_name ON pcm_ctc_templates (lower(name)) WHERE active;

INSERT INTO pcm_ctc_templates (name, is_default, rules) VALUES
 ('Standard (Basic 40%)', TRUE, '{"basicPct":40,"hraPct":50,"pfMode":"CAPPED","pfRatePct":12,"pfCapBasic":15000,"gratuity":true,"gratuityPct":4.81,"ptMonthly":200,"bonusPct":0,"insuranceYearly":0,"otherFixed":[]}'),
 ('Freshers (Basic 50%)', FALSE, '{"basicPct":50,"hraPct":40,"pfMode":"CAPPED","pfRatePct":12,"pfCapBasic":15000,"gratuity":true,"gratuityPct":4.81,"ptMonthly":200,"bonusPct":0,"insuranceYearly":0,"otherFixed":[]}'),
 ('Senior (full PF)', FALSE, '{"basicPct":40,"hraPct":50,"pfMode":"FULL","pfRatePct":12,"pfCapBasic":15000,"gratuity":true,"gratuityPct":4.81,"ptMonthly":200,"bonusPct":10,"insuranceYearly":12000,"otherFixed":[]}');

CREATE TABLE pcm_offers (
    id              BIGSERIAL    PRIMARY KEY,
    candidate_name  VARCHAR(150) NOT NULL,
    designation     VARCHAR(100),
    project_id      BIGINT       REFERENCES projects (id),
    user_id         BIGINT       REFERENCES users (id),    -- set when the person joins (or for a raise)
    template_id     BIGINT       REFERENCES pcm_ctc_templates (id),
    annual_ctc      NUMERIC(14,2) NOT NULL,
    monthly_in_hand NUMERIC(14,2) NOT NULL,
    breakdown       TEXT         NOT NULL,                  -- JSON: every component, monthly and yearly
    status          VARCHAR(10)  NOT NULL DEFAULT 'DRAFT',
    joining_date    DATE,
    note            VARCHAR(1000),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by_user_id BIGINT    REFERENCES users (id),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT chk_pcm_offer_status CHECK (status IN ('DRAFT', 'OFFERED', 'ACCEPTED', 'DECLINED', 'WITHDRAWN')),
    CONSTRAINT chk_pcm_offer_ctc CHECK (annual_ctc > 0)
);

-- ---------------------------------------------------------------- guides for the Knowledge Base
INSERT INTO kb_articles (slug, category, title, summary, keywords, sort_order, body) VALUES
('roster-shifts', 'Getting started', 'Your shift roster',
 'See your shifts for the month, and tell your lead you have seen them.',
 'roster shift timetable rota schedule night shift week off leave upl ot acknowledge',
 27,
$kb$## See your roster
1. Open Roster in the menu. Your shifts for the month are shown day by day.
2. Today is highlighted. Night shifts end the next morning.
3. Press "I have seen it" so your lead knows you read the latest version.

## For Project Managers and Team Leaders
1. Open Roster, choose the project and the month.
2. Pick a shift from the palette and click the cells (or drag across them) to fill them.
3. "Copy last month" fills the month with last month's pattern.
4. Press Publish. The team gets a notification and sees the new roster.
5. Every Friday, open the Weekly import tab and upload the roster Excel file. The changes (leave, UPL, OT, night shifts) are put into the roster and the week's results are worked out.

Tip: Changes you make after publishing are only seen by the team after you publish again.$kb$),
('people-journey', 'Administration', 'People Journey: joining and exit',
 'Keep the full record of every employee: joining, projects, salary changes and exit.',
 'onboarding offboarding joining exit resignation notice last working day relieving employee history journey',
 61,
$kb$## What People Journey keeps
- Joining date, type of employment, probation and the onboarding checklist.
- Every project the person worked on, from when to when, and for how many months.
- Attendance totals, rosters, and the timeline of everything that happened.
- Exit: resignation date, last working day, reason, the offboarding checklist, and whether we would hire them again.

## Exit an employee
1. Open the person and press Start exit. Fill the resignation date and the last working day.
2. Tick the offboarding checklist as each item is done.
3. Press Complete exit. The account is switched off, project teams are updated, and the record stays for ever.$kb$);

INSERT INTO kb_article_versions (article_id, version_no, category, title, summary, body, keywords, status)
SELECT id, 1, category, title, summary, body, keywords, status FROM kb_articles WHERE slug IN ('roster-shifts', 'people-journey');
