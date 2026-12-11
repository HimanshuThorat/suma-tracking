-- =====================================================================
-- V22 (Step 50): Employee Lifecycle Management (ELM) and profile photos.
--
--  users.status ONBOARDING   a new employee: cannot sign in, cannot be put on a project,
--                            is not shown in teams, attendance or rosters until onboarding is completed
--  elm_profiles              personal, employment and work/access details + the onboarding checklist
--  elm_salary                salary break-up and bank details (account number encrypted by the backend)
--  elm_documents             uploaded identity / joining documents (kept, never hard-deleted)
--  elm_assets                laptop, charger, ID card ... given to the employee, and their return
--  elm_exits                 offboarding: exit details, exit interview, access removal, final settlement, checklist
--  user_photos               profile photo of every user (small JPEG made by the browser)
-- Nothing here is ever hard-deleted (except a photo that its owner removes). Never edit this file after it has run.
-- =====================================================================

ALTER TABLE users DROP CONSTRAINT chk_users_status;
ALTER TABLE users ADD CONSTRAINT chk_users_status CHECK (status IN ('ACTIVE', 'INACTIVE', 'ONBOARDING'));

CREATE TABLE elm_profiles (
    user_id                BIGINT       PRIMARY KEY REFERENCES users (id),
    -- A. personal
    first_name             VARCHAR(60),
    middle_name            VARCHAR(60),
    last_name              VARCHAR(60),
    date_of_birth          DATE,
    gender                 VARCHAR(20),
    personal_email         VARCHAR(254),
    mobile                 VARCHAR(30),
    alternate_mobile       VARCHAR(30),
    current_address        VARCHAR(500),
    permanent_address      VARCHAR(500),
    emergency_name         VARCHAR(150),
    emergency_number       VARCHAR(30),
    emergency_relation     VARCHAR(50),
    -- B. employment (name, ID, email, department, designation, role, manager, shift are in users)
    employment_type        VARCHAR(12)  NOT NULL DEFAULT 'FULL_TIME',
    date_of_joining        DATE,
    team_leader_id         BIGINT       REFERENCES users (id),
    planned_client_id      BIGINT       REFERENCES clients (id),
    planned_project_id     BIGINT       REFERENCES projects (id),
    work_location          VARCHAR(10),
    probation_months       INTEGER,
    probation_end          DATE,
    confirmation_date      DATE,
    grade                  VARCHAR(20),
    notice_days            INTEGER,
    -- E. work and system access
    company_email_created  BOOLEAN      NOT NULL DEFAULT FALSE,
    system_account         BOOLEAN      NOT NULL DEFAULT TRUE,
    team_name              VARCHAR(100),
    attendance_tracking    BOOLEAN      NOT NULL DEFAULT TRUE,
    vpn_access             BOOLEAN      NOT NULL DEFAULT FALSE,
    access_approval        VARCHAR(10)  NOT NULL DEFAULT 'PENDING',
    -- G. onboarding
    onboarding             TEXT         NOT NULL DEFAULT '{}',   -- JSON checklist {"offerGenerated":"2026-12-11", ...}
    onboarding_status      VARCHAR(12)  NOT NULL DEFAULT 'DONE',  -- IN_PROGRESS for new employees, DONE for people already here
    onboarded_at           TIMESTAMPTZ,
    onboarded_by_user_id   BIGINT       REFERENCES users (id),
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by_user_id     BIGINT       REFERENCES users (id),

    CONSTRAINT chk_elm_type CHECK (employment_type IN ('FULL_TIME', 'PART_TIME', 'CONTRACT', 'INTERN', 'CONSULTANT')),
    CONSTRAINT chk_elm_location CHECK (work_location IS NULL OR work_location IN ('OFFICE', 'REMOTE', 'HYBRID')),
    CONSTRAINT chk_elm_approval CHECK (access_approval IN ('PENDING', 'APPROVED')),
    CONSTRAINT chk_elm_onb_status CHECK (onboarding_status IN ('IN_PROGRESS', 'DONE')),
    CONSTRAINT chk_elm_probation CHECK (probation_months IS NULL OR probation_months BETWEEN 0 AND 24),
    CONSTRAINT chk_elm_notice CHECK (notice_days IS NULL OR notice_days BETWEEN 0 AND 365)
);

-- everybody already here is an onboarded employee
INSERT INTO elm_profiles (user_id, date_of_joining, onboarding_status, mobile)
SELECT u.id, COALESCE(j.joined_on, (u.created_at AT TIME ZONE 'Asia/Kolkata')::date), 'DONE', u.contact_number
FROM users u LEFT JOIN employee_journey j ON j.user_id = u.id;

