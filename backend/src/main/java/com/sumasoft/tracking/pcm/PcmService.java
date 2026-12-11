package com.sumasoft.tracking.pcm;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Step 47: PCM - Project Cost Management. ONLY the Super Admin can use any of this.
 * It is not a permission, so it can never be given to another role.
 *
 * For every month:
 *   revenue  = what the client is billed (FIXED: contract spread evenly over its months, MONTHLY: the monthly fee,
 *              HOURLY: rate x billable hours)
 *   people   = each allocated person's monthly cost (CTC + extra) x their share of time on the project
 *   overhead = people x overhead %   (office, electricity, admin, HR ... that are not billed to anyone)
 *   expenses = the project's own tools, licences, servers, travel ... (one-time or every month)
 *   profit   = revenue - (people + overhead + expenses), margin = profit / revenue
 * GST is shown separately: it is collected from the client and paid to the government, it is not profit.
 * Salary amounts never go into the audit log (the audit log is visible to auditors).
 */
@Service
public class PcmService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final int MAX_MONTHS = 60;
    private static final Set<String> MODELS = Set.of("FIXED", "MONTHLY", "HOURLY");
    private static final Set<String> CATEGORIES = Set.of("TOOLS", "LICENSE", "INFRA", "TRAVEL", "HARDWARE", "VENDOR", "OTHER");

    private final AccessService access;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    public PcmService(AccessService access, AuditService audit, DataSource dataSource) {
        this.access = access;
        this.audit = audit;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    // ================================================================== records sent to the page

    public record Settings(double overheadPct, double targetMarginPct, double gstPct, int workingDays, double hoursPerDay) {
    }

    public record Totals(double revenue, double people, double overhead, double expenses, double cost, double profit, Double marginPct) {
    }

    public record MonthRow(String month, double revenue, double people, double overhead, double expenses, double cost, double profit,
                           Double marginPct) {
    }

    public record ClientRow(long clientId, String client, int projects, double revenue, double cost, double profit, Double marginPct) {
    }

    public record ProjectRow(long projectId, String project, long clientId, String client, String status, String billingModel,
                             boolean configured, int team, double revenue, double people, double overhead, double expenses,
                             double cost, double profit, Double marginPct, double targetPct, String health, int missingCosts) {
    }

    public record PersonRow(long userId, String name, String code, String designation, String department, Double monthlyCost,
                            Double hourlyCost, double allocatedPct, double allocatedCost, double benchCost, int projects) {
    }

    public record Overview(String from, String to, String peopleMonth, Settings settings, Totals totals, double gst,
                           List<MonthRow> months, List<ClientRow> clients, List<ProjectRow> projects, List<PersonRow> people,
                           List<String> warnings) {
    }

    public record SetupRow(long projectId, String project, long clientId, String client, String status, boolean configured,
                           String billingModel, String currency, Double contractValue, Double billableHours, String startMonth, String endMonth,
                           int team, int expenses, int assigned) {
    }

    public record Finance(String billingModel, String currency, double inrPerUnit, double contractValue, double billableHours, String startMonth, String endMonth,
                          Double targetMarginPct, Double overheadPct, String notes) {
    }

    public record AllocationRow(long id, long userId, String name, String code, String designation, double allocationPct,
                                String fromMonth, String toMonth, Double monthlyCost, Double hourlyCost, double monthlyShare,
                                double totalPctThatMonth) {
    }

    public record ExpenseRow(long id, String category, String description, double amount, String month, boolean recurring,
                             String endMonth) {
    }

    public record ProjectDetail(long projectId, String project, long clientId, String client, String status, Finance finance,
                                double targetPct, double overheadPct, Settings settings, String from, String to, Totals totals,
                                double gst, List<MonthRow> months, List<AllocationRow> team, List<ExpenseRow> expenses,
                                List<String> warnings) {
    }

    public record CostRow(String effectiveFrom, double monthlyCtc, double extraMonthly, String note) {
    }

    public record Person(long userId, String name, String code, String designation, String department, String role,
                         Double monthlyCtc, Double extraMonthly, Double monthlyCost, Double hourlyCost, String costFrom,
                         double allocatedPct, int projects, List<CostRow> history) {
    }

    public record FinanceForm(String billingModel, String currency, Double contractValue, Double billableHours, String startMonth, String endMonth,
                              Double targetMarginPct, Double overheadPct, String notes) {
    }

    public record AllocationForm(Long userId, Double allocationPct, String fromMonth, String toMonth) {
    }

    public record ExpenseForm(String category, String description, Double amount, String month, Boolean recurring, String endMonth) {
    }

    public record CostForm(String effectiveFrom, Double monthlyCtc, Double extraMonthly, String note) {
    }

    /** One currency: 1 unit = inrPerUnit INR. source: DEFAULT (approximate starting rate), MANUAL or LIVE. */
    public record Currency(String code, String name, double inrPerUnit, String source, String updatedAt) {
    }

    public record CurrencyForm(String code, String name, Double inrPerUnit) {
    }

    // ================================================================== data held while calculating

    private record Fin(String model, double value, double hours, YearMonth start, YearMonth end, Double target, Double overhead) {
    }

    private record Alloc(long id, long projectId, long userId, double pct, YearMonth from, YearMonth to) {
        boolean covers(YearMonth m) {
            return !m.isBefore(from) && (to == null || !m.isAfter(to));
        }
    }

    private record Exp(long projectId, double amount, YearMonth month, boolean recurring, YearMonth end) {
    }

    private record Proj(long id, String name, String status, long clientId, String client) {
    }

    private record Data(Settings settings, Map<Long, Proj> projects, Map<Long, Fin> finance, List<Alloc> allocations,
                        Map<Long, TreeMap<YearMonth, Double>> costs, List<Exp> expenses, Map<Long, String[]> people) {

        Double costOf(long userId, YearMonth m) {
            TreeMap<YearMonth, Double> t = costs.get(userId);
            if (t == null) {
                return null;
            }
            Map.Entry<YearMonth, Double> e = t.floorEntry(m);
            return e == null ? null : e.getValue();
        }

        double revenue(long projectId, YearMonth m) {
            Fin f = finance.get(projectId);
            if (f == null || m.isBefore(f.start()) || (f.end() != null && m.isAfter(f.end()))) {
                return 0;
            }
            return switch (f.model()) {
                case "FIXED" -> f.value() / (monthsBetween(f.start(), f.end()));
                case "MONTHLY" -> f.value();
                case "HOURLY" -> f.value() * f.hours();
                default -> 0;
            };
        }

        double overheadPct(long projectId) {
            Fin f = finance.get(projectId);
            return f != null && f.overhead() != null ? f.overhead() : settings.overheadPct();
        }

        double targetPct(long projectId) {
            Fin f = finance.get(projectId);
            return f != null && f.target() != null ? f.target() : settings.targetMarginPct();
        }

        double expenses(long projectId, YearMonth m) {
            double sum = 0;
            for (Exp e : expenses) {
                if (e.projectId() != projectId) {
                    continue;
                }
                if (!e.recurring()) {
                    if (e.month().equals(m)) {
                        sum += e.amount();
                    }
                } else {
                    YearMonth end = e.end();
                    Fin f = finance.get(projectId);
                    if (end == null && f != null) {
                        end = f.end();
                    }
                    if (!m.isBefore(e.month()) && (end == null || !m.isAfter(end))) {
                        sum += e.amount();
                    }
                }
            }
            return sum;
        }

        /** [people, missing] for one project in one month. */
        double[] people(long projectId, YearMonth m) {
            double sum = 0;
            int missing = 0;
            for (Alloc a : allocations) {
                if (a.projectId() == projectId && a.covers(m)) {
                    Double c = costOf(a.userId(), m);
                    if (c == null) {
                        missing++;
                    } else {
                        sum += c * a.pct() / 100.0;
                    }
                }
            }
            return new double[] {sum, missing};
        }
    }

    // ================================================================== overview (dashboard)

    @Transactional(readOnly = true)
    public Overview overview(String fromText, String toText) {
        superAdmin();
        YearMonth[] range = range(fromText, toText);
        YearMonth from = range[0];
        YearMonth to = range[1];
        Data d = load(null);
        List<YearMonth> months = months(from, to);

        Map<Long, double[]> perProject = new LinkedHashMap<>();   // revenue, people, overhead, expenses, missing
        Map<YearMonth, double[]> perMonth = new LinkedHashMap<>(); // revenue, people, overhead, expenses
        for (YearMonth m : months) {
            perMonth.put(m, new double[4]);
        }
        Set<Long> used = new java.util.HashSet<>(d.finance().keySet());
        d.allocations().forEach((a) -> used.add(a.projectId()));
        d.expenses().forEach((e) -> used.add(e.projectId()));

        for (Long pid : used) {
            if (!d.projects().containsKey(pid)) {
                continue;
            }
            double[] acc = new double[5];
            for (YearMonth m : months) {
                double rev = d.revenue(pid, m);
                double[] ppl = d.people(pid, m);
                double ovh = ppl[0] * d.overheadPct(pid) / 100.0;
                double exp = d.expenses(pid, m);
                acc[0] += rev;
                acc[1] += ppl[0];
                acc[2] += ovh;
                acc[3] += exp;
                acc[4] = Math.max(acc[4], ppl[1]);
                double[] pm = perMonth.get(m);
                pm[0] += rev;
                pm[1] += ppl[0];
                pm[2] += ovh;
                pm[3] += exp;
            }
            perProject.put(pid, acc);
        }

        List<ProjectRow> projectRows = new ArrayList<>();
        Map<Long, double[]> perClient = new LinkedHashMap<>(); // revenue, cost, projects
        double[] all = new double[4];
        for (Map.Entry<Long, double[]> e : perProject.entrySet()) {
            Proj p = d.projects().get(e.getKey());
            double[] a = e.getValue();
            double cost = a[1] + a[2] + a[3];
            double profit = a[0] - cost;
            Double margin = margin(profit, a[0]);
            double target = d.targetPct(p.id());
            boolean configured = d.finance().containsKey(p.id());
            int team = (int) d.allocations().stream().filter((x) -> x.projectId() == p.id() && x.covers(to)).count();
            projectRows.add(new ProjectRow(p.id(), p.name(), p.clientId(), p.client(), p.status(),
                    configured ? d.finance().get(p.id()).model() : null, configured, team, r2(a[0]), r2(a[1]), r2(a[2]), r2(a[3]),
                    r2(cost), r2(profit), margin, target, health(configured, a[0], cost, margin, target), (int) a[4]));
            double[] c = perClient.computeIfAbsent(p.clientId(), (k) -> new double[3]);
            c[0] += a[0];
            c[1] += cost;
            c[2] += 1;
            for (int i = 0; i < 4; i++) {
                all[i] += a[i];
            }
        }
        projectRows.sort(Comparator.comparingDouble(ProjectRow::profit));

        List<ClientRow> clientRows = new ArrayList<>();
        for (Map.Entry<Long, double[]> e : perClient.entrySet()) {
            String name = d.projects().values().stream().filter((p) -> p.clientId() == e.getKey()).findFirst().map(Proj::client).orElse("?");
            double[] c = e.getValue();
            clientRows.add(new ClientRow(e.getKey(), name, (int) c[2], r2(c[0]), r2(c[1]), r2(c[0] - c[1]), margin(c[0] - c[1], c[0])));
        }
        clientRows.sort(Comparator.comparingDouble(ClientRow::revenue).reversed());

        List<MonthRow> monthRows = new ArrayList<>();
        for (Map.Entry<YearMonth, double[]> e : perMonth.entrySet()) {
            monthRows.add(row(e.getKey(), e.getValue()));
        }

        double allCost = all[1] + all[2] + all[3];
        Totals totals = new Totals(r2(all[0]), r2(all[1]), r2(all[2]), r2(all[3]), r2(allCost), r2(all[0] - allCost),
                margin(all[0] - allCost, all[0]));

        List<PersonRow> people = peopleRows(d, to);
        List<String> warnings = warnings(d, projectRows, people, to);
        return new Overview(from.toString(), to.toString(), to.toString(), d.settings(), totals, r2(all[0] * d.settings().gstPct() / 100.0),
                monthRows, clientRows, projectRows, people, warnings);
    }

    private List<PersonRow> peopleRows(Data d, YearMonth m) {
        List<PersonRow> rows = new ArrayList<>();
        Settings s = d.settings();
        for (Map.Entry<Long, String[]> e : d.people().entrySet()) {
            long uid = e.getKey();
            String[] p = e.getValue();
            Double cost = d.costOf(uid, m);
            double pct = 0;
            int projects = 0;
            for (Alloc a : d.allocations()) {
                if (a.userId() == uid && a.covers(m)) {
                    pct += a.pct();
                    projects++;
                }
            }
            if (cost == null && projects == 0) {
                continue;
            }
            double c = cost == null ? 0 : cost;
            double used = c * Math.min(pct, 100) / 100.0;
            rows.add(new PersonRow(uid, p[0], p[1], p[2], p[3], cost == null ? null : r2(c), cost == null ? null : r2(hourly(c, s)),
                    r2(pct), r2(used), r2(Math.max(0, c - used)), projects));
        }
        rows.sort(Comparator.comparingDouble(PersonRow::benchCost).reversed().thenComparing(PersonRow::name));
        return rows;
    }

    private List<String> warnings(Data d, List<ProjectRow> projects, List<PersonRow> people, YearMonth m) {
        List<String> w = new ArrayList<>();
        long notSet = d.projects().values().stream().filter((p) -> "ACTIVE".equals(p.status()) && !d.finance().containsKey(p.id())).count();
        if (notSet > 0) {
            w.add(notSet + (notSet == 1 ? " active project has" : " active projects have") + " no billing set up yet (Projects tab).");
        }
        for (PersonRow p : people) {
            if (p.monthlyCost() == null) {
                w.add(p.name() + " works on projects but has no monthly cost yet, so their time counts as zero (People tab).");
            } else if (p.allocatedPct() > 100) {
                w.add(p.name() + " is allocated " + fmt(p.allocatedPct()) + "% in " + m + ". More than 100% means the plan is not realistic.");
            }
        }
        for (ProjectRow p : projects) {
            if ("LOSS".equals(p.health())) {
                w.add(p.project() + " (" + p.client() + ") is making a loss in this period.");
            }
        }
        return w;
    }

    // ================================================================== projects (setup list and one project)

    @Transactional(readOnly = true)
    public List<SetupRow> projects() {
        superAdmin();
        return jdbc.query("SELECT p.id, p.project_name, p.status, c.id AS client_id, c.client_name, f.billing_model, f.currency, f.contract_value, "
                + "f.billable_hours, f.start_month, f.end_month, "
                + "(SELECT COUNT(*) FROM pcm_allocations a WHERE a.project_id = p.id AND a.active) AS team, "
                + "(SELECT COUNT(*) FROM pcm_expenses x WHERE x.project_id = p.id AND x.active) AS expenses, "
                + "(SELECT COUNT(*) FROM project_assignments pa JOIN users u ON u.id = pa.user_id "
                + "  WHERE pa.project_id = p.id AND pa.active AND u.status = 'ACTIVE') AS assigned "
                + "FROM projects p JOIN clients c ON c.id = p.client_id LEFT JOIN pcm_project_finance f ON f.project_id = p.id "
                + "ORDER BY lower(c.client_name), lower(p.project_name)", (rs, i) -> new SetupRow(
                rs.getLong("id"), rs.getString("project_name"), rs.getLong("client_id"), rs.getString("client_name"), rs.getString("status"),
                rs.getString("billing_model") != null, rs.getString("billing_model"), rs.getString("currency"),
                rs.getObject("contract_value") == null ? null : rs.getDouble("contract_value"),
                rs.getObject("billable_hours") == null ? null : rs.getDouble("billable_hours"),
                month(rs.getDate("start_month")), month(rs.getDate("end_month")),
                rs.getInt("team"), rs.getInt("expenses"), rs.getInt("assigned")));
    }

    @Transactional(readOnly = true)
    public ProjectDetail project(long projectId, String fromText, String toText) {
        superAdmin();
        Data d = load(projectId);
        Proj p = d.projects().get(projectId);
        if (p == null) {
            throw AccessService.notFound("Project not found");
        }
        Fin f = d.finance().get(projectId);
        YearMonth from;
        YearMonth to;
        if (fromText != null && !fromText.isBlank()) {
            YearMonth[] r = range(fromText, toText);
            from = r[0];
            to = r[1];
        } else if (f != null) {
            from = f.start();
            to = f.end() != null ? f.end() : max(YearMonth.now(ZONE), f.start()).plusMonths(5);
            if (monthsBetween(from, to) > MAX_MONTHS) {
                from = to.minusMonths(MAX_MONTHS - 1);
            }
        } else {
            to = YearMonth.now(ZONE).plusMonths(5);
            from = to.minusMonths(11);
        }
        double[] acc = new double[4];
        int missing = 0;
        List<MonthRow> rows = new ArrayList<>();
        for (YearMonth m : months(from, to)) {
            double rev = d.revenue(projectId, m);
            double[] ppl = d.people(projectId, m);
            double ovh = ppl[0] * d.overheadPct(projectId) / 100.0;
            double exp = d.expenses(projectId, m);
            double[] v = {rev, ppl[0], ovh, exp};
            for (int i = 0; i < 4; i++) {
                acc[i] += v[i];
            }
            missing = Math.max(missing, (int) ppl[1]);
            rows.add(row(m, v));
        }
        double cost = acc[1] + acc[2] + acc[3];
        Totals totals = new Totals(r2(acc[0]), r2(acc[1]), r2(acc[2]), r2(acc[3]), r2(cost), r2(acc[0] - cost), margin(acc[0] - cost, acc[0]));

        YearMonth now = YearMonth.now(ZONE);
        YearMonth teamMonth = now.isBefore(from) ? from : now.isAfter(to) ? to : now;
        Map<Long, Double> totalPct = new HashMap<>();
        for (Alloc a : allAllocationsCovering(teamMonth)) {
            totalPct.merge(a.userId(), a.pct(), Double::sum);
        }
        List<AllocationRow> team = new ArrayList<>();
        for (Alloc a : d.allocations()) {
            if (a.projectId() != projectId) {
                continue;
            }
            String[] who = d.people().getOrDefault(a.userId(), new String[] {"(inactive person)", "", "", ""});
            YearMonth at = a.covers(teamMonth) ? teamMonth : (teamMonth.isBefore(a.from()) ? a.from() : (a.to() != null ? a.to() : teamMonth));
            Double c = d.costOf(a.userId(), at);
            team.add(new AllocationRow(a.id(), a.userId(), who[0], who[1], who[2], a.pct(), a.from().toString(),
                    a.to() == null ? null : a.to().toString(), c == null ? null : r2(c), c == null ? null : r2(hourly(c, d.settings())),
                    c == null ? 0 : r2(c * a.pct() / 100.0), r2(totalPct.getOrDefault(a.userId(), 0.0))));
        }
        team.sort(Comparator.comparing(AllocationRow::name));

        List<ExpenseRow> expenses = jdbc.query("SELECT id, category, description, amount, month, recurring, end_month FROM pcm_expenses "
                + "WHERE project_id = ? AND active ORDER BY month DESC, id DESC", (rs, i) -> new ExpenseRow(rs.getLong("id"),
                rs.getString("category"), rs.getString("description"), rs.getDouble("amount"), month(rs.getDate("month")),
                rs.getBoolean("recurring"), month(rs.getDate("end_month"))), projectId);

        List<String> warnings = new ArrayList<>();
        if (f == null) {
            warnings.add("Billing is not set up yet: revenue counts as zero.");
        }
        if (missing > 0) {
            warnings.add(missing + (missing == 1 ? " person has" : " people have") + " no monthly cost yet (People tab), so their time counts as zero.");
        }
        for (AllocationRow a : team) {
            if (a.totalPctThatMonth() > 100) {
                warnings.add(a.name() + " is allocated " + fmt(a.totalPctThatMonth()) + "% in total across projects in " + teamMonth + ".");
            }
        }
        Finance fin = f == null ? null : finance(projectId);
        return new ProjectDetail(p.id(), p.name(), p.clientId(), p.client(), p.status(), fin, d.targetPct(projectId),
                d.overheadPct(projectId), d.settings(), from.toString(), to.toString(), totals, r2(acc[0] * d.settings().gstPct() / 100.0),
                rows, team, expenses, warnings);
    }

    private Finance finance(long projectId) {
        return jdbc.queryForObject("SELECT f.*, coalesce(c.inr_per_unit, 1) AS rate FROM pcm_project_finance f "
                + "LEFT JOIN pcm_currencies c ON c.code = f.currency WHERE f.project_id = ?", (rs, i) -> new Finance(
                rs.getString("billing_model"), rs.getString("currency"), rs.getDouble("rate"), rs.getDouble("contract_value"), rs.getDouble("billable_hours"),
                month(rs.getDate("start_month")), month(rs.getDate("end_month")),
                rs.getObject("target_margin_pct") == null ? null : rs.getDouble("target_margin_pct"),
                rs.getObject("overhead_pct") == null ? null : rs.getDouble("overhead_pct"), rs.getString("notes")), projectId);
    }

    private List<Alloc> allAllocationsCovering(YearMonth m) {
        return jdbc.query("SELECT id, project_id, user_id, allocation_pct, from_month, to_month FROM pcm_allocations WHERE active "
                + "AND from_month <= ? AND (to_month IS NULL OR to_month >= ?)", (rs, i) -> alloc(rs), Date.valueOf(m.atDay(1)),
                Date.valueOf(m.atDay(1)));
    }

    @Transactional
    public Map<String, Object> saveFinance(long projectId, FinanceForm form) {
        AuthenticatedUser me = superAdmin();
        projectExists(projectId);
        if (form == null) {
            throw bad("Fill in the billing details");
        }
        String model = form.billingModel() == null ? "" : form.billingModel().trim().toUpperCase(Locale.ROOT);
        if (!MODELS.contains(model)) {
            throw bad("Choose how the client pays: fixed price, monthly or hourly");
        }
        double value = money(form.contractValue(), model.equals("HOURLY") ? "Rate per hour" : model.equals("MONTHLY") ? "Monthly fee" : "Contract value", 100_000_000_000d);
        String currency = form.currency() == null || form.currency().isBlank() ? "INR" : form.currency().trim().toUpperCase(Locale.ROOT);
        Long known = jdbc.queryForObject("SELECT COUNT(*) FROM pcm_currencies WHERE code = ?", Long.class, currency);
        if (known == null || known == 0) {
            throw bad("Choose a currency from the list (add new ones on the Settings tab)");
        }
        double hours = 0;
        if (model.equals("HOURLY")) {
            hours = number(form.billableHours(), "Billable hours per month", 0, 100_000);
            if (hours <= 0) {
                throw bad("Enter how many hours are billed per month");
            }
        }
        LocalDate start = parseMonth(form.startMonth(), "Start month", true);
        LocalDate end = parseMonth(form.endMonth(), "End month", false);
        if (model.equals("FIXED") && end == null) {
            throw bad("A fixed-price project needs an end month, so the contract can be spread over its months");
        }
        if (end != null && end.isBefore(start)) {
            throw bad("The end month cannot be before the start month");
        }
        Double target = form.targetMarginPct() == null ? null : number(form.targetMarginPct(), "Target margin", 0, 99);
        Double overhead = form.overheadPct() == null ? null : number(form.overheadPct(), "Overhead", 0, 300);
        String notes = clean(form.notes(), 500);
        boolean existed = jdbc.queryForObject("SELECT COUNT(*) FROM pcm_project_finance WHERE project_id = ?", Long.class, projectId) > 0;
        jdbc.update("INSERT INTO pcm_project_finance (project_id, billing_model, currency, contract_value, billable_hours, start_month, end_month, "
                        + "target_margin_pct, overhead_pct, notes, updated_by_user_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (project_id) DO UPDATE SET billing_model = EXCLUDED.billing_model, currency = EXCLUDED.currency, "
                        + "contract_value = EXCLUDED.contract_value, "
                        + "billable_hours = EXCLUDED.billable_hours, start_month = EXCLUDED.start_month, end_month = EXCLUDED.end_month, "
                        + "target_margin_pct = EXCLUDED.target_margin_pct, overhead_pct = EXCLUDED.overhead_pct, notes = EXCLUDED.notes, "
                        + "updated_at = now(), updated_by_user_id = EXCLUDED.updated_by_user_id",
                projectId, model, currency, value, hours, Date.valueOf(start), end == null ? null : Date.valueOf(end), target, overhead, notes, me.userId());
        audit.record(existed ? "PCM_BILLING_UPDATED" : "PCM_BILLING_SET", "PROJECT", projectId, null, projectId, null, Map.of("billingModel", model, "currency", currency));
        return ok("Billing saved");
    }

    // ================================================================== allocations (who works on the project)

    @Transactional
    public Map<String, Object> addAllocation(long projectId, AllocationForm form) {
        AuthenticatedUser me = superAdmin();
        projectExists(projectId);
        if (form == null || form.userId() == null) {
            throw bad("Choose a person");
        }
        userActive(form.userId());
        double pct = number(form.allocationPct(), "Share of time", 1, 100);
        LocalDate from = parseMonth(form.fromMonth(), "From month", true);
        LocalDate to = parseMonth(form.toMonth(), "To month", false);
        if (to != null && to.isBefore(from)) {
            throw bad("'To month' cannot be before 'From month'");
        }
        long id = jdbc.queryForObject("INSERT INTO pcm_allocations (project_id, user_id, allocation_pct, from_month, to_month, created_by_user_id) "
                + "VALUES (?, ?, ?, ?, ?, ?) RETURNING id", Long.class, projectId, form.userId(), pct, Date.valueOf(from),
                to == null ? null : Date.valueOf(to), me.userId());
        audit.record("PCM_ALLOCATION_ADDED", "PROJECT", projectId, null, projectId, null, Map.of("userId", form.userId(), "allocationPct", pct));
        return okWith("Person added to the project", id);
    }

    @Transactional
    public Map<String, Object> updateAllocation(long id, AllocationForm form) {
        superAdmin();
        Map<String, Object> row = allocationRow(id);
        double pct = number(form == null ? null : form.allocationPct(), "Share of time", 1, 100);
        LocalDate from = parseMonth(form.fromMonth(), "From month", true);
        LocalDate to = parseMonth(form.toMonth(), "To month", false);
        if (to != null && to.isBefore(from)) {
            throw bad("'To month' cannot be before 'From month'");
        }
        jdbc.update("UPDATE pcm_allocations SET allocation_pct = ?, from_month = ?, to_month = ?, updated_at = now() WHERE id = ?",
                pct, Date.valueOf(from), to == null ? null : Date.valueOf(to), id);
        long projectId = ((Number) row.get("project_id")).longValue();
        audit.record("PCM_ALLOCATION_CHANGED", "PROJECT", projectId, null, projectId, Map.of("allocationPct", row.get("allocation_pct")),
                Map.of("allocationPct", pct));
        return ok("Saved");
    }

    @Transactional
    public Map<String, Object> removeAllocation(long id) {
        superAdmin();
        Map<String, Object> row = allocationRow(id);
        jdbc.update("UPDATE pcm_allocations SET active = FALSE, updated_at = now() WHERE id = ?", id);
        long projectId = ((Number) row.get("project_id")).longValue();
        audit.record("PCM_ALLOCATION_REMOVED", "PROJECT", projectId, null, projectId, Map.of("userId", row.get("user_id")), null);
        return ok("Removed from this project's cost (kept in history)");
    }

    /**
     * Brings in the people already assigned to this project in Project Management.
     * Share of time = 100% split evenly across all the active projects each person is assigned to.
     */
    @Transactional
    public Map<String, Object> importTeam(long projectId) {
        AuthenticatedUser me = superAdmin();
        projectExists(projectId);
        LocalDate start = jdbc.query("SELECT start_month FROM pcm_project_finance WHERE project_id = ?", (rs) -> rs.next() ? rs.getDate(1).toLocalDate() : null, projectId);
        if (start == null) {
            start = YearMonth.now(ZONE).atDay(1);
        }
        List<Map<String, Object>> people = jdbc.queryForList("SELECT pa.user_id, "
                + "(SELECT COUNT(*) FROM project_assignments x JOIN projects xp ON xp.id = x.project_id "
                + "  WHERE x.user_id = pa.user_id AND x.active AND xp.status = 'ACTIVE') AS n "
                + "FROM project_assignments pa JOIN users u ON u.id = pa.user_id "
                + "WHERE pa.project_id = ? AND pa.active AND u.status = 'ACTIVE' "
                + "AND NOT EXISTS (SELECT 1 FROM pcm_allocations a WHERE a.project_id = pa.project_id AND a.user_id = pa.user_id AND a.active)",
                projectId);
        int added = 0;
        for (Map<String, Object> p : people) {
            long n = Math.max(1, ((Number) p.get("n")).longValue());
            double pct = Math.max(1, Math.floor(100.0 / n));
            jdbc.update("INSERT INTO pcm_allocations (project_id, user_id, allocation_pct, from_month, created_by_user_id) VALUES (?, ?, ?, ?, ?)",
                    projectId, ((Number) p.get("user_id")).longValue(), pct, Date.valueOf(start), me.userId());
            added++;
        }
        if (added > 0) {
            audit.record("PCM_TEAM_IMPORTED", "PROJECT", projectId, null, projectId, null, Map.of("people", added));
        }
        return okWith(added == 0 ? "Everyone assigned to this project is already in the cost plan."
                : added + (added == 1 ? " person was" : " people were") + " added. Check each share of time.", added);
    }

    // ================================================================== expenses

    @Transactional
    public Map<String, Object> addExpense(long projectId, ExpenseForm form) {
        AuthenticatedUser me = superAdmin();
        projectExists(projectId);
        if (form == null) {
            throw bad("Fill in the expense");
        }
        String cat = form.category() == null ? "" : form.category().trim().toUpperCase(Locale.ROOT);
        if (!CATEGORIES.contains(cat)) {
            throw bad("Choose a category");
        }
        String text = clean(form.description(), 200);
        if (text == null) {
            throw bad("Write what the expense is for");
        }
        double amount = money(form.amount(), "Amount", 10_000_000_000d);
        if (amount <= 0) {
            throw bad("Amount must be more than zero");
        }
        LocalDate month = parseMonth(form.month(), "Month", true);
        boolean recurring = Boolean.TRUE.equals(form.recurring());
        LocalDate end = recurring ? parseMonth(form.endMonth(), "Until month", false) : null;
        if (end != null && end.isBefore(month)) {
            throw bad("'Until month' cannot be before the first month");
        }
        long id = jdbc.queryForObject("INSERT INTO pcm_expenses (project_id, category, description, amount, month, recurring, end_month, "
                + "created_by_user_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id", Long.class, projectId, cat, text, amount,
                Date.valueOf(month), recurring, end == null ? null : Date.valueOf(end), me.userId());
        audit.record("PCM_EXPENSE_ADDED", "PROJECT", projectId, null, projectId, null, Map.of("category", cat, "amount", amount));
        return okWith("Expense added", id);
    }

    @Transactional
    public Map<String, Object> removeExpense(long id) {
        superAdmin();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT project_id, category, amount FROM pcm_expenses WHERE id = ? AND active", id);
        if (rows.isEmpty()) {
            throw AccessService.notFound("Expense not found");
        }
        jdbc.update("UPDATE pcm_expenses SET active = FALSE WHERE id = ?", id);
        long projectId = ((Number) rows.get(0).get("project_id")).longValue();
        audit.record("PCM_EXPENSE_REMOVED", "PROJECT", projectId, null, projectId,
                Map.of("category", rows.get(0).get("category"), "amount", rows.get(0).get("amount")), null);
        return ok("Expense removed (kept in history)");
    }

    // ================================================================== people costs

    @Transactional(readOnly = true)
    public List<Person> people() {
        superAdmin();
        Settings s = settings();
        YearMonth now = YearMonth.now(ZONE);
        Map<Long, List<CostRow>> history = new HashMap<>();
        jdbc.query("SELECT user_id, effective_from, monthly_ctc, extra_monthly, note FROM pcm_employee_costs ORDER BY effective_from DESC", (rs) -> {
            history.computeIfAbsent(rs.getLong("user_id"), (k) -> new ArrayList<>()).add(new CostRow(month(rs.getDate("effective_from")),
                    rs.getDouble("monthly_ctc"), rs.getDouble("extra_monthly"), rs.getString("note")));
        });
        Map<Long, double[]> alloc = new HashMap<>();
        for (Alloc a : allAllocationsCovering(now)) {
            double[] v = alloc.computeIfAbsent(a.userId(), (k) -> new double[2]);
            v[0] += a.pct();
            v[1] += 1;
        }
        return jdbc.query("SELECT u.id, u.full_name, u.employee_code, u.designation, u.department, r.name AS role_name "
                + "FROM users u JOIN roles r ON r.id = u.role_id WHERE u.status = 'ACTIVE' ORDER BY lower(u.full_name)", (rs, i) -> {
            long uid = rs.getLong("id");
            List<CostRow> h = history.getOrDefault(uid, List.of());
            CostRow current = h.stream().filter((c) -> !YearMonth.parse(c.effectiveFrom()).isAfter(now)).findFirst()
                    .orElse(h.isEmpty() ? null : h.get(h.size() - 1));
            Double total = current == null ? null : current.monthlyCtc() + current.extraMonthly();
            double[] a = alloc.getOrDefault(uid, new double[2]);
            return new Person(uid, rs.getString("full_name"), rs.getString("employee_code"), rs.getString("designation"),
                    rs.getString("department"), rs.getString("role_name"), current == null ? null : current.monthlyCtc(),
                    current == null ? null : current.extraMonthly(), total == null ? null : r2(total),
                    total == null ? null : r2(hourly(total, s)), current == null ? null : current.effectiveFrom(), r2(a[0]), (int) a[1], h);
        });
    }

    @Transactional
    public Map<String, Object> setCost(long userId, CostForm form) {
        AuthenticatedUser me = superAdmin();
        userActive(userId);
        if (form == null) {
            throw bad("Fill in the monthly cost");
        }
        LocalDate from = parseMonth(form.effectiveFrom(), "From month", true);
        double ctc = money(form.monthlyCtc(), "Monthly CTC", 100_000_000d);
        double extra = form.extraMonthly() == null ? 0 : money(form.extraMonthly(), "Extra monthly cost", 100_000_000d);
        String note = clean(form.note(), 200);
        jdbc.update("INSERT INTO pcm_employee_costs (user_id, effective_from, monthly_ctc, extra_monthly, note, created_by_user_id) "
                + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (user_id, effective_from) DO UPDATE SET monthly_ctc = EXCLUDED.monthly_ctc, "
                + "extra_monthly = EXCLUDED.extra_monthly, note = EXCLUDED.note, created_at = now(), created_by_user_id = EXCLUDED.created_by_user_id",
                userId, Date.valueOf(from), ctc, extra, note, me.userId());
        // amounts are NOT written to the audit log: auditors must not see salaries
        audit.record("PCM_COST_SET", "USER", userId, null, null, null, Map.of("effectiveFrom", from.toString().substring(0, 7)));
        return ok("Monthly cost saved from " + YearMonth.from(from));
    }

    // ================================================================== settings

    @Transactional(readOnly = true)
    public Settings getSettings() {
        superAdmin();
        return settings();
    }

    @Transactional
    public Settings saveSettings(Settings form) {
        AuthenticatedUser me = superAdmin();
        if (form == null) {
            throw bad("Fill in the settings");
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("pcm.overheadPct", fmt(number(form.overheadPct(), "Overhead", 0, 300)));
        v.put("pcm.targetMarginPct", fmt(number(form.targetMarginPct(), "Target margin", 0, 99)));
        v.put("pcm.gstPct", fmt(number(form.gstPct(), "GST", 0, 50)));
        v.put("pcm.workingDays", fmt(number((double) form.workingDays(), "Working days per month", 1, 31)));
        v.put("pcm.hoursPerDay", fmt(number(form.hoursPerDay(), "Hours per day", 1, 24)));
        for (Map.Entry<String, String> e : v.entrySet()) {
            jdbc.update("INSERT INTO system_settings (setting_key, setting_value, updated_by_user_id) VALUES (?, ?, ?) "
                    + "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = now(), "
                    + "updated_by_user_id = EXCLUDED.updated_by_user_id", e.getKey(), e.getValue(), me.userId());
        }
        audit.record("PCM_SETTINGS_CHANGED", "SYSTEM_SETTINGS", null, null, null, null, v);
        return settings();
    }

    // ================================================================== currencies

    @Transactional(readOnly = true)
    public List<Currency> currencies() {
        superAdmin();
        return jdbc.query("SELECT code, name, inr_per_unit, source, updated_at FROM pcm_currencies ORDER BY code = 'INR' DESC, code",
                (rs, i) -> new Currency(rs.getString("code"), rs.getString("name"), rs.getDouble("inr_per_unit"), rs.getString("source"),
                        rs.getTimestamp("updated_at").toInstant().toString()));
    }

    /** Adds a currency or changes its rate by hand. INR is always 1. */
    @Transactional
    public List<Currency> saveCurrency(CurrencyForm form) {
        AuthenticatedUser me = superAdmin();
        String code = form == null || form.code() == null ? "" : form.code().trim().toUpperCase(Locale.ROOT);
        if (!code.matches("^[A-Z]{3}$")) {
            throw bad("Currency code must be 3 letters, for example USD");
        }
        if (code.equals("INR")) {
            throw bad("INR is the base currency: its rate is always 1");
        }
        String name = clean(form.name(), 60);
        Double raw = form.inrPerUnit();
        if (raw == null || raw.isNaN() || raw.isInfinite() || raw <= 0 || raw >= 1_000_000) {
            throw bad("Enter how many INR 1 " + code + " is (more than zero)");
        }
        double rate = Math.round(raw * 1_000_000.0) / 1_000_000.0;
        if (rate <= 0) {
            throw bad("The rate is too small");
        }
        jdbc.update("INSERT INTO pcm_currencies (code, name, inr_per_unit, source, updated_by_user_id) VALUES (?, ?, ?, 'MANUAL', ?) "
                        + "ON CONFLICT (code) DO UPDATE SET name = COALESCE(?, pcm_currencies.name), inr_per_unit = EXCLUDED.inr_per_unit, "
                        + "source = 'MANUAL', updated_at = now(), updated_by_user_id = EXCLUDED.updated_by_user_id",
                code, name == null ? code : name, rate, me.userId(), name);
        audit.record("PCM_CURRENCY_SAVED", "SYSTEM_SETTINGS", null, null, null, null, Map.of("code", code, "inrPerUnit", rate));
        return currencies();
    }

    /** Fetches today's rates from open.er-api.com (free, no key) for every currency in the list. */
    @Transactional
    public Map<String, Object> refreshRates() {
        AuthenticatedUser me = superAdmin();
        Map<String, Double> perInr;
        try {
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://open.er-api.com/v6/latest/INR"))
                    .timeout(java.time.Duration.ofSeconds(8)).header("Accept", "application/json").GET().build();
            java.net.http.HttpResponse<String> res = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                throw new IllegalStateException("HTTP " + res.statusCode());
            }
            String body = res.body();
            if (!body.matches("(?s).*\"result\"\\s*:\\s*\"success\".*")) {
                throw new IllegalStateException("unexpected answer");
            }
            // simple reading of {"rates":{"USD":0.0116,...}} without a JSON library
            perInr = new HashMap<>();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([A-Z]{3})\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?(?:[eE][-+]?[0-9]+)?)")
                    .matcher(body);
            while (m.find()) {
                perInr.put(m.group(1), Double.parseDouble(m.group(2)));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Could not get live rates. Type the rates by hand.");
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Could not get live rates (no internet, or the rate service did not answer). Type the rates by hand.");
        }
        int updated = 0;
        List<String> missing = new ArrayList<>();
        for (String code : jdbc.queryForList("SELECT code FROM pcm_currencies WHERE code <> 'INR'", String.class)) {
            Double v = perInr.get(code);
            if (v == null || v <= 0) {
                missing.add(code);
                continue;
            }
            double inrPerUnit = Math.round(1.0 / v * 1_000_000.0) / 1_000_000.0;
            jdbc.update("UPDATE pcm_currencies SET inr_per_unit = ?, source = 'LIVE', updated_at = now(), updated_by_user_id = ? WHERE code = ?",
                    inrPerUnit, me.userId(), code);
            updated++;
        }
        audit.record("PCM_RATES_REFRESHED", "SYSTEM_SETTINGS", null, null, null, null, Map.of("updated", updated));
        return ok(updated + " rates updated" + (missing.isEmpty() ? "." : ". Not found: " + String.join(", ", missing) + "."));
    }

    // ================================================================== loading

    private Settings settings() {
        Map<String, String> m = new HashMap<>();
        jdbc.query("SELECT setting_key, setting_value FROM system_settings WHERE setting_key LIKE 'pcm.%'",
                (rs) -> {
                    m.put(rs.getString(1), rs.getString(2));
                });
        return new Settings(num(m.get("pcm.overheadPct"), 15), num(m.get("pcm.targetMarginPct"), 30), num(m.get("pcm.gstPct"), 18),
                (int) num(m.get("pcm.workingDays"), 22), num(m.get("pcm.hoursPerDay"), 8));
    }

    /** Everything needed for the numbers. projectId = null: all projects. */
    private Data load(Long projectId) {
        Settings s = settings();
        Map<Long, Proj> projects = new LinkedHashMap<>();
        jdbc.query("SELECT p.id, p.project_name, p.status, c.id AS cid, c.client_name FROM projects p JOIN clients c ON c.id = p.client_id"
                + (projectId == null ? "" : " WHERE p.id = " + projectId.longValue()), (rs) -> {
            projects.put(rs.getLong("id"), new Proj(rs.getLong("id"), rs.getString("project_name"), rs.getString("status"),
                    rs.getLong("cid"), rs.getString("client_name")));
        });
        String only = projectId == null ? "" : " AND project_id = " + projectId.longValue();
        Map<Long, Fin> finance = new HashMap<>();
        // contract values are turned into INR here, so every sum below is in INR
        jdbc.query("SELECT f.*, coalesce(c.inr_per_unit, 1) AS rate FROM pcm_project_finance f LEFT JOIN pcm_currencies c ON c.code = f.currency "
                + "WHERE TRUE" + only.replace("project_id", "f.project_id"), (rs) -> {
            finance.put(rs.getLong("project_id"), new Fin(rs.getString("billing_model"), rs.getDouble("contract_value") * rs.getDouble("rate"),
                    rs.getDouble("billable_hours"), ym(rs.getDate("start_month")), ym(rs.getDate("end_month")),
                    rs.getObject("target_margin_pct") == null ? null : rs.getDouble("target_margin_pct"),
                    rs.getObject("overhead_pct") == null ? null : rs.getDouble("overhead_pct")));
        });
        List<Alloc> allocations = jdbc.query("SELECT id, project_id, user_id, allocation_pct, from_month, to_month FROM pcm_allocations "
                + "WHERE active" + only, (rs, i) -> alloc(rs));
        Map<Long, TreeMap<YearMonth, Double>> costs = new HashMap<>();
        jdbc.query("SELECT user_id, effective_from, monthly_ctc + extra_monthly AS total FROM pcm_employee_costs", (rs) -> {
            costs.computeIfAbsent(rs.getLong("user_id"), (k) -> new TreeMap<>()).put(ym(rs.getDate("effective_from")), rs.getDouble("total"));
        });
        List<Exp> expenses = jdbc.query("SELECT project_id, amount, month, recurring, end_month FROM pcm_expenses WHERE active" + only,
                (rs, i) -> new Exp(rs.getLong("project_id"), rs.getDouble("amount"), ym(rs.getDate("month")), rs.getBoolean("recurring"),
                        ym(rs.getDate("end_month"))));
        Map<Long, String[]> people = new LinkedHashMap<>();
        jdbc.query("SELECT id, full_name, employee_code, designation, department FROM users WHERE status = 'ACTIVE'", (rs) -> {
            people.put(rs.getLong("id"), new String[] {rs.getString("full_name"), rs.getString("employee_code"),
                    rs.getString("designation"), rs.getString("department")});
        });
        return new Data(s, projects, finance, allocations, costs, expenses, people);
    }

    private static Alloc alloc(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Alloc(rs.getLong("id"), rs.getLong("project_id"), rs.getLong("user_id"), rs.getDouble("allocation_pct"),
                ym(rs.getDate("from_month")), ym(rs.getDate("to_month")));
    }

    // ================================================================== small helpers

    private AuthenticatedUser superAdmin() {
        AuthenticatedUser me = access.current();
        if (!access.isSuperAdmin(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Project Cost Management is only for the Super Admin");
        }
        return me;
    }

    private void projectExists(long projectId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM projects WHERE id = ?", Long.class, projectId);
        if (n == null || n == 0) {
            throw AccessService.notFound("Project not found");
        }
    }

    private void userActive(long userId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ? AND status = 'ACTIVE'", Long.class, userId);
        if (n == null || n == 0) {
            throw bad("Choose an active person");
        }
    }

    private Map<String, Object> allocationRow(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT project_id, user_id, allocation_pct FROM pcm_allocations WHERE id = ? AND active", id);
        if (rows.isEmpty()) {
            throw AccessService.notFound("Allocation not found");
        }
        return rows.get(0);
    }

    private static MonthRow row(YearMonth m, double[] v) {
        double cost = v[1] + v[2] + v[3];
        return new MonthRow(m.toString(), r2(v[0]), r2(v[1]), r2(v[2]), r2(v[3]), r2(cost), r2(v[0] - cost), margin(v[0] - cost, v[0]));
    }

    private static String health(boolean configured, double revenue, double cost, Double margin, double target) {
        if (!configured) {
            return "NOT_SET";
        }
        if (revenue == 0 && cost == 0) {
            return "IDLE";
        }
        if (margin == null || margin < 0) {
            return "LOSS";
        }
        return margin < target ? "WATCH" : "HEALTHY";
    }

    private static Double margin(double profit, double revenue) {
        return revenue <= 0 ? null : Math.round(profit / revenue * 1000.0) / 10.0;
    }

    private static double hourly(double monthly, Settings s) {
        return monthly / Math.max(1, s.workingDays() * s.hoursPerDay());
    }

    private static int monthsBetween(YearMonth a, YearMonth b) {
        return (int) (b.getYear() * 12L + b.getMonthValue() - (a.getYear() * 12L + a.getMonthValue())) + 1;
    }

    private static YearMonth max(YearMonth a, YearMonth b) {
        return a.isAfter(b) ? a : b;
    }

    private static List<YearMonth> months(YearMonth from, YearMonth to) {
        List<YearMonth> out = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            out.add(m);
        }
        return out;
    }

    private static YearMonth[] range(String fromText, String toText) {
        YearMonth now = YearMonth.now(ZONE);
        YearMonth to = toText == null || toText.isBlank() ? now : ymText(toText, "To");
        YearMonth from = fromText == null || fromText.isBlank() ? to.minusMonths(11) : ymText(fromText, "From");
        if (from.isAfter(to)) {
            throw bad("'From' cannot be after 'To'");
        }
        if (monthsBetween(from, to) > MAX_MONTHS) {
            throw bad("Choose at most " + MAX_MONTHS + " months");
        }
        return new YearMonth[] {from, to};
    }

    private static YearMonth ymText(String text, String label) {
        try {
            YearMonth m = YearMonth.parse(text.trim().substring(0, Math.min(7, text.trim().length())));
            if (m.getYear() < 2000 || m.getYear() > 2100) {
                throw bad(label + " month is out of range");
            }
            return m;
        } catch (DateTimeParseException e) {
            throw bad(label + " month must look like 2026-04");
        }
    }

    private static LocalDate parseMonth(String text, String label, boolean required) {
        if (text == null || text.isBlank()) {
            if (required) {
                throw bad("Choose the " + label.toLowerCase(Locale.ROOT));
            }
            return null;
        }
        return ymText(text, label).atDay(1);
    }

    private static double money(Double v, String label, double max) {
        if (v == null || v.isNaN() || v.isInfinite()) {
            throw bad("Enter the " + label.toLowerCase(Locale.ROOT));
        }
        if (v < 0 || v > max) {
            throw bad(label + " is out of range");
        }
        return Math.round(v * 100.0) / 100.0;
    }

    private static double number(Double v, String label, double min, double max) {
        if (v == null || v.isNaN() || v.isInfinite()) {
            throw bad("Enter " + label.toLowerCase(Locale.ROOT));
        }
        if (v < min || v > max) {
            throw bad(label + " must be between " + fmt(min) + " and " + fmt(max));
        }
        return Math.round(v * 100.0) / 100.0;
    }

    private static double num(String v, double fallback) {
        try {
            return v == null ? fallback : Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String clean(String v, int max) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String t = v.trim().replaceAll("[\\p{Cntrl}&&[^\\n]]", "");
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static double r2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static YearMonth ym(Date d) {
        return d == null ? null : YearMonth.from(d.toLocalDate());
    }

    private static String month(Date d) {
        return d == null ? null : YearMonth.from(d.toLocalDate()).toString();
    }

    private static ResponseStatusException bad(String text) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, text);
    }

    private static Map<String, Object> ok(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("message", text);
        return m;
    }

    private static Map<String, Object> okWith(String text, long id) {
        Map<String, Object> m = ok(text);
        m.put("id", id);
        return m;
    }
}
