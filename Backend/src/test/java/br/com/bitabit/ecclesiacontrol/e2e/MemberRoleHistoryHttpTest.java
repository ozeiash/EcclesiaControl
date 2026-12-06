package br.com.bitabit.ecclesiacontrol.e2e;

import br.com.bitabit.ecclesiacontrol.auth.domain.Role;
import br.com.bitabit.ecclesiacontrol.auth.domain.User;
import br.com.bitabit.ecclesiacontrol.auth.domain.UserFilialRole;
import br.com.bitabit.ecclesiacontrol.auth.repository.RoleRepository;
import br.com.bitabit.ecclesiacontrol.auth.repository.UserFilialRoleRepository;
import br.com.bitabit.ecclesiacontrol.auth.repository.UserRepository;
import br.com.bitabit.ecclesiacontrol.core.testsupport.AbstractIntegrationTest;
import br.com.bitabit.ecclesiacontrol.tenant.domain.Tenant;
import br.com.bitabit.ecclesiacontrol.tenant.repository.TenantRepository;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Histórico ministerial ponta a ponta: datas, e o "cargo atual" do membro acompanhando o histórico.
 * Sem @Transactional de propósito (ver SecurityChainHttpTest).
 */
@AutoConfigureMockMvc
class MemberRoleHistoryHttpTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "password123";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TenantRepository tenants;
    @Autowired private UserRepository users;
    @Autowired private UserFilialRoleRepository assignments;
    @Autowired private RoleRepository roles;
    @Autowired private PasswordEncoder encoder;

    private Tenant filialA, filialB;
    private String secretaryA, secretaryB;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        filialA = tenants.save(Tenant.builder().name("E2E A " + UUID.randomUUID()).type(Tenant.TenantType.FILIAL).build());
        filialB = tenants.save(Tenant.builder().name("E2E B " + UUID.randomUUID()).type(Tenant.TenantType.FILIAL).build());
        secretaryA = loginStaff(filialA);
        secretaryB = loginStaff(filialB);
    }

    @AfterEach
    void tearDown() {
        clean();
    }

    @Test
    void openRoleBecomesTheCurrentRoleAndIsListedAsInProgress() throws Exception {
        String member = createMember(secretaryA);
        addRole(secretaryA, member, "Diácono", "2024-03-01", null).andExpect(status().isCreated())
            .andExpect(jsonPath("$.role").value("Diácono"))
            .andExpect(jsonPath("$.endedAt").doesNotExist());

        assertThat(currentRole(member)).isEqualTo("Diácono");
        mvc.perform(get("/members/" + member + "/role-history").header("Authorization", secretaryA))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].startedAt").value("2024-03-01"));
    }

    @Test
    void pastRoleWithAnEndDateDoesNotOverwriteTheCurrentRole() throws Exception {
        String member = createMember(secretaryA);
        addRole(secretaryA, member, "Presbítero", "2025-01-01", null).andExpect(status().isCreated());
        addRole(secretaryA, member, "Diácono", "2015-01-01", "2020-12-31").andExpect(status().isCreated());

        assertThat(currentRole(member)).isEqualTo("Presbítero");
        // o histórico vem do início mais recente para o mais antigo
        mvc.perform(get("/members/" + member + "/role-history").header("Authorization", secretaryA))
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].role").value("Presbítero"))
            .andExpect(jsonPath("$[1].role").value("Diácono"));
    }

    @Test
    void endDateBeforeStartDateIsRejected() throws Exception {
        String member = createMember(secretaryA);
        addRole(secretaryA, member, "Diácono", "2024-03-01", "2024-02-01").andExpect(status().isUnprocessableEntity());
        addRole(secretaryA, member, "Diácono", null, null).andExpect(status().isBadRequest());
        mvc.perform(get("/members/" + member + "/role-history").header("Authorization", secretaryA))
            .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void closingTheOnlyOpenRoleClearsTheCurrentRoleAndDefaultsToToday() throws Exception {
        String member = createMember(secretaryA);
        String id = roleId(addRole(secretaryA, member, "Diácono", "2024-03-01", null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());

        mvc.perform(patch("/members/" + member + "/role-history/" + id + "/close").header("Authorization", secretaryA))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.endedAt").value(LocalDate.now().toString()));
        assertThat(currentRole(member)).isNull();
    }

    @Test
    void closingARoleFallsBackToAnotherOpenOneAndLeavesAHandTypedRoleAlone() throws Exception {
        String member = createMember(secretaryA);
        String presbitero = roleId(addRole(secretaryA, member, "Presbítero", "2020-01-01", null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String tesoureiro = roleId(addRole(secretaryA, member, "Tesoureiro", "2025-06-01", null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        assertThat(currentRole(member)).isEqualTo("Tesoureiro");   // o de início mais recente

        mvc.perform(patch("/members/" + member + "/role-history/" + tesoureiro + "/close?endedAt=2026-11-30")
                .header("Authorization", secretaryA)).andExpect(status().isOk());
        assertThat(currentRole(member)).isEqualTo("Presbítero");

        // cargo digitado à mão no cadastro, diferente do que está sendo encerrado, não é apagado
        jdbc.update("update members set ministry_role = 'Cargo digitado à mão' where id = ?::uuid", member);
        mvc.perform(patch("/members/" + member + "/role-history/" + presbitero + "/close?endedAt=2026-12-01")
                .header("Authorization", secretaryA)).andExpect(status().isOk());
        assertThat(currentRole(member)).isEqualTo("Cargo digitado à mão");
    }

    @Test
    void closeRules() throws Exception {
        String member = createMember(secretaryA);
        String id = roleId(addRole(secretaryA, member, "Diácono", "2024-03-01", null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String url = "/members/" + member + "/role-history/" + id + "/close";

        mvc.perform(patch(url + "?endedAt=2024-02-28").header("Authorization", secretaryA))
            .andExpect(status().isUnprocessableEntity());               // antes do início
        mvc.perform(patch(url + "?endedAt=2026-01-31").header("Authorization", secretaryB))
            .andExpect(status().isNotFound());                          // outra filial
        mvc.perform(patch(url + "?endedAt=2026-01-31").header("Authorization", secretaryA))
            .andExpect(status().isOk());
        mvc.perform(patch(url + "?endedAt=2026-02-28").header("Authorization", secretaryA))
            .andExpect(status().isUnprocessableEntity());               // já encerrado: não sobrescreve a data
    }

    // ---------------------------------------------------------------- apoio

    private org.springframework.test.web.servlet.ResultActions addRole(String token, String memberId, String role,
                                                                       String start, String end) throws Exception {
        String json = "{\"role\":\"" + role + "\""
                + (start == null ? "" : ",\"startedAt\":\"" + start + "\"")
                + (end == null ? "" : ",\"endedAt\":\"" + end + "\"") + "}";
        return mvc.perform(post("/members/" + memberId + "/role-history").header("Authorization", token)
                .contentType(APPLICATION_JSON).content(json));
    }

    private String roleId(String body) {
        return JsonPath.read(body, "$.id");
    }

    private String currentRole(String memberId) throws Exception {
        String body = mvc.perform(get("/members/" + memberId).header("Authorization", secretaryA))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        try {
            return JsonPath.read(body, "$.currentRole");
        } catch (PathNotFoundException absent) {   // a API omite campos nulos
            return null;
        }
    }

    private String createMember(String token) throws Exception {
        String body = mvc.perform(post("/members").header("Authorization", token).contentType(APPLICATION_JSON)
                .content("{\"fullName\":\"Membro " + UUID.randomUUID() + "\",\"birthDate\":\"1990-05-10\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private String loginStaff(Tenant filial) throws Exception {
        User u = users.save(User.builder().tenant(filial).email(UUID.randomUUID() + "@e2e.local")
                .fullName("E2E secretaria").passwordHash(encoder.encode(PASSWORD)).status(User.UserStatus.ACTIVE).build());
        assignments.save(UserFilialRole.builder().user(u).filial(filial)
                .role(roles.findByName(Role.RoleName.SECRETARIO_FILIAL).orElseThrow()).build());
        String body = mvc.perform(post("/auth/login").contentType(APPLICATION_JSON)
                .content("{\"email\":\"" + u.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    private void clean() {
        assertThat(jdbc.queryForObject("select current_database()", String.class)).endsWith("_test");
        jdbc.execute("TRUNCATE TABLE tenant, users, audit_log CASCADE");
    }
}