CREATE TABLE elm_salary (
    user_id              BIGINT        PRIMARY KEY REFERENCES users (id),
    basic                NUMERIC(12,2) NOT NULL DEFAULT 0,
    hra                  NUMERIC(12,2) NOT NULL DEFAULT 0,
    special_allowance    NUMERIC(12,2) NOT NULL DEFAULT 0,
    other_allowances     NUMERIC(12,2) NOT NULL DEFAULT 0,
    pf_deduction         NUMERIC(12,2) NOT NULL DEFAULT 0,
    professional_tax     NUMERIC(12,2) NOT NULL DEFAULT 0,
    other_deductions     NUMERIC(12,2) NOT NULL DEFAULT 0,
    pay_cycle            VARCHAR(10)   NOT NULL DEFAULT 'MONTHLY',
    effective_date       DATE,
    bank_holder          VARCHAR(150),
    bank_name            VARCHAR(100),
    account_encrypted    TEXT,                              -- AES-GCM, key only in private-data\data-key.txt
    account_last4        VARCHAR(4),
    ifsc                 VARCHAR(11),
    updated_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_by_user_id   BIGINT        REFERENCES users (id),

    CONSTRAINT chk_elm_sal_cycle CHECK (pay_cycle IN ('MONTHLY', 'WEEKLY')),
    CONSTRAINT chk_elm_sal_ifsc CHECK (ifsc IS NULL OR ifsc ~ '^[A-Z]{4}0[A-Z0-9]{6}$'),
    CONSTRAINT chk_elm_sal_amounts CHECK (basic >= 0 AND hra >= 0 AND special_allowance >= 0 AND other_allowances >= 0
        AND pf_deduction >= 0 AND professional_tax >= 0 AND other_deductions >= 0)
);

CREATE TABLE elm_documents (
    id               BIGSERIAL    PRIMARY KEY,
    user_id          BIGINT       NOT NULL REFERENCES users (id),
    doc_type         VARCHAR(30)  NOT NULL,
    file_name        VARCHAR(200) NOT NULL,
    content_type     VARCHAR(100) NOT NULL,
    size_bytes       INTEGER      NOT NULL,
    data             BYTEA        NOT NULL,
    note             VARCHAR(300),
    verified         BOOLEAN      NOT NULL DEFAULT FALSE,
    verified_at      TIMESTAMPTZ,
    verified_by_user_id BIGINT    REFERENCES users (id),
    active           BOOLEAN      NOT NULL DEFAULT TRUE,     -- "Remove" hides it; the file is kept
    uploaded_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    uploaded_by_user_id BIGINT    REFERENCES users (id),

    CONSTRAINT chk_elm_doc_type CHECK (doc_type IN ('AADHAAR', 'PAN', 'PASSPORT', 'DRIVING_LICENCE', 'RESUME', 'EDUCATION', 'PREVIOUS_EMPLOYMENT',
        'PHOTO', 'OFFER_LETTER', 'AGREEMENT', 'RELIEVING_LETTER', 'OTHER')),
    CONSTRAINT chk_elm_doc_size CHECK (size_bytes > 0 AND size_bytes <= 5242880)
);
CREATE INDEX idx_elm_documents_user ON elm_documents (user_id);

CREATE TABLE elm_assets (
    id               BIGSERIAL    PRIMARY KEY,
    user_id          BIGINT       NOT NULL REFERENCES users (id),
    asset_type       VARCHAR(30)  NOT NULL,
    asset_code       VARCHAR(50),
    brand            VARCHAR(60),
    model            VARCHAR(80),
    serial_number    VARCHAR(80),
    issue_date       DATE,
    condition_issued VARCHAR(20),
    accessories      VARCHAR(200),
    status           VARCHAR(10)  NOT NULL DEFAULT 'ASSIGNED',
    expected_return  DATE,
    returned_on      DATE,
    condition_returned VARCHAR(20),
    note             VARCHAR(300),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by_user_id BIGINT     REFERENCES users (id),

    CONSTRAINT chk_elm_asset_status CHECK (status IN ('ASSIGNED', 'RETURNED', 'PENDING', 'MISSING', 'DAMAGED'))
);
CREATE INDEX idx_elm_assets_user ON elm_assets (user_id);

