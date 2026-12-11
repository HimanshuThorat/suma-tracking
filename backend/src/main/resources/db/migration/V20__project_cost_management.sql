-- =====================================================================
-- V20 (Step 47): PCM - Project Cost Management. Super Admin only.
-- What each client pays, what each person costs, who works on which project,
-- other project expenses, and from these: cost, profit and margin per project,
-- per client and for the whole company, month by month.
--
--  pcm_employee_costs   monthly cost of each person, with history (a new row from a month onwards)
--  pcm_project_finance  how the client is billed for a project (fixed price, monthly or hourly)
--  pcm_allocations      who works on which project, and what share of their time (%)
--  pcm_expenses         other project costs: tools, licences, servers, travel ...
--  pcm_currencies       currencies and their rate in INR (salaries and expenses are kept in INR;
--                       a client contract can be in any currency; the page can show everything in any currency)
--  system_settings      company defaults: overhead %, target margin %, GST %, working days and hours
--
-- Nothing is deleted: removed allocations and expenses are switched off (active = FALSE).
-- Months are always stored as the 1st day of the month.
-- Never edit this file after it has run.
-- =====================================================================

CREATE TABLE pcm_employee_costs (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id            BIGINT        NOT NULL REFERENCES users (id),
    effective_from     DATE          NOT NULL,
    monthly_ctc        NUMERIC(12,2) NOT NULL,
    extra_monthly      NUMERIC(12,2) NOT NULL DEFAULT 0,  -- employer PF / ESI, insurance, laptop, seat cost ...
    note               VARCHAR(200),
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by_user_id BIGINT        REFERENCES users (id),

    CONSTRAINT uq_pcm_cost_user_month UNIQUE (user_id, effective_from),
    CONSTRAINT chk_pcm_cost_month CHECK (effective_from = date_trunc('month', effective_from)::date),
    CONSTRAINT chk_pcm_cost_ctc CHECK (monthly_ctc >= 0 AND monthly_ctc <= 100000000),
    CONSTRAINT chk_pcm_cost_extra CHECK (extra_monthly >= 0 AND extra_monthly <= 100000000)
);

