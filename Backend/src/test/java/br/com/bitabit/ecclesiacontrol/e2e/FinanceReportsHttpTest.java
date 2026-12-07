package br.com.bitabit.ecclesiacontrol.e2e;

import br.com.bitabit.ecclesiacontrol.auth.domain.Role;
import br.com.bitabit.ecclesiacontrol.auth.domain.User;
import br.com.bitabit.ecclesiacontrol.auth.domain.UserFilialRole;
import br.com.bitabit.ecclesiacontrol.auth.repository.RoleRepository;
import br.com.bitabit.ecclesiacontrol.auth.repository.UserFilialRoleRepository;
import br.com.bitabit.ecclesiacontrol.auth.repository.UserRepository;
import br.com.bitabit.ecclesiacontrol.core.testsupport.AbstractIntegrationTest;
import br.com.bitabit.ecclesiacontrol.finance.repository.ChartOfAccountRepository;
import br.com.bitabit.ecclesiacontrol.tenant.domain.Tenant;
import br.com.bitabit.ecclesiacontrol.tenant.repository.TenantRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Filtros e totais de lançamentos e de contas a pagar. Sem @Transactional de propósito. */
@AutoConfigureMockMvc
class FinanceReportsHttpTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "password123";
    private static String passwordHash;

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TenantRepository tenants;
    @Autowired private UserRepository users;
    @Autowired private UserFilialRoleRepository assignments;
    @Autowired private RoleRepository roles;
    @Autowired private ChartOfAccountRepository accounts;
    @Autowired private PasswordEncoder encoder;

    private String treasurerA, treasurerB;
    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp() throws Exception {
        clean();
        Tenant filialA = tenants.save(Tenant.builder().name("Rel A " + UUID.randomUUID()).type(Tenant.TenantType.FILIAL).build());
        Tenant filialB = tenants.save(Tenant.builder().name("Rel B " + UUID.randomUUID()).type(Tenant.TenantType.FILIAL).build());
        treasurerA = login(staff(filialA, Role.RoleName.TESOUREIRO_FILIAL));
        treasurerB = login(staff(filialB, Role.RoleName.TESOUREIRO_FILIAL));
    }

    @AfterEach
    void tearDown() {
        clean();
    }

    // ---------------------------------------------------------------- lançamentos

    @Test
    void transactionsCanBeFilteredByTypeAndDateAndSummedOverTheWholeFilter() throws Exception {
        transaction("REC-001", "100.00", today.minusDays(20));
        transaction("DESP-001", "40.00", today.minusDays(10));
        transaction("DESP-001", "25.50", today.minusDays(2));
        transaction("DESP-002", "10.00", today.minusDays(1));

        // sem filtro: tudo
        mvc.perform(get("/finance/transactions").header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(4));
        // só despesas
        mvc.perform(get("/finance/transactions?type=DESPESA").header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(3));
        // despesas dos últimos 5 dias (inclusive)
        mvc.perform(get("/finance/transactions?type=DESPESA&from=" + today.minusDays(5) + "&to=" + today)
                .header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(2));
        // só data inicial
        mvc.perform(get("/finance/transactions?from=" + today.minusDays(10)).header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(3));
        // a página pode ser menor que o total do filtro; o resumo soma tudo
        mvc.perform(get("/finance/transactions?type=DESPESA&size=1").header("Authorization", treasurerA))
            .andExpect(jsonPath("$.content.length()").value(1))
            .andExpect(jsonPath("$.totalElements").value(3));

        mvc.perform(get("/finance/transactions/summary?type=DESPESA").header("Authorization", treasurerA))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.type").value("DESPESA"))
            .andExpect(jsonPath("$.count").value(3))
            .andExpect(jsonPath("$.totalExpense").value(75.5))
            .andExpect(jsonPath("$.totalIncome").value(0))
            .andExpect(jsonPath("$.balance").value(-75.5))
            .andExpect(jsonPath("$.byAccount.length()").value(2));

        mvc.perform(get("/finance/transactions/summary?type=DESPESA&from=" + today.minusDays(15))
                .header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalExpense").value(75.5));
        mvc.perform(get("/finance/transactions/summary?type=DESPESA&from=" + today.minusDays(5))
                .header("Authorization", treasurerA))
            .andExpect(jsonPath("$.count").value(2))
            .andExpect(jsonPath("$.totalExpense").value(35.5));

        mvc.perform(get("/finance/transactions/summary").header("Authorization", treasurerA))
            .andExpect(jsonPath("$.count").value(4))
            .andExpect(jsonPath("$.totalIncome").value(100.0))
            .andExpect(jsonPath("$.totalExpense").value(75.5))
            .andExpect(jsonPath("$.balance").value(24.5))
            .andExpect(jsonPath("$.byAccount.length()").value(3));
    }

    @Test
    void transactionFiltersRejectAnInvertedRangeAndStayInsideTheActiveFilial() throws Exception {
        transaction("DESP-001", "40.00", today.minusDays(1));

        mvc.perform(get("/finance/transactions?from=" + today + "&to=" + today.minusDays(3))
                .header("Authorization", treasurerA))
            .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/finance/transactions/summary?from=" + today + "&to=" + today.minusDays(3))
                .header("Authorization", treasurerA))
            .andExpect(status().isUnprocessableEntity());

        // outra filial não vê nada, nem na lista nem no resumo
        mvc.perform(get("/finance/transactions?type=DESPESA").header("Authorization", treasurerB))
            .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/finance/transactions/summary").header("Authorization", treasurerB))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(0))
            .andExpect(jsonPath("$.totalExpense").value(0))
            .andExpect(jsonPath("$.byAccount.length()").value(0));
    }

    // ---------------------------------------------------------------- contas a pagar

    @Test
    void payablesCanBeListedAndSummedByDueDateWindow() throws Exception {
        String account = accountId("DESP-001");
        payable(account, "Atrasada", "100.00", today.minusDays(3));
        String paidInFull = payable(account, "Paga", "200.00", today.plusDays(2));
        String partlyPaid = payable(account, "Parcial", "300.00", today.plusDays(5));
        payable(account, "Mes que vem", "400.00", today.plusDays(20));

        settle(paidInFull, "200.00");
        settle(partlyPaid, "50.00");

        // sem datas: tudo que ainda está em aberto (pendente, parcial, vencida)
        mvc.perform(get("/finance/payables/summary").header("Authorization", treasurerA))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(3))
            .andExpect(jsonPath("$.totalAmount").value(800.0))
            .andExpect(jsonPath("$.settledAmount").value(50.0))
            .andExpect(jsonPath("$.remainingAmount").value(750.0))
            .andExpect(jsonPath("$.statuses.length()").value(3));

        // próxima semana: só o que vence entre hoje e hoje+7 e ainda deve
        String nextWeek = "dueFrom=" + today + "&dueTo=" + today.plusDays(7);
        mvc.perform(get("/finance/payables/summary?" + nextWeek).header("Authorization", treasurerA))
            .andExpect(jsonPath("$.count").value(1))
            .andExpect(jsonPath("$.totalAmount").value(300.0))
            .andExpect(jsonPath("$.settledAmount").value(50.0))
            .andExpect(jsonPath("$.remainingAmount").value(250.0));

        // quem quer as atrasadas junto começa a janela antes de hoje
        mvc.perform(get("/finance/payables/summary?dueFrom=" + today.minusDays(10) + "&dueTo=" + today.plusDays(7))
                .header("Authorization", treasurerA))
            .andExpect(jsonPath("$.count").value(2))
            .andExpect(jsonPath("$.totalAmount").value(400.0))
            .andExpect(jsonPath("$.remainingAmount").value(350.0));

        // situação explícita
        mvc.perform(get("/finance/payables/summary?status=PAGO&" + nextWeek).header("Authorization", treasurerA))
            .andExpect(jsonPath("$.count").value(1))
            .andExpect(jsonPath("$.totalAmount").value(200.0))
            .andExpect(jsonPath("$.remainingAmount").value(0))
            .andExpect(jsonPath("$.statuses[0]").value("PAGO"));

        // lista com os mesmos filtros
        mvc.perform(get("/finance/payables?" + nextWeek).header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(2));
        mvc.perform(get("/finance/payables?status=PARCIAL&" + nextWeek).header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].payeeName").value("Parcial"));
        mvc.perform(get("/finance/payables?status=PENDENTE&" + nextWeek).header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/finance/payables").header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(4));
        mvc.perform(get("/finance/payables?status=PENDENTE").header("Authorization", treasurerA))
            .andExpect(jsonPath("$.totalElements").value(2));
    }

    @Test
    void payableFiltersRejectAnInvertedRangeAndStayInsideTheActiveFilial() throws Exception {
        payable(accountId("DESP-001"), "Luz", "90.00", today.plusDays(1));

        mvc.perform(get("/finance/payables?dueFrom=" + today.plusDays(5) + "&dueTo=" + today)
                .header("Authorization", treasurerA))
            .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/finance/payables/summary?dueFrom=" + today.plusDays(5) + "&dueTo=" + today)
                .header("Authorization", treasurerA))
            .andExpect(status().isUnprocessableEntity());

        mvc.perform(get("/finance/payables").header("Authorization", treasurerB))
            .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/finance/payables/summary").header("Authorization", treasurerB))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(0))
            .andExpect(jsonPath("$.totalAmount").value(0))
            .andExpect(jsonPath("$.remainingAmount").value(0));
    }

    // ---------------------------------------------------------------- apoio

    private void transaction(String accountCode, String amount, LocalDate date) throws Exception {
        mvc.perform(post("/finance/transactions").header("Authorization", treasurerA).contentType(APPLICATION_JSON)
                .content("{\"accountId\":\"" + accountId(accountCode) + "\",\"amount\":" + amount
                        + ",\"transactionDate\":\"" + date + "\"}"))
            .andExpect(status().isCreated());
    }

    private String payable(String accountId, String payee, String amount, LocalDate dueDate) throws Exception {
        String body = mvc.perform(post("/finance/payables").header("Authorization", treasurerA)
                .contentType(APPLICATION_JSON)
                .content("{\"accountId\":\"" + accountId + "\",\"payeeName\":\"" + payee + "\",\"amount\":" + amount
                        + ",\"dueDate\":\"" + dueDate + "\",\"expenseKind\":\"FIXA\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.read(body, "$.id");
    }

    private void settle(String payableId, String amount) throws Exception {
        mvc.perform(post("/finance/payables/" + payableId + "/settlements").header("Authorization", treasurerA)
                .contentType(APPLICATION_JSON)
                .content("{\"amount\":" + amount + ",\"transactionDate\":\"" + today + "\"}"))
            .andExpect(status().isOk());
    }

    private String accountId(String code) {
        return accounts.findAll().stream().filter(a -> a.getCode().equals(code))
            .findFirst().orElseThrow().getId().toString();
    }

    private User staff(Tenant filial, Role.RoleName role) {
        if (passwordHash == null) passwordHash = encoder.encode(PASSWORD);
        User u = users.save(User.builder().tenant(filial).email(UUID.randomUUID() + "@e2e.local")
                .fullName("E2E").passwordHash(passwordHash).status(User.UserStatus.ACTIVE).build());
        assignments.save(UserFilialRole.builder().user(u).filial(filial)
                .role(roles.findByName(role).orElseThrow()).build());
        return u;
    }

    private String login(User u) throws Exception {
        String body = mvc.perform(post("/auth/login").contentType(APPLICATION_JSON)
                .content("{\"email\":\"" + u.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    private void clean() {
        assertThat(jdbc.queryForObject("select current_database()", String.class)).endsWith("_test");
        jdbc.execute("TRUNCATE TABLE tenant, users, audit_log CASCADE");
    }
}