CREATE TABLE elm_exits (
    id                   BIGSERIAL    PRIMARY KEY,
    user_id              BIGINT       NOT NULL REFERENCES users (id),
    status               VARCHAR(12)  NOT NULL DEFAULT 'IN_PROGRESS',   -- IN_PROGRESS, COMPLETED, CANCELLED
    -- A. exit information
    initiated_on         DATE         NOT NULL,
    last_working_date    DATE,
    exit_type            VARCHAR(20)  NOT NULL,
    reason               VARCHAR(1000),
    notice_days          INTEGER,
    notice_served        VARCHAR(8),
    approved_by_user_id  BIGINT       REFERENCES users (id),
    approved_at          TIMESTAMPTZ,
    -- B. exit interview
    interview_done       BOOLEAN      NOT NULL DEFAULT FALSE,
    interview_date       DATE,
    interview_reason     VARCHAR(1000),
    rating_environment   INTEGER,
    management_feedback  VARCHAR(1000),
    rating_salary        INTEGER,
    suggestions          VARCHAR(1000),
    rehire               VARCHAR(8),
    -- C. assets are in elm_assets; D. access removal
    access_items         TEXT         NOT NULL DEFAULT '{}',            -- JSON {"email":"2026-12-31", ...}
    access_mode          VARCHAR(10)  NOT NULL DEFAULT 'SCHEDULED',     -- SCHEDULED (on the last working date) or IMMEDIATE
    access_removed_at    TIMESTAMPTZ,
    -- E. final settlement
    pending_salary       NUMERIC(12,2) NOT NULL DEFAULT 0,
    upl_deduction        NUMERIC(12,2) NOT NULL DEFAULT 0,
    notice_recovery      NUMERIC(12,2) NOT NULL DEFAULT 0,
    incentives           NUMERIC(12,2) NOT NULL DEFAULT 0,
    reimbursements       NUMERIC(12,2) NOT NULL DEFAULT 0,
    other_deductions     NUMERIC(12,2) NOT NULL DEFAULT 0,
    gratuity             NUMERIC(12,2) NOT NULL DEFAULT 0,
    leave_encashment     NUMERIC(12,2) NOT NULL DEFAULT 0,
    settlement_status    VARCHAR(8)   NOT NULL DEFAULT 'PENDING',
    payment_date         DATE,
    payment_reference    VARCHAR(100),
    -- F. checklist
    checklist            TEXT         NOT NULL DEFAULT '{}',
    completed_at         TIMESTAMPTZ,
    completed_by_user_id BIGINT       REFERENCES users (id),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by_user_id   BIGINT       REFERENCES users (id),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT chk_elm_exit_status CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'CANCELLED')),
    CONSTRAINT chk_elm_exit_type CHECK (exit_type IN ('RESIGNATION', 'TERMINATION', 'CONTRACT_COMPLETED', 'RETIREMENT', 'ABSCONDING',
        'MUTUAL_SEPARATION', 'INTERNAL_TRANSFER')),
    CONSTRAINT chk_elm_exit_served CHECK (notice_served IS NULL OR notice_served IN ('FULL', 'PARTIAL', 'WAIVED')),
    CONSTRAINT chk_elm_exit_rehire CHECK (rehire IS NULL OR rehire IN ('YES', 'NO', 'REVIEW')),
    CONSTRAINT chk_elm_exit_ratings CHECK ((rating_environment IS NULL OR rating_environment BETWEEN 1 AND 5)
        AND (rating_salary IS NULL OR rating_salary BETWEEN 1 AND 5)),
    CONSTRAINT chk_elm_exit_mode CHECK (access_mode IN ('SCHEDULED', 'IMMEDIATE')),
    CONSTRAINT chk_elm_exit_settle CHECK (settlement_status IN ('PENDING', 'PAID'))
);
CREATE UNIQUE INDEX uq_elm_exit_open ON elm_exits (user_id) WHERE status = 'IN_PROGRESS';

CREATE TABLE user_photos (
    user_id       BIGINT      PRIMARY KEY REFERENCES users (id),
    content_type  VARCHAR(20) NOT NULL,
    data          BYTEA       NOT NULL,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_user_photo_size CHECK (octet_length(data) <= 409600)
);

INSERT INTO permissions (code, module, name, description, extendable, sort_order) VALUES
 ('EMPLOYEE_LIFECYCLE', 'People', 'Employee Lifecycle', 'Open Employee Lifecycle: add new employees, onboarding, offboarding, assets and the employee directory.', TRUE, 256),
 ('EMPLOYEE_SENSITIVE', 'People', 'Salary, bank and documents', 'See and change salary, bank details and identity documents in Employee Lifecycle (payroll / HR only).', TRUE, 257);

INSERT INTO kb_articles (slug, category, title, summary, keywords, sort_order, body) VALUES
('employee-lifecycle', 'Administration', 'Employee Lifecycle: onboarding and offboarding',
 'Add a new employee, finish onboarding so they can work, and later take them through offboarding.',
 'employee lifecycle onboarding offboarding new joiner add employee exit resignation assets documents bank salary settlement',
 62,
$kb$## Onboard a new employee
1. Open Employee Lifecycle and press + Add employee. Fill the name, Employee ID, official email, role, department and joining date.
2. The person is now Onboarding: they cannot sign in yet and nobody sees them in projects.
3. Open the person and fill each tab: Personal, Employment, Salary and bank, Documents, Work and access, Assets.
4. Tick the onboarding checklist as each item is done.
5. Press Complete onboarding. The person becomes Active. Then give them a project (Assign project) and their first password (Team Management > Reset password).

## Offboard an employee
1. Open the person and press Initiate offboarding. Fill the exit type, reason and last working date.
2. Fill the exit interview, the asset return, the access removal and the final settlement as they happen.
3. Suma Tracking access is removed on the last working date by itself (or at once with "Remove access now").
4. Press Complete offboarding. The account is switched off; the record stays for ever.

Only the Super Admin can change an Employee ID. Salary, bank and documents are seen only by the Super Admin and people with that permission.$kb$);

INSERT INTO kb_article_versions (article_id, version_no, category, title, summary, body, keywords, status)
SELECT id, 1, category, title, summary, body, keywords, status FROM kb_articles WHERE slug = 'employee-lifecycle';
