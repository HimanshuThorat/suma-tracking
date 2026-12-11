package com.sumasoft.tracking.elm;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.common.DataCrypto;
import com.sumasoft.tracking.common.JsonSafe;
import com.sumasoft.tracking.rbac.RbacService;
import com.sumasoft.tracking.team.AssignmentRequest;
import com.sumasoft.tracking.team.TeamService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Time;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Step 50: Employee Lifecycle Management (ELM).
 *  - Add employee: the account is made with status ONBOARDING. Such a person cannot sign in, cannot be put on a project and is not
 *    shown in teams, attendance or rosters, until "Complete onboarding" makes them ACTIVE.
 *  - Onboarding: personal, employment, salary and bank (restricted), documents (restricted), work and access, assets, checklist.
 *  - Offboarding: exit details, interview, asset return, access removal (on the last working date, or now), final settlement, checklist.
 * Who: Super Admin, and roles with EMPLOYEE_LIFECYCLE. Salary, bank and documents: Super Admin and EMPLOYEE_SENSITIVE.
 * Only the Super Admin can change an Employee ID or a Suma Tracking role, approve an exit, or put someone on a project here.
 *
 * Where to change things later: the checklist items and labels are in ElmPage.jsx; the rules are in this file.
 */
@Service
public class ElmService {

    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final String MODULE = "EMPLOYEE_LIFECYCLE";
    static final String SENSITIVE = "EMPLOYEE_SENSITIVE";
    static final long MAX_DOC = 5L * 1024 * 1024;
    static final Set<String> DOC_TYPES = Set.of("AADHAAR", "PAN", "PASSPORT", "DRIVING_LICENCE", "RESUME", "EDUCATION", "PREVIOUS_EMPLOYMENT",
            "PHOTO", "OFFER_LETTER", "AGREEMENT", "RELIEVING_LETTER", "OTHER");
    static final Set<String> DOC_MIME = Set.of("application/pdf", "image/jpeg", "image/png", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    static final Set<String> EXIT_TYPES = Set.of("RESIGNATION", "TERMINATION", "CONTRACT_COMPLETED", "RETIREMENT", "ABSCONDING",
            "MUTUAL_SEPARATION", "INTERNAL_TRANSFER");

    private final AccessService access;
    private final RbacService rbac;
    private final AuditService audit;
    private final TeamService teams;
    private final JdbcTemplate jdbc;

    public ElmService(AccessService access, RbacService rbac, AuditService audit, TeamService teams, DataSource dataSource) {
        this.access = access;
        this.rbac = rbac;
        this.audit = audit;
        this.teams = teams;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    // ================================================================== access

    AuthenticatedUser allowed() {
        AuthenticatedUser me = access.current();
        if (!access.isSuperAdmin(me) && !rbac.has(me, MODULE)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin or HR can open Employee Lifecycle");
        }
        return me;
    }

    boolean sensitive(AuthenticatedUser me) {
        return access.isSuperAdmin(me) || rbac.has(me, SENSITIVE);
    }

    AuthenticatedUser sensitiveOnly() {
        AuthenticatedUser me = allowed();
        if (!sensitive(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Salary, bank and documents are only for the Super Admin and payroll");
        }
        return me;
    }

    private void ensureProfiles() {
        jdbc.update("INSERT INTO elm_profiles (user_id, date_of_joining, onboarding_status, mobile) SELECT u.id, "
                + "(u.created_at AT TIME ZONE 'Asia/Kolkata')::date, CASE WHEN u.status = 'ONBOARDING' THEN 'IN_PROGRESS' ELSE 'DONE' END, u.contact_number "
                + "FROM users u WHERE NOT EXISTS (SELECT 1 FROM elm_profiles p WHERE p.user_id = u.id)");
    }

    // ================================================================== directory

    @Transactional
    public Map<String, Object> list(String q, String filter) {
        AuthenticatedUser me = allowed();
        ensureProfiles();
        String stage = "CASE WHEN u.status = 'ONBOARDING' THEN 'ONBOARDING' WHEN EXISTS (SELECT 1 FROM elm_exits x WHERE x.user_id = u.id "
                + "AND x.status = 'IN_PROGRESS') THEN 'OFFBOARDING' WHEN u.status = 'ACTIVE' THEN 'ACTIVE' ELSE 'INACTIVE' END";
        StringBuilder sql = new StringBuilder("SELECT * FROM (SELECT u.id, u.employee_code, u.full_name, u.email, u.department, u.designation, r.name AS role_name, "
                + stage + " AS stage, p.date_of_joining, p.onboarding, p.employment_type, "
                + "(SELECT x.checklist FROM elm_exits x WHERE x.user_id = u.id AND x.status = 'IN_PROGRESS') AS exit_checklist, "
                + "(SELECT x.last_working_date FROM elm_exits x WHERE x.user_id = u.id AND x.status = 'IN_PROGRESS') AS last_working_date, "
                + "EXISTS (SELECT 1 FROM user_photos ph WHERE ph.user_id = u.id) AS has_photo "
                + "FROM users u JOIN roles r ON r.id = u.role_id LEFT JOIN elm_profiles p ON p.user_id = u.id) t WHERE TRUE");
        List<Object> args = new ArrayList<>();
        String f = filter == null ? "ALL" : filter.trim().toUpperCase(Locale.ROOT);
        if (Set.of("ACTIVE", "ONBOARDING", "OFFBOARDING", "INACTIVE").contains(f)) {
            sql.append(" AND stage = ?");
            args.add(f);
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("%", "").replace("_", "") + "%";
            sql.append(" AND (lower(full_name) LIKE ? OR lower(employee_code) LIKE ? OR lower(email) LIKE ? OR lower(coalesce(department,'')) LIKE ?)");
            for (int i = 0; i < 4; i++) {
                args.add(like);
            }
        }
        sql.append(" ORDER BY CASE stage WHEN 'ONBOARDING' THEN 0 WHEN 'OFFBOARDING' THEN 1 WHEN 'ACTIVE' THEN 2 ELSE 3 END, lower(full_name) LIMIT 2000");
        List<Map<String, Object>> people = JsonSafe.rows(jdbc.queryForList(sql.toString(), args.toArray()));
        Map<String, Object> s = jdbc.queryForMap("SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE status = 'ACTIVE') AS active, "
                + "COUNT(*) FILTER (WHERE status = 'ONBOARDING') AS onboarding, COUNT(*) FILTER (WHERE status = 'INACTIVE') AS inactive, "
                + "(SELECT COUNT(*) FROM elm_exits WHERE status = 'IN_PROGRESS') AS offboarding FROM users");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", s);
        out.put("people", people);
        out.put("canSensitive", sensitive(me));
        out.put("superAdmin", access.isSuperAdmin(me));
        return out;
    }

    /** Lists for the forms: roles, managers, clients, projects. */
    @Transactional(readOnly = true)
    public Map<String, Object> options() {
        allowed();
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("roles", jdbc.queryForList("SELECT code, name FROM roles ORDER BY sort_order"));
        o.put("managers", jdbc.queryForList("SELECT id, full_name AS name, employee_code AS code FROM users WHERE status = 'ACTIVE' ORDER BY lower(full_name)"));
        o.put("clients", jdbc.queryForList("SELECT id, client_name AS name FROM clients WHERE status = 'ACTIVE' ORDER BY lower(client_name)"));
        o.put("projects", jdbc.queryForList("SELECT p.id, p.project_name AS name, p.client_id AS \"clientId\" FROM projects p WHERE p.status = 'ACTIVE' "
                + "ORDER BY lower(p.project_name)"));
        o.put("dataKeyReady", DataCrypto.ready());
        return o;
    }

    // ================================================================== add employee (onboarding starts)

    public record NewEmployee(String employeeCode, String firstName, String middleName, String lastName, String email, String roleCode,
                              String department, String designation, String dateOfJoining, String employmentType, Long reportingManagerId) {
    }

    @Transactional
    public Map<String, Object> create(NewEmployee f) {
        AuthenticatedUser me = allowed();
        String code = required(f.employeeCode(), "Employee ID", 30);
        if (!code.matches("^[A-Za-z0-9][A-Za-z0-9_./-]{0,29}$")) {
            throw bad("Employee ID can have letters, numbers and - _ . / only");
        }
        String first = required(f.firstName(), "First name", 60);
        String last = required(f.lastName(), "Last name", 60);
        String middle = clean(f.middleName(), 60);
        String email = required(f.email(), "Official email", 254).toLowerCase(Locale.ROOT);
        if (!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw bad("Official email is not valid");
        }
        uniqueCode(code, null);
        uniqueEmail(email, null);
        String role = f.roleCode() == null ? "L1_SUPPORT" : f.roleCode().trim().toUpperCase(Locale.ROOT);
        if ("SUPER_ADMIN".equals(role) && !access.isSuperAdmin(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can make another Super Admin");
        }
        List<Long> roleId = jdbc.queryForList("SELECT id FROM roles WHERE code = ?", Long.class, role);
        if (roleId.isEmpty()) {
            throw bad("Choose a Suma Tracking role");
        }
        LocalDate doj = date(f.dateOfJoining(), "Date of joining", true);
        String type = employmentType(f.employmentType());
        Long manager = activeUser(f.reportingManagerId(), "Reporting manager");
        String full = (first + " " + (middle == null ? "" : middle + " ") + last).trim();
        Long id = jdbc.queryForObject("INSERT INTO users (employee_code, full_name, email, role_id, department, designation, reporting_manager_id, "
                        + "status) VALUES (?, ?, ?, ?, ?, ?, ?, 'ONBOARDING') RETURNING id", Long.class,
                code, full, email, roleId.get(0), clean(f.department(), 100), clean(f.designation(), 100), manager);
        jdbc.update("INSERT INTO elm_profiles (user_id, first_name, middle_name, last_name, employment_type, date_of_joining, onboarding_status, "
                + "onboarding, updated_by_user_id) VALUES (?, ?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?) ON CONFLICT (user_id) DO NOTHING",
                id, first, middle, last, type, Date.valueOf(doj), "{\"employeeId\":\"" + LocalDate.now(ZONE) + "\"}", me.userId());
        audit.record("ELM_EMPLOYEE_ADDED", "USER", id, null, null, null, Map.of("employeeCode", code, "role", role));
        return person(id);
    }

    // ================================================================== one employee

    @Transactional
    public Map<String, Object> person(long id) {
        AuthenticatedUser me = allowed();
        ensureProfiles();
        List<Map<String, Object>> u = jdbc.queryForList("SELECT u.id, u.employee_code, u.full_name, u.email, u.contact_number, u.department, "
                + "u.designation, u.status, u.shift_start, u.shift_end, u.weekly_off, u.reporting_manager_id, u.created_at, u.last_login_at, "
                + "u.password_hash IS NOT NULL AS has_password, r.code AS role_code, r.name AS role_name, m.full_name AS manager_name "
                + "FROM users u JOIN roles r ON r.id = u.role_id LEFT JOIN users m ON m.id = u.reporting_manager_id WHERE u.id = ?", id);
        if (u.isEmpty()) {
            throw AccessService.notFound("Employee not found");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user", JsonSafe.row(u.get(0)));
        out.put("profile", JsonSafe.row(jdbc.queryForMap("SELECT p.*, tl.full_name AS team_leader_name, c.client_name AS planned_client, "
                + "pr.project_name AS planned_project, ob.full_name AS onboarded_by FROM elm_profiles p LEFT JOIN users tl ON tl.id = p.team_leader_id "
                + "LEFT JOIN clients c ON c.id = p.planned_client_id LEFT JOIN projects pr ON pr.id = p.planned_project_id "
                + "LEFT JOIN users ob ON ob.id = p.onboarded_by_user_id WHERE p.user_id = ?", id)));
        out.put("assets", JsonSafe.rows(jdbc.queryForList("SELECT * FROM elm_assets WHERE user_id = ? ORDER BY issue_date DESC NULLS LAST, id DESC", id)));
        out.put("exits", JsonSafe.rows(jdbc.queryForList("SELECT x.*, a.full_name AS approved_by, c.full_name AS completed_by FROM elm_exits x "
                + "LEFT JOIN users a ON a.id = x.approved_by_user_id LEFT JOIN users c ON c.id = x.completed_by_user_id WHERE x.user_id = ? "
                + "ORDER BY x.created_at DESC", id)));
        out.put("projects", JsonSafe.rows(jdbc.queryForList("SELECT pa.project_id AS \"projectId\", p.project_name AS project, c.client_name AS client, "
                + "pa.project_role AS \"projectRole\", pa.support_level AS \"supportLevel\" FROM project_assignments pa JOIN projects p ON p.id = pa.project_id "
                + "JOIN clients c ON c.id = p.client_id WHERE pa.user_id = ? AND pa.active ORDER BY p.project_name", id)));
        boolean sens = sensitive(me);
        out.put("canSensitive", sens);
        out.put("superAdmin", access.isSuperAdmin(me));
        if (sens) {
            List<Map<String, Object>> s = jdbc.queryForList("SELECT basic, hra, special_allowance, other_allowances, pf_deduction, professional_tax, "
                    + "other_deductions, pay_cycle, effective_date, bank_holder, bank_name, account_last4, ifsc, account_encrypted IS NOT NULL AS has_account, "
                    + "updated_at FROM elm_salary WHERE user_id = ?", id);
            out.put("salary", s.isEmpty() ? null : JsonSafe.row(s.get(0)));
            out.put("documents", JsonSafe.rows(jdbc.queryForList("SELECT d.id, d.doc_type, d.file_name, d.content_type, d.size_bytes, d.note, d.verified, "
                    + "d.verified_at, v.full_name AS verified_by, d.uploaded_at, up.full_name AS uploaded_by FROM elm_documents d "
                    + "LEFT JOIN users v ON v.id = d.verified_by_user_id LEFT JOIN users up ON up.id = d.uploaded_by_user_id "
                    + "WHERE d.user_id = ? AND d.active ORDER BY d.uploaded_at DESC", id)));
            out.put("dataKeyReady", DataCrypto.ready());
        }
        return out;
    }

    public record Personal(String firstName, String middleName, String lastName, String dateOfBirth, String gender, String personalEmail,
                           String mobile, String alternateMobile, String currentAddress, String permanentAddress, String emergencyName,
                           String emergencyNumber, String emergencyRelation) {
    }

    @Transactional
    public Map<String, Object> savePersonal(long id, Personal f) {
        AuthenticatedUser me = allowed();
        exists(id);
        String first = required(f.firstName(), "First name", 60);
        String last = required(f.lastName(), "Last name", 60);
        String middle = clean(f.middleName(), 60);
        LocalDate dob = date(f.dateOfBirth(), "Date of birth", false);
        if (dob != null && dob.isAfter(LocalDate.now(ZONE).minusYears(14))) {
            throw bad("Check the date of birth");
        }
        String pemail = clean(f.personalEmail(), 254);
        if (pemail != null && !pemail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw bad("Personal email is not valid");
        }
        String mobile = phone(f.mobile(), "Mobile number");
        jdbc.update("UPDATE elm_profiles SET first_name = ?, middle_name = ?, last_name = ?, date_of_birth = ?, gender = ?, personal_email = ?, "
                        + "mobile = ?, alternate_mobile = ?, current_address = ?, permanent_address = ?, emergency_name = ?, emergency_number = ?, "
                        + "emergency_relation = ?, updated_at = now(), updated_by_user_id = ? WHERE user_id = ?",
                first, middle, last, dob == null ? null : Date.valueOf(dob), clean(f.gender(), 20), pemail, mobile,
                phone(f.alternateMobile(), "Alternate mobile"), clean(f.currentAddress(), 500), clean(f.permanentAddress(), 500),
                clean(f.emergencyName(), 150), phone(f.emergencyNumber(), "Emergency contact number"), clean(f.emergencyRelation(), 50), me.userId(), id);
        String full = (first + " " + (middle == null ? "" : middle + " ") + last).trim();
        jdbc.update("UPDATE users SET full_name = ?, contact_number = COALESCE(?, contact_number), updated_at = now(), version = version + 1 WHERE id = ?",
                full, mobile, id);
        audit.record("ELM_PERSONAL_SAVED", "USER", id, null, null, null, Map.of("saved", true));
        return person(id);
    }

    public record Employment(String employeeCode, String email, String department, String designation, String roleCode, String employmentType,
                             String dateOfJoining, Long reportingManagerId, Long teamLeaderId, Long plannedClientId, Long plannedProjectId,
                             String workLocation, Integer probationMonths, String probationEnd, String confirmationDate, String grade, Integer noticeDays) {
    }

    @Transactional
    public Map<String, Object> saveEmployment(long id, Employment f) {
        AuthenticatedUser me = allowed();
        exists(id);
        Map<String, Object> cur = jdbc.queryForMap("SELECT u.employee_code, u.email, r.code AS role_code FROM users u JOIN roles r ON r.id = u.role_id "
                + "WHERE u.id = ?", id);
        String code = required(f.employeeCode(), "Employee ID", 30);
        if (!code.equals(cur.get("employee_code"))) {
            if (!access.isSuperAdmin(me)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can change an Employee ID");
            }
            if (!code.matches("^[A-Za-z0-9][A-Za-z0-9_./-]{0,29}$")) {
                throw bad("Employee ID can have letters, numbers and - _ . / only");
            }
            uniqueCode(code, id);
        }
        String email = required(f.email(), "Official email", 254).toLowerCase(Locale.ROOT);
        if (!email.equalsIgnoreCase((String) cur.get("email"))) {
            if (!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
                throw bad("Official email is not valid");
            }
            uniqueEmail(email, id);
        }
        String role = f.roleCode() == null ? (String) cur.get("role_code") : f.roleCode().trim().toUpperCase(Locale.ROOT);
        if (!role.equals(cur.get("role_code")) && !access.isSuperAdmin(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can change the Suma Tracking role");
        }
        List<Long> roleId = jdbc.queryForList("SELECT id FROM roles WHERE code = ?", Long.class, role);
        if (roleId.isEmpty()) {
            throw bad("Choose a Suma Tracking role");
        }
        if (f.reportingManagerId() != null && f.reportingManagerId() == id) {
            throw bad("An employee cannot report to themselves");
        }
        Long manager = activeUser(f.reportingManagerId(), "Reporting manager");
        Long leader = activeUser(f.teamLeaderId(), "Team Leader");
        LocalDate doj = date(f.dateOfJoining(), "Date of joining", true);
        Integer prob = f.probationMonths();
        if (prob != null && (prob < 0 || prob > 24)) {
            throw bad("Probation must be 0 to 24 months");
        }
        LocalDate probEnd = date(f.probationEnd(), "Probation end date", false);
        if (probEnd == null && prob != null && prob > 0) {
            probEnd = doj.plusMonths(prob);
        }
        Integer notice = f.noticeDays();
        if (notice != null && (notice < 0 || notice > 365)) {
            throw bad("Notice period must be 0 to 365 days");
        }
        String loc = f.workLocation() == null || f.workLocation().isBlank() ? null : f.workLocation().trim().toUpperCase(Locale.ROOT);
        if (loc != null && !Set.of("OFFICE", "REMOTE", "HYBRID").contains(loc)) {
            throw bad("Work location must be Office, Remote or Hybrid");
        }
        jdbc.update("UPDATE users SET employee_code = ?, email = ?, department = ?, designation = ?, role_id = ?, reporting_manager_id = ?, "
                        + "updated_at = now(), version = version + 1 WHERE id = ?", code, email, clean(f.department(), 100), clean(f.designation(), 100),
                roleId.get(0), manager, id);
        jdbc.update("UPDATE elm_profiles SET employment_type = ?, date_of_joining = ?, team_leader_id = ?, planned_client_id = ?, planned_project_id = ?, "
                        + "work_location = ?, probation_months = ?, probation_end = ?, confirmation_date = ?, grade = ?, notice_days = ?, "
                        + "updated_at = now(), updated_by_user_id = ? WHERE user_id = ?", employmentType(f.employmentType()), Date.valueOf(doj), leader,
                f.plannedClientId(), f.plannedProjectId(), loc, prob, probEnd == null ? null : Date.valueOf(probEnd),
                dateSql(date(f.confirmationDate(), "Confirmation date", false)), clean(f.grade(), 20), notice, me.userId(), id);
        jdbc.update("UPDATE employee_journey SET joined_on = ? WHERE user_id = ?", Date.valueOf(doj), id);
        audit.record("ELM_EMPLOYMENT_SAVED", "USER", id, null, null, null, Map.of("employeeCode", code, "role", role,
                "codeChanged", !code.equals(cur.get("employee_code"))));
        return person(id);
    }

    public record WorkAccess(Boolean companyEmailCreated, Boolean systemAccount, String teamName, String shiftStart, String shiftEnd,
                             String weeklyOff, Boolean attendanceTracking, Boolean vpnAccess, String accessApproval) {
    }

    @Transactional
    public Map<String, Object> saveAccess(long id, WorkAccess f) {
        AuthenticatedUser me = allowed();
        exists(id);
        LocalTime s = time(f.shiftStart(), "Shift start");
        LocalTime e = time(f.shiftEnd(), "Shift end");
        if ((s == null) != (e == null)) {
            throw bad("Give both the shift start and end, or neither");
        }
        String off = f.weeklyOff() == null || f.weeklyOff().isBlank() ? null : f.weeklyOff().trim().toUpperCase(Locale.ROOT);
        if (off != null && !off.matches("^(MON|TUE|WED|THU|FRI|SAT|SUN)(,(MON|TUE|WED|THU|FRI|SAT|SUN)){0,6}$")) {
            throw bad("Weekly off must look like SAT,SUN");
        }
        String approval = "APPROVED".equalsIgnoreCase(f.accessApproval()) ? "APPROVED" : "PENDING";
        if ("APPROVED".equals(approval) && !access.isSuperAdmin(me)) {
            String was = jdbc.queryForObject("SELECT access_approval FROM elm_profiles WHERE user_id = ?", String.class, id);
            if (!"APPROVED".equals(was)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can approve access");
            }
        }
        jdbc.update("UPDATE users SET shift_start = ?, shift_end = ?, weekly_off = ?, updated_at = now(), version = version + 1 WHERE id = ?",
                s == null ? null : Time.valueOf(s), e == null ? null : Time.valueOf(e), off, id);
        jdbc.update("UPDATE elm_profiles SET company_email_created = ?, system_account = ?, team_name = ?, attendance_tracking = ?, vpn_access = ?, "
                        + "access_approval = ?, updated_at = now(), updated_by_user_id = ? WHERE user_id = ?", Boolean.TRUE.equals(f.companyEmailCreated()),
                !Boolean.FALSE.equals(f.systemAccount()), clean(f.teamName(), 100), !Boolean.FALSE.equals(f.attendanceTracking()),
                Boolean.TRUE.equals(f.vpnAccess()), approval, me.userId(), id);
        audit.record("ELM_ACCESS_SAVED", "USER", id, null, null, null, Map.of("approval", approval));
        return person(id);
    }

    public record Salary(Double basic, Double hra, Double specialAllowance, Double otherAllowances, Double pfDeduction, Double professionalTax,
                         Double otherDeductions, String payCycle, String effectiveDate, String bankHolder, String bankName, String accountNumber,
                         String ifsc, Boolean alsoPcm, Double pcmExtraMonthly) {
    }

    @Transactional
    public Map<String, Object> saveSalary(long id, Salary f) {
        AuthenticatedUser me = sensitiveOnly();
        exists(id);
        double basic = money(f.basic());
        double hra = money(f.hra());
        double special = money(f.specialAllowance());
        double other = money(f.otherAllowances());
        String cycle = "WEEKLY".equalsIgnoreCase(f.payCycle()) ? "WEEKLY" : "MONTHLY";
        LocalDate eff = date(f.effectiveDate(), "Salary effective date", false);
        String ifsc = f.ifsc() == null || f.ifsc().isBlank() ? null : f.ifsc().trim().toUpperCase(Locale.ROOT);
        if (ifsc != null && !ifsc.matches("^[A-Z]{4}0[A-Z0-9]{6}$")) {
            throw bad("IFSC must look like HDFC0001234");
        }
        String enc = null;
        String last4 = null;
        boolean newAccount = f.accountNumber() != null && !f.accountNumber().isBlank();
        if (newAccount) {
            String acc = f.accountNumber().replaceAll("\\s", "");
            if (!acc.matches("^[0-9]{6,20}$")) {
                throw bad("Account number must be 6 to 20 digits");
            }
            if (!DataCrypto.ready()) {
                throw bad("The data key is missing, so the account number cannot be saved safely. Restart with the Step 50 start script.");
            }
            enc = DataCrypto.encrypt(acc);
            last4 = acc.substring(acc.length() - 4);
        }
        jdbc.update("INSERT INTO elm_salary (user_id, basic, hra, special_allowance, other_allowances, pf_deduction, professional_tax, other_deductions, "
                        + "pay_cycle, effective_date, bank_holder, bank_name, account_encrypted, account_last4, ifsc, updated_by_user_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (user_id) DO UPDATE SET basic = EXCLUDED.basic, hra = EXCLUDED.hra, "
                        + "special_allowance = EXCLUDED.special_allowance, other_allowances = EXCLUDED.other_allowances, pf_deduction = EXCLUDED.pf_deduction, "
                        + "professional_tax = EXCLUDED.professional_tax, other_deductions = EXCLUDED.other_deductions, pay_cycle = EXCLUDED.pay_cycle, "
                        + "effective_date = EXCLUDED.effective_date, bank_holder = EXCLUDED.bank_holder, bank_name = EXCLUDED.bank_name, "
                        + "account_encrypted = COALESCE(EXCLUDED.account_encrypted, elm_salary.account_encrypted), "
                        + "account_last4 = COALESCE(EXCLUDED.account_last4, elm_salary.account_last4), ifsc = EXCLUDED.ifsc, updated_at = now(), "
                        + "updated_by_user_id = EXCLUDED.updated_by_user_id",
                id, basic, hra, special, other, money(f.pfDeduction()), money(f.professionalTax()), money(f.otherDeductions()), cycle, dateSql(eff),
                clean(f.bankHolder(), 150), clean(f.bankName(), 100), enc, last4, ifsc, me.userId());
        if (Boolean.TRUE.equals(f.alsoPcm())) {
            LocalDate from = (eff == null ? LocalDate.now(ZONE) : eff).withDayOfMonth(1);
            double gross = basic + hra + special + other;
            jdbc.update("INSERT INTO pcm_employee_costs (user_id, effective_from, monthly_ctc, extra_monthly, note, created_by_user_id) VALUES (?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT (user_id, effective_from) DO UPDATE SET monthly_ctc = EXCLUDED.monthly_ctc, extra_monthly = EXCLUDED.extra_monthly, "
                            + "note = EXCLUDED.note", id, Date.valueOf(from), Math.round(gross * 100) / 100.0, money(f.pcmExtraMonthly()),
                    "From Employee Lifecycle", me.userId());
        }
        // amounts are never written to the audit log
        audit.record("ELM_SALARY_SAVED", "USER", id, null, null, null, Map.of("bankAccountChanged", newAccount, "alsoPcm", Boolean.TRUE.equals(f.alsoPcm())));
        return person(id);
    }

    /** Shows the full account number once (written in the audit log). */
    @Transactional(readOnly = true)
    public Map<String, Object> revealAccount(long id) {
        sensitiveOnly();
        List<String> enc = jdbc.queryForList("SELECT account_encrypted FROM elm_salary WHERE user_id = ?", String.class, id);
        String plain = enc.isEmpty() ? null : DataCrypto.decrypt(enc.get(0));
        if (plain == null) {
            throw bad("The account number cannot be read (not saved, or the data key is different)");
        }
        audit.record("ELM_BANK_ACCOUNT_VIEWED", "USER", id, null, null, null, Map.of("viewed", true));
        return Map.of("accountNumber", plain);
    }

    // ================================================================== documents

    @Transactional
    public Map<String, Object> upload(long id, String docType, String note, MultipartFile file) {
        AuthenticatedUser me = sensitiveOnly();
        exists(id);
        String type = docType == null ? "" : docType.trim().toUpperCase(Locale.ROOT);
        if (!DOC_TYPES.contains(type)) {
            throw bad("Choose the type of document");
        }
        if (file == null || file.isEmpty()) {
            throw bad("Choose a file");
        }
        if (file.getSize() > MAX_DOC) {
            throw bad("The file is bigger than 5 MB");
        }
        String mime = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        if (!DOC_MIME.contains(mime)) {
            throw bad("Upload a PDF, JPG, PNG or Word file");
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException e) {
            throw bad("Could not read the file");
        }
        if (!magicOk(mime, data)) {
            throw bad("The file does not look like a real " + mime.replace("application/", "").replace("image/", "") + " file");
        }
        String name = file.getOriginalFilename() == null ? "document" : file.getOriginalFilename().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        jdbc.update("INSERT INTO elm_documents (user_id, doc_type, file_name, content_type, size_bytes, data, note, uploaded_by_user_id) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", id, type, name.length() > 200 ? name.substring(0, 200) : name, mime, data.length, data,
                clean(note, 300), me.userId());
        audit.record("ELM_DOCUMENT_UPLOADED", "USER", id, null, null, null, Map.of("type", type));
        return person(id);
    }

    public record Doc(String name, String contentType, byte[] data) {
    }

    @Transactional(readOnly = true)
    public Doc download(long docId) {
        sensitiveOnly();
        List<Map<String, Object>> d = jdbc.queryForList("SELECT user_id, file_name, content_type, data, doc_type FROM elm_documents WHERE id = ? AND active", docId);
        if (d.isEmpty()) {
            throw AccessService.notFound("Document not found");
        }
        audit.record("ELM_DOCUMENT_VIEWED", "USER", ((Number) d.get(0).get("user_id")).longValue(), null, null, null,
                Map.of("type", d.get(0).get("doc_type"), "document", docId));
        return new Doc((String) d.get(0).get("file_name"), (String) d.get(0).get("content_type"), (byte[]) d.get(0).get("data"));
    }

    @Transactional
    public Map<String, Object> documentAction(long docId, String action) {
        AuthenticatedUser me = sensitiveOnly();
        List<Long> owner = jdbc.queryForList("SELECT user_id FROM elm_documents WHERE id = ? AND active", Long.class, docId);
        if (owner.isEmpty()) {
            throw AccessService.notFound("Document not found");
        }
        if ("verify".equals(action)) {
            jdbc.update("UPDATE elm_documents SET verified = TRUE, verified_at = now(), verified_by_user_id = ? WHERE id = ?", me.userId(), docId);
        } else {
            jdbc.update("UPDATE elm_documents SET active = FALSE WHERE id = ?", docId);
        }
        audit.record("verify".equals(action) ? "ELM_DOCUMENT_VERIFIED" : "ELM_DOCUMENT_REMOVED", "USER", owner.get(0), null, null, null,
                Map.of("document", docId));
        return person(owner.get(0));
    }

    private static boolean magicOk(String mime, byte[] b) {
        if (b.length < 4) {
            return false;
        }
        return switch (mime) {
            case "application/pdf" -> b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F';
            case "image/jpeg" -> (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8;
            case "image/png" -> (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
            case "application/msword" -> (b[0] & 0xFF) == 0xD0 && (b[1] & 0xFF) == 0xCF;
            default -> b[0] == 'P' && b[1] == 'K';
        };
    }

    // ================================================================== assets

    public record Asset(Long id, String assetType, String assetCode, String brand, String model, String serialNumber, String issueDate,
                        String conditionIssued, String accessories, String status, String expectedReturn, String returnedOn,
                        String conditionReturned, String note) {
    }

    @Transactional
    public Map<String, Object> saveAsset(long userId, Asset f) {
        AuthenticatedUser me = allowed();
        exists(userId);
        String type = required(f.assetType(), "Asset type", 30);
        String status = f.status() == null ? "ASSIGNED" : f.status().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ASSIGNED", "RETURNED", "PENDING", "MISSING", "DAMAGED").contains(status)) {
            throw bad("Unknown asset status");
        }
        LocalDate returned = date(f.returnedOn(), "Returned on", false);
        if ("RETURNED".equals(status) && returned == null) {
            returned = LocalDate.now(ZONE);
        }
        Object[] v = {type, clean(f.assetCode(), 50), clean(f.brand(), 60), clean(f.model(), 80), clean(f.serialNumber(), 80),
                dateSql(date(f.issueDate(), "Issue date", false)), clean(f.conditionIssued(), 20), clean(f.accessories(), 200), status,
                dateSql(date(f.expectedReturn(), "Return expected", false)), dateSql(returned), clean(f.conditionReturned(), 20), clean(f.note(), 300),
                me.userId()};
        if (f.id() == null) {
            Object[] all = java.util.Arrays.copyOf(v, v.length + 1);
            all[v.length] = userId;
            jdbc.update("INSERT INTO elm_assets (asset_type, asset_code, brand, model, serial_number, issue_date, condition_issued, accessories, status, "
                    + "expected_return, returned_on, condition_returned, note, updated_by_user_id, user_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", all);
        } else {
            Object[] all = java.util.Arrays.copyOf(v, v.length + 2);
            all[v.length] = f.id();
            all[v.length + 1] = userId;
            int n = jdbc.update("UPDATE elm_assets SET asset_type = ?, asset_code = ?, brand = ?, model = ?, serial_number = ?, issue_date = ?, "
                    + "condition_issued = ?, accessories = ?, status = ?, expected_return = ?, returned_on = ?, condition_returned = ?, note = ?, "
                    + "updated_by_user_id = ?, updated_at = now() WHERE id = ? AND user_id = ?", all);
            if (n == 0) {
                throw AccessService.notFound("Asset not found");
            }
        }
        audit.record("ELM_ASSET_SAVED", "USER", userId, null, null, null, Map.of("type", type, "status", status));
        return person(userId);
    }

    // ================================================================== onboarding checklist and completion

    public record Checklist(String checklist) {
    }

    @Transactional
    public Map<String, Object> saveOnboarding(long id, Checklist f) {
        AuthenticatedUser me = allowed();
        exists(id);
        jdbc.update("UPDATE elm_profiles SET onboarding = ?, updated_at = now(), updated_by_user_id = ? WHERE user_id = ?", json(f.checklist()), me.userId(), id);
        return person(id);
    }

    /** The person becomes ACTIVE: can sign in (after the first password), can be put on projects, is seen everywhere. */
    @Transactional
    public Map<String, Object> completeOnboarding(long id) {
        AuthenticatedUser me = allowed();
        exists(id);
        String status = jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String.class, id);
        if (!"ONBOARDING".equals(status)) {
            throw bad("This employee is not in onboarding");
        }
        Map<String, Object> p = jdbc.queryForMap("SELECT date_of_joining, employment_type FROM elm_profiles WHERE user_id = ?", id);
        LocalDate doj = p.get("date_of_joining") == null ? LocalDate.now(ZONE) : ((Date) p.get("date_of_joining")).toLocalDate();
        jdbc.update("UPDATE users SET status = 'ACTIVE', updated_at = now(), version = version + 1 WHERE id = ?", id);
        jdbc.update("UPDATE elm_profiles SET onboarding_status = 'DONE', onboarded_at = now(), onboarded_by_user_id = ?, updated_at = now() WHERE user_id = ?",
                me.userId(), id);
        jdbc.update("INSERT INTO employee_journey (user_id, joined_on, exit_status) VALUES (?, ?, 'NONE') ON CONFLICT (user_id) DO UPDATE SET "
                + "joined_on = EXCLUDED.joined_on, exit_status = 'NONE'", id, Date.valueOf(doj));
        int moved = jdbc.update("UPDATE journey_events SET event_date = ? WHERE user_id = ? AND kind = 'JOINED'", Date.valueOf(doj), id);
        if (moved == 0) {
            jdbc.update("INSERT INTO journey_events (user_id, event_date, kind, title, detail, created_by_user_id) VALUES (?, ?, 'JOINED', 'Joined Suma Soft', ?, ?)",
                    id, Date.valueOf(doj), "Onboarding completed", me.userId());
        }
        audit.record("ELM_ONBOARDING_COMPLETED", "USER", id, null, null, null, Map.of("dateOfJoining", doj.toString()));
        return person(id);
    }

    public record Assign(Long projectId, String projectRole, String supportLevel) {
    }

    /** Puts an onboarded employee on a project (Super Admin). */
    @Transactional
    public Map<String, Object> assign(long id, Assign f) {
        AuthenticatedUser me = allowed();
        if (!access.isSuperAdmin(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can give a project here");
        }
        if (f == null || f.projectId() == null) {
            throw bad("Choose a project");
        }
        String status = jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String.class, id);
        if ("ONBOARDING".equals(status)) {
            throw bad("Complete onboarding first. Then the employee can be put on a project.");
        }
        teams.assign(f.projectId(), new AssignmentRequest(id, f.projectRole() == null ? "MEMBER" : f.projectRole(),
                f.supportLevel() == null || f.supportLevel().isBlank() ? null : f.supportLevel()));
        return person(id);
    }

    // ================================================================== offboarding

    public record StartExit(String initiatedOn, String lastWorkingDate, String exitType, String reason, Integer noticeDays, String noticeServed) {
    }

    @Transactional
    public Map<String, Object> startExit(long id, StartExit f) {
        AuthenticatedUser me = allowed();
        exists(id);
        if (me.userId() == id) {
            throw bad("You cannot start your own offboarding");
        }
        String type = f.exitType() == null ? "" : f.exitType().trim().toUpperCase(Locale.ROOT);
        if (!EXIT_TYPES.contains(type)) {
            throw bad("Choose the exit type");
        }
        LocalDate init = date(f.initiatedOn(), "Exit initiation date", true);
        LocalDate lwd = date(f.lastWorkingDate(), "Last working date", false);
        if (lwd != null && lwd.isBefore(init)) {
            throw bad("The last working date cannot be before the initiation date");
        }
        Long open = jdbc.queryForObject("SELECT COUNT(*) FROM elm_exits WHERE user_id = ? AND status = 'IN_PROGRESS'", Long.class, id);
        if (open != null && open > 0) {
            throw bad("Offboarding has already started for this employee");
        }
        Integer notice = f.noticeDays();
        if (notice == null) {
            notice = jdbc.queryForObject("SELECT notice_days FROM elm_profiles WHERE user_id = ?", Integer.class, id);
        }
        jdbc.update("INSERT INTO elm_exits (user_id, initiated_on, last_working_date, exit_type, reason, notice_days, notice_served, checklist, "
                        + "created_by_user_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", id, Date.valueOf(init), dateSql(lwd), type, clean(f.reason(), 1000),
                notice, served(f.noticeServed()), "{\"recorded\":\"" + LocalDate.now(ZONE) + "\"}", me.userId());
        if (!"INTERNAL_TRANSFER".equals(type)) {
            jdbc.update("INSERT INTO employee_journey (user_id, exit_status, resigned_on, last_working_day, exit_type, exit_reason) VALUES (?, 'NOTICE', ?, ?, ?, ?) "
                            + "ON CONFLICT (user_id) DO UPDATE SET exit_status = 'NOTICE', resigned_on = EXCLUDED.resigned_on, "
                            + "last_working_day = EXCLUDED.last_working_day, exit_type = EXCLUDED.exit_type, exit_reason = EXCLUDED.exit_reason",
                    id, Date.valueOf(init), dateSql(lwd), journeyType(type), clean(f.reason(), 1000));
            jdbc.update("INSERT INTO journey_events (user_id, event_date, kind, title, detail, created_by_user_id) VALUES (?, ?, 'NOTICE', ?, ?, ?)",
                    id, Date.valueOf(init), "Offboarding started: " + label(type), lwd == null ? null : "Last working date " + lwd, me.userId());
        }
        audit.record("ELM_OFFBOARDING_STARTED", "USER", id, null, null, null, Map.of("type", type));
        return person(id);
    }

    public record ExitForm(String lastWorkingDate, String exitType, String reason, Integer noticeDays, String noticeServed,
                           Boolean interviewDone, String interviewDate, String interviewReason, Integer ratingEnvironment, String managementFeedback,
                           Integer ratingSalary, String suggestions, String rehire, String accessItems, String accessMode,
                           Double pendingSalary, Double uplDeduction, Double noticeRecovery, Double incentives, Double reimbursements,
                           Double otherDeductions, Double gratuity, Double leaveEncashment, String settlementStatus, String paymentDate,
                           String paymentReference, String checklist) {
    }

    @Transactional
    public Map<String, Object> saveExit(long exitId, ExitForm f) {
        AuthenticatedUser me = allowed();
        Map<String, Object> x = exit(exitId);
        long uid = ((Number) x.get("user_id")).longValue();
        String type = f.exitType() == null ? (String) x.get("exit_type") : f.exitType().trim().toUpperCase(Locale.ROOT);
        if (!EXIT_TYPES.contains(type)) {
            throw bad("Choose the exit type");
        }
        LocalDate lwd = date(f.lastWorkingDate(), "Last working date", false);
        jdbc.update("UPDATE elm_exits SET last_working_date = ?, exit_type = ?, reason = ?, notice_days = ?, notice_served = ?, interview_done = ?, "
                        + "interview_date = ?, interview_reason = ?, rating_environment = ?, management_feedback = ?, rating_salary = ?, suggestions = ?, "
                        + "rehire = ?, access_items = ?, access_mode = ?, checklist = ?, updated_at = now() WHERE id = ?",
                dateSql(lwd), type, clean(f.reason(), 1000), f.noticeDays(), served(f.noticeServed()), Boolean.TRUE.equals(f.interviewDone()),
                dateSql(date(f.interviewDate(), "Interview date", false)), clean(f.interviewReason(), 1000), rating(f.ratingEnvironment()),
                clean(f.managementFeedback(), 1000), rating(f.ratingSalary()), clean(f.suggestions(), 1000), rehire(f.rehire()), json(f.accessItems()),
                "IMMEDIATE".equalsIgnoreCase(f.accessMode()) ? "IMMEDIATE" : "SCHEDULED", json(f.checklist()), exitId);
        if (sensitive(me)) {
            String st = "PAID".equalsIgnoreCase(f.settlementStatus()) ? "PAID" : "PENDING";
            jdbc.update("UPDATE elm_exits SET pending_salary = ?, upl_deduction = ?, notice_recovery = ?, incentives = ?, reimbursements = ?, "
                            + "other_deductions = ?, gratuity = ?, leave_encashment = ?, settlement_status = ?, payment_date = ?, payment_reference = ? WHERE id = ?",
                    money(f.pendingSalary()), money(f.uplDeduction()), money(f.noticeRecovery()), money(f.incentives()), money(f.reimbursements()),
                    money(f.otherDeductions()), money(f.gratuity()), money(f.leaveEncashment()), st, dateSql(date(f.paymentDate(), "Payment date", false)),
                    clean(f.paymentReference(), 100), exitId);
        }
        if (!"INTERNAL_TRANSFER".equals(type)) {
            jdbc.update("UPDATE employee_journey SET last_working_day = ?, exit_type = ?, exit_reason = ?, rehire = ? WHERE user_id = ?", dateSql(lwd),
                    journeyType(type), clean(f.reason(), 1000), journeyRehire(rehire(f.rehire())), uid);
        }
        return person(uid);
    }

    @Transactional
    public Map<String, Object> approveExit(long exitId) {
        AuthenticatedUser me = allowed();
        if (!access.isSuperAdmin(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can approve an exit");
        }
        Map<String, Object> x = exit(exitId);
        jdbc.update("UPDATE elm_exits SET approved_by_user_id = ?, approved_at = now(), updated_at = now() WHERE id = ?", me.userId(), exitId);
        audit.record("ELM_EXIT_APPROVED", "USER", ((Number) x.get("user_id")).longValue(), null, null, null, Map.of("exit", exitId));
        return person(((Number) x.get("user_id")).longValue());
    }

    /** Removes Suma Tracking access now: account off, sessions ended, trusted devices revoked, removed from projects. */
    @Transactional
    public Map<String, Object> removeAccessNow(long exitId) {
        AuthenticatedUser me = allowed();
        Map<String, Object> x = exit(exitId);
        long uid = ((Number) x.get("user_id")).longValue();
        if (me.userId() == uid) {
            throw bad("You cannot remove your own access");
        }
        removeAccess(exitId, uid, me.userId(), "Removed now by HR / Super Admin");
        return person(uid);
    }

    /** Also used by the scheduler on the day after the last working date. */
    public void removeAccess(long exitId, long uid, Long by, String why) {
        String type = jdbc.queryForObject("SELECT exit_type FROM elm_exits WHERE id = ?", String.class, exitId);
        int sessions = jdbc.update("UPDATE user_sessions SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL", uid);
        int devices = 0;
        int projects = 0;
        if (!"INTERNAL_TRANSFER".equals(type)) {
            devices = jdbc.update("UPDATE security_devices SET status = 'REVOKED', revoked_at = now(), revoked_by_user_id = ?, revoke_reason = ? "
                    + "WHERE user_id = ? AND status <> 'REVOKED'", by, "Employee exit", uid);
            projects = jdbc.update("UPDATE project_assignments SET active = FALSE, updated_at = now(), version = version + 1 WHERE user_id = ? AND active", uid);
            jdbc.update("UPDATE users SET status = 'INACTIVE', updated_at = now(), version = version + 1 WHERE id = ?", uid);
        }
        String items = jdbc.queryForObject("SELECT access_items FROM elm_exits WHERE id = ?", String.class, exitId);
        String today = LocalDate.now(ZONE).toString();
        String merged = mergeJson(items, today, "suma", "sessions", "devices", "projects");
        jdbc.update("UPDATE elm_exits SET access_removed_at = now(), access_items = ?, updated_at = now() WHERE id = ?", merged, exitId);
        audit.record("ELM_ACCESS_REMOVED", "USER", uid, null, null, null, Map.of("why", why, "sessions", sessions, "devices", devices, "projects", projects));
    }

    @Transactional
    public Map<String, Object> completeExit(long exitId) {
        AuthenticatedUser me = allowed();
        Map<String, Object> x = exit(exitId);
        long uid = ((Number) x.get("user_id")).longValue();
        if (x.get("approved_at") == null) {
            throw bad("The Super Admin must approve the exit first");
        }
        if (me.userId() == uid) {
            throw bad("You cannot complete your own offboarding");
        }
        if (x.get("access_removed_at") == null) {
            removeAccess(exitId, uid, me.userId(), "Removed when offboarding was completed");
        }
        jdbc.update("UPDATE elm_exits SET status = 'COMPLETED', completed_at = now(), completed_by_user_id = ?, updated_at = now() WHERE id = ?", me.userId(), exitId);
        String type = (String) x.get("exit_type");
        if (!"INTERNAL_TRANSFER".equals(type)) {
            LocalDate lwd = x.get("last_working_date") == null ? LocalDate.now(ZONE) : ((Date) x.get("last_working_date")).toLocalDate();
            jdbc.update("UPDATE employee_journey SET exit_status = 'LEFT', last_working_day = COALESCE(last_working_day, ?) WHERE user_id = ?", Date.valueOf(lwd), uid);
            jdbc.update("INSERT INTO journey_events (user_id, event_date, kind, title, detail, created_by_user_id) VALUES (?, ?, 'LEFT', 'Left Suma Soft', ?, ?)",
                    uid, Date.valueOf(lwd), label(type), me.userId());
        }
        audit.record("ELM_OFFBOARDING_COMPLETED", "USER", uid, null, null, null, Map.of("type", type));
        return person(uid);
    }

    @Transactional
    public Map<String, Object> cancelExit(long exitId) {
        AuthenticatedUser me = allowed();
        Map<String, Object> x = exit(exitId);
        long uid = ((Number) x.get("user_id")).longValue();
        if (x.get("access_removed_at") != null) {
            throw bad("Access was already removed. Switch the account on again in Team Management if the person is staying.");
        }
        jdbc.update("UPDATE elm_exits SET status = 'CANCELLED', updated_at = now() WHERE id = ?", exitId);
        jdbc.update("UPDATE employee_journey SET exit_status = 'NONE', resigned_on = NULL, last_working_day = NULL, exit_type = NULL WHERE user_id = ? "
                + "AND exit_status = 'NOTICE'", uid);
        jdbc.update("INSERT INTO journey_events (user_id, event_date, kind, title, detail, created_by_user_id) VALUES (?, ?, 'NOTE', 'Offboarding cancelled', "
                + "'The employee is staying', ?)", uid, Date.valueOf(LocalDate.now(ZONE)), me.userId());
        audit.record("ELM_OFFBOARDING_CANCELLED", "USER", uid, null, null, null, Map.of("exit", exitId));
        return person(uid);
    }

    /** Exits whose last working date has passed and whose access is to be removed then. */
    public List<long[]> dueForRemoval() {
        return jdbc.query("SELECT id, user_id FROM elm_exits WHERE status = 'IN_PROGRESS' AND access_mode = 'SCHEDULED' AND access_removed_at IS NULL "
                        + "AND approved_at IS NOT NULL AND last_working_date IS NOT NULL AND last_working_date < (now() AT TIME ZONE 'Asia/Kolkata')::date",
                (rs, i) -> new long[] {rs.getLong("id"), rs.getLong("user_id")});
    }

    // ================================================================== helpers

    private Map<String, Object> exit(long exitId) {
        List<Map<String, Object>> x = jdbc.queryForList("SELECT * FROM elm_exits WHERE id = ?", exitId);
        if (x.isEmpty()) {
            throw AccessService.notFound("Offboarding not found");
        }
        if (!"IN_PROGRESS".equals(x.get(0).get("status"))) {
            throw bad("This offboarding is already " + x.get(0).get("status").toString().toLowerCase(Locale.ROOT));
        }
        return x.get(0);
    }

    private void exists(long id) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Long.class, id);
        if (n == null || n == 0) {
            throw AccessService.notFound("Employee not found");
        }
        ensureProfiles();
    }

    private void uniqueCode(String code, Long except) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE lower(employee_code) = lower(?) AND id <> ?", Long.class, code, except == null ? -1 : except);
        if (n != null && n > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Employee ID " + code + " is already used by another employee");
        }
    }

    private void uniqueEmail(String email, Long except) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE lower(email) = lower(?) AND id <> ?", Long.class, email, except == null ? -1 : except);
        if (n != null && n > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This official email is already used by another employee");
        }
    }

    private Long activeUser(Long id, String label) {
        if (id == null) {
            return null;
        }
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ? AND status = 'ACTIVE'", Long.class, id);
        if (n == null || n == 0) {
            throw bad(label + " must be an active employee");
        }
        return id;
    }

    private static String mergeJson(String json, String value, String... keys) {
        String s = json == null || json.isBlank() ? "{}" : json.trim();
        StringBuilder add = new StringBuilder();
        for (String k : keys) {
            if (!s.contains("\"" + k + "\"")) {
                add.append(add.length() == 0 ? "" : ",").append('"').append(k).append("\":\"").append(value).append('"');
            }
        }
        if (add.length() == 0) {
            return s;
        }
        return s.equals("{}") ? "{" + add + "}" : s.substring(0, s.length() - 1) + "," + add + "}";
    }

    static String label(String type) {
        return switch (type) {
            case "RESIGNATION" -> "Resignation";
            case "TERMINATION" -> "Termination";
            case "CONTRACT_COMPLETED" -> "Contract completed";
            case "RETIREMENT" -> "Retirement";
            case "ABSCONDING" -> "Absconding";
            case "MUTUAL_SEPARATION" -> "Mutual separation";
            default -> "Internal transfer";
        };
    }

    private static String journeyType(String t) {
        return switch (t) {
            case "RESIGNATION" -> "RESIGNED";
            case "TERMINATION" -> "TERMINATED";
            case "CONTRACT_COMPLETED" -> "CONTRACT_END";
            case "RETIREMENT" -> "RETIRED";
            case "ABSCONDING" -> "ABSCONDED";
            default -> "OTHER";
        };
    }

    private static String journeyRehire(String r) {
        return r == null ? null : "REVIEW".equals(r) ? "MAYBE" : r;
    }

    private static String employmentType(String v) {
        String t = v == null || v.isBlank() ? "FULL_TIME" : v.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (!Set.of("FULL_TIME", "PART_TIME", "CONTRACT", "INTERN", "CONSULTANT").contains(t)) {
            throw bad("Choose the employment type");
        }
        return t;
    }

    private static String served(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("FULL", "PARTIAL", "WAIVED").contains(s)) {
            throw bad("Notice served must be Full, Partial or Waived");
        }
        return s;
    }

    private static String rehire(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("YES", "NO", "REVIEW").contains(s)) {
            throw bad("Rehire must be Yes, No or Review");
        }
        return s;
    }

    private static Integer rating(Integer r) {
        if (r == null || r == 0) {
            return null;
        }
        if (r < 1 || r > 5) {
            throw bad("Ratings are 1 to 5");
        }
        return r;
    }

    private static double money(Double v) {
        if (v == null || v.isNaN()) {
            return 0;
        }
        if (v < 0 || v > 100_000_000) {
            throw bad("Amounts must be between 0 and 10,00,00,000");
        }
        return BigDecimal.valueOf(v).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue();
    }

    private static String phone(String v, String label) {
        String s = clean(v, 30);
        if (s != null && !s.matches("^[+0-9 ()-]{6,30}$")) {
            throw bad(label + " can have numbers, spaces, + ( ) and - only");
        }
        return s;
    }

    private static String json(String v) {
        if (v == null || v.isBlank()) {
            return "{}";
        }
        String s = v.trim();
        if (!s.startsWith("{") || !s.endsWith("}") || s.length() > 4000) {
            throw bad("The checklist could not be saved");
        }
        return s;
    }

    private static LocalDate date(String v, String label, boolean required) {
        if (v == null || v.isBlank()) {
            if (required) {
                throw bad("Choose the " + label.toLowerCase(Locale.ROOT));
            }
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(v.trim().substring(0, Math.min(10, v.trim().length())));
            if (d.getYear() < 1940 || d.getYear() > 2100) {
                throw bad(label + " is out of range");
            }
            return d;
        } catch (DateTimeParseException e) {
            throw bad(label + " must look like 2026-12-31");
        }
    }

    private static Date dateSql(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalTime time(String v, String label) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return LocalTime.parse(v.trim().length() == 4 ? "0" + v.trim() : v.trim().substring(0, Math.min(5, v.trim().length())));
        } catch (DateTimeParseException e) {
            throw bad(label + " must look like 14:00");
        }
    }

    private static String required(String v, String label, int max) {
        String s = clean(v, max);
        if (s == null) {
            throw bad(label + " is required");
        }
        return s;
    }

    static String clean(String v, int max) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.strip().replaceAll("\\p{Cntrl}", " ");
        return s.length() > max ? s.substring(0, max) : s;
    }

    static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}