CREATE TABLE pcm_currencies (
    code               VARCHAR(3)     PRIMARY KEY,
    name               VARCHAR(60)    NOT NULL,
    inr_per_unit       NUMERIC(18,6)  NOT NULL,           -- 1 unit of this currency = this many INR
    source             VARCHAR(10)    NOT NULL DEFAULT 'DEFAULT',
    updated_at         TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_by_user_id BIGINT         REFERENCES users (id),

    CONSTRAINT chk_pcm_cur_code CHECK (code ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_pcm_cur_rate CHECK (inr_per_unit > 0 AND inr_per_unit < 1000000),
    CONSTRAINT chk_pcm_cur_source CHECK (source IN ('DEFAULT', 'MANUAL', 'LIVE')),
    CONSTRAINT chk_pcm_cur_inr CHECK (code <> 'INR' OR inr_per_unit = 1)
);

-- starting rates are APPROXIMATE: press "Update live rates" on the PCM Settings tab, or type your own
INSERT INTO pcm_currencies (code, name, inr_per_unit) VALUES
 ('INR', 'Indian Rupee', 1),
 ('USD', 'US Dollar', 86),
 ('EUR', 'Euro', 98),
 ('GBP', 'British Pound', 115),
 ('AED', 'UAE Dirham', 23.4),
 ('SAR', 'Saudi Riyal', 22.9),
 ('SGD', 'Singapore Dollar', 66),
 ('AUD', 'Australian Dollar', 56),
 ('CAD', 'Canadian Dollar', 62),
 ('NZD', 'New Zealand Dollar', 51),
 ('CHF', 'Swiss Franc', 106),
 ('JPY', 'Japanese Yen', 0.58);

CREATE TABLE pcm_project_finance (
    project_id         BIGINT        PRIMARY KEY REFERENCES projects (id),
    billing_model      VARCHAR(10)   NOT NULL,
    currency           VARCHAR(3)    NOT NULL DEFAULT 'INR' REFERENCES pcm_currencies (code),  -- currency of the contract
    contract_value     NUMERIC(14,2) NOT NULL DEFAULT 0,  -- in "currency". FIXED: whole contract, MONTHLY: per month, HOURLY: rate per hour
    billable_hours     NUMERIC(8,2)  NOT NULL DEFAULT 0,  -- HOURLY only: hours billed per month
    start_month        DATE          NOT NULL,
    end_month          DATE,                              -- required for FIXED; empty = ongoing
    target_margin_pct  NUMERIC(5,2),                      -- empty = company default
    overhead_pct       NUMERIC(5,2),                      -- empty = company default
    notes              VARCHAR(500),
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_by_user_id BIGINT        REFERENCES users (id),

    CONSTRAINT chk_pcm_fin_model CHECK (billing_model IN ('FIXED', 'MONTHLY', 'HOURLY')),
    CONSTRAINT chk_pcm_fin_value CHECK (contract_value >= 0 AND contract_value <= 100000000000),
    CONSTRAINT chk_pcm_fin_hours CHECK (billable_hours >= 0 AND billable_hours <= 100000),
    CONSTRAINT chk_pcm_fin_months CHECK (start_month = date_trunc('month', start_month)::date
        AND (end_month IS NULL OR (end_month = date_trunc('month', end_month)::date AND end_month >= start_month))),
    CONSTRAINT chk_pcm_fin_fixed_end CHECK (billing_model <> 'FIXED' OR end_month IS NOT NULL),
    CONSTRAINT chk_pcm_fin_margin CHECK (target_margin_pct IS NULL OR (target_margin_pct >= 0 AND target_margin_pct < 100)),
    CONSTRAINT chk_pcm_fin_overhead CHECK (overhead_pct IS NULL OR (overhead_pct >= 0 AND overhead_pct <= 300))
);

CREATE TABLE pcm_allocations (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    project_id         BIGINT       NOT NULL REFERENCES projects (id),
    user_id            BIGINT       NOT NULL REFERENCES users (id),
    allocation_pct     NUMERIC(5,2) NOT NULL,
    from_month         DATE         NOT NULL,
    to_month           DATE,
    active             BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by_user_id BIGINT       REFERENCES users (id),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT chk_pcm_alloc_pct CHECK (allocation_pct > 0 AND allocation_pct <= 100),
    CONSTRAINT chk_pcm_alloc_months CHECK (from_month = date_trunc('month', from_month)::date
        AND (to_month IS NULL OR (to_month = date_trunc('month', to_month)::date AND to_month >= from_month)))
);
CREATE INDEX idx_pcm_alloc_project ON pcm_allocations (project_id) WHERE active;
CREATE INDEX idx_pcm_alloc_user ON pcm_allocations (user_id) WHERE active;

CREATE TABLE pcm_expenses (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    project_id         BIGINT        NOT NULL REFERENCES projects (id),
    category           VARCHAR(20)   NOT NULL,
    description        VARCHAR(200)  NOT NULL,
    amount             NUMERIC(12,2) NOT NULL,
    month              DATE          NOT NULL,             -- the month it is paid (first month when recurring)
    recurring          BOOLEAN       NOT NULL DEFAULT FALSE,  -- TRUE = every month from "month" until end_month (or the project end)
    end_month          DATE,
    active             BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by_user_id BIGINT        REFERENCES users (id),

    CONSTRAINT chk_pcm_exp_category CHECK (category IN ('TOOLS', 'LICENSE', 'INFRA', 'TRAVEL', 'HARDWARE', 'VENDOR', 'OTHER')),
    CONSTRAINT chk_pcm_exp_amount CHECK (amount > 0 AND amount <= 10000000000),
    CONSTRAINT chk_pcm_exp_text CHECK (btrim(description) <> ''),
    CONSTRAINT chk_pcm_exp_months CHECK (month = date_trunc('month', month)::date
        AND (end_month IS NULL OR (end_month = date_trunc('month', end_month)::date AND end_month >= month)))
);
CREATE INDEX idx_pcm_exp_project ON pcm_expenses (project_id) WHERE active;

INSERT INTO system_settings (setting_key, setting_value) VALUES
 ('pcm.overheadPct', '15'),
 ('pcm.targetMarginPct', '30'),
 ('pcm.gstPct', '18'),
 ('pcm.workingDays', '22'),
 ('pcm.hoursPerDay', '8')
ON CONFLICT (setting_key) DO NOTHING;
