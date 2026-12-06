package auth.pymes.integration.api;

import auth.pymes.common.models.dto.request.CreateInvitationRequest;
import auth.pymes.common.models.dto.request.InvitationRegisterRequest;
import auth.pymes.common.models.dto.request.LoginRequest;
import auth.pymes.common.models.dto.request.RegisterRequest;
import auth.pymes.common.models.enums.RoleName;
import auth.pymes.integration.AbstractIntegrationTest;
import auth.pymes.testutil.TestApiPaths;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@DisplayName("Integration Tests - Invitation API")
class InvitationServiceIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String ownerToken;
    private UUID tenantId;
    private final String uniqueId = UUID.randomUUID().toString();
    private final String ownerEmail = "int-owner-" + uniqueId + "@test.com";
    private final String ownerPassword = "SecurePass123!";
    private final String targetEmail = "int-target-" + uniqueId + "@test.com";
    private final String tenantSlug = "int-test-" + uniqueId;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        cleanUp();
        flushRedis();

        RegisterRequest registerRequest = new RegisterRequest(
                "Int Owner", ownerEmail, ownerPassword, "Int Test Corp", tenantSlug);

        // 1. Iniciar registro
        mockMvc.perform(post(TestApiPaths.AUTH_REGISTER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isOk());

        // 2. Capturar token del "email" enviado (DETERMINÍSTICO)
        ArgumentCaptor<Map<String, Object>> variablesCaptor = ArgumentCaptor.forClass(Map.class);
        verify(emailService, atLeastOnce()).send(eq(ownerEmail), anyString(), eq("verification"), variablesCaptor.capture());
        
        String url = (String) variablesCaptor.getValue().get("url");
        String token = url.substring(url.indexOf("token=") + 6, url.indexOf("&email="));

        auth.pymes.common.models.dto.request.VerifyEmailRequest verifyRequest = 
                new auth.pymes.common.models.dto.request.VerifyEmailRequest(token, ownerEmail);
        
        MvcResult result = mockMvc.perform(post(TestApiPaths.AUTH_VERIFY_EMAIL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyRequest)))
                .andExpect(status().isOk())
                .andReturn();

        // 3. Obtener token de acceso de la respuesta de verificación
        String json = result.getResponse().getContentAsString();
        ownerToken = objectMapper.readTree(json).at("/data/accessToken").asText();

        tenantId = jdbcTemplate.queryForObject(
                "SELECT id FROM tenants WHERE slug = ?",
                UUID.class,
                tenantSlug
        );

        jdbcTemplate.update("UPDATE tenants SET max_users = 5 WHERE id = ?", tenantId);
    }

    private void verifyUserEmail(String email) {
        jdbcTemplate.update("UPDATE users SET email_verified_at = CURRENT_TIMESTAMP WHERE email = ?", email);
    }

    private String performLoginAndGetToken(String email, String password) throws Exception {
        LoginRequest loginRequest = new LoginRequest(email, password);
        MvcResult result = mockMvc.perform(post(TestApiPaths.AUTH_LOGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andReturn();
        String json = result.getResponse().getContentAsString();
        com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(json);
        return node.get("data").get("accessToken").asText();
    }

    private void cleanUp() {
        jdbcTemplate.update("DELETE FROM user_tenants WHERE tenant_id IN (SELECT id FROM tenants WHERE slug = ?)", tenantSlug);
        jdbcTemplate.update("DELETE FROM invitations WHERE tenant_id IN (SELECT id FROM tenants WHERE slug = ?)", tenantSlug);
        jdbcTemplate.update("DELETE FROM invitations WHERE email = ?", targetEmail);
        jdbcTemplate.update("DELETE FROM invitations WHERE email = ?", ownerEmail);
        jdbcTemplate.update("DELETE FROM user_tenants WHERE user_id IN (SELECT id FROM users WHERE email = ?)", ownerEmail);
        jdbcTemplate.update("DELETE FROM user_tenants WHERE user_id IN (SELECT id FROM users WHERE email = ?)", targetEmail);
        jdbcTemplate.update("DELETE FROM users WHERE email = ?", ownerEmail);
        jdbcTemplate.update("DELETE FROM users WHERE email = ?", targetEmail);
        jdbcTemplate.update("DELETE FROM tenants WHERE slug = ?", tenantSlug);
    }

    private String createInvitationAndGetToken(String email, RoleName role) throws Exception {
        CreateInvitationRequest request = new CreateInvitationRequest(tenantId, email, role);
        mockMvc.perform(post(TestApiPaths.INVITATIONS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + ownerToken)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        return jdbcTemplate.queryForObject(
                "SELECT token FROM invitations WHERE email = ? AND tenant_id = ?",
                String.class, email, tenantId);
    }

    @Test
    @DisplayName("Owner can invite a new user with ADMIN role")
    void ownerCanInviteAdmin() throws Exception {
        CreateInvitationRequest request = new CreateInvitationRequest(tenantId, targetEmail, RoleName.ADMIN);

        mockMvc.perform(post(TestApiPaths.INVITATIONS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + ownerToken)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(targetEmail))
                .andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andExpect(jsonPath("$.data.accepted").value(false));
    }

    @Test
    @DisplayName("Invite with invalid email format → 400 Bad Request")
    void inviteWithInvalidEmailFormat() throws Exception {
        String invalidEmail = "not-a-valid-email";
        CreateInvitationRequest request = new CreateInvitationRequest(tenantId, invalidEmail, RoleName.VIEWER);

        mockMvc.perform(post(TestApiPaths.INVITATIONS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + ownerToken)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("GET /{token}/info — valid token returns email + tenantName")
    void getInvitationInfo_Success() throws Exception {
        String token = createInvitationAndGetToken(targetEmail, RoleName.ADMIN);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get(TestApiPaths.invitationsTokenInfo(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(targetEmail))
                .andExpect(jsonPath("$.data.tenantName").value("Int Test Corp"));
    }

    @Test
    @DisplayName("GET /{token}/info — expired token → 400")
    void getInvitationInfo_Expired() throws Exception {
        String expiredToken = "expired-token-" + UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO invitations (id, tenant_id, email, role, invited_by, token, expires_at, created_at) " +
                        "VALUES (?, ?, ?, 'ADMIN', (SELECT id FROM users WHERE email = ?), ?, CURRENT_TIMESTAMP - INTERVAL '2 days', CURRENT_TIMESTAMP)",
                UUID.randomUUID(), tenantId, targetEmail, ownerEmail, expiredToken);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get(TestApiPaths.invitationsTokenInfo(expiredToken)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("GET /{token}/info — non-existent token → 404")
    void getInvitationInfo_NotFound() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get(TestApiPaths.invitationsTokenInfo("no-such-token")))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("POST /{token}/register — happy path creates user + returns JWT + login works")
    void registerAndAccept_Success() throws Exception {
        String token = createInvitationAndGetToken(targetEmail, RoleName.CONTABLE);
        InvitationRegisterRequest registerRequest = new InvitationRegisterRequest("Int Member", targetEmail, "MemberPass123!");

        MvcResult result = mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.data.user.email").value(targetEmail.toLowerCase()))
                .andReturn();

        String accessToken = objectMapper.readTree(result.getResponse().getContentAsString())
                .at("/data/accessToken").asText();

        mockMvc.perform(post(TestApiPaths.AUTH_LOGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest(targetEmail, "MemberPass123!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());

        String acceptedAt = jdbcTemplate.queryForObject(
                "SELECT accepted_at::text FROM invitations WHERE token = ?",
                String.class, token);
        org.assertj.core.api.Assertions.assertThat(acceptedAt).isNotNull();
    }

    @Test
    @DisplayName("POST /{token}/register — email already exists → 400 USR004")
    void registerAndAccept_EmailExists() throws Exception {
        String token = createInvitationAndGetToken(targetEmail, RoleName.VIEWER);

        jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password, provider, provider_id, is_active, email_verified_at, created_at) " +
                        "VALUES (?, ?, ?, ?, 'LOCAL', ?, true, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                UUID.randomUUID(), "Dup User", targetEmail, "hashed", targetEmail);

        InvitationRegisterRequest registerAndAcceptRequest = new InvitationRegisterRequest("Dup User", targetEmail, "MemberPass123!");
        mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerAndAcceptRequest)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("POST /{token}/register — expired token → 400")
    void registerAndAccept_Expired() throws Exception {
        String expiredToken = "expired-reg-" + UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO invitations (id, tenant_id, email, role, invited_by, token, expires_at, created_at) " +
                        "VALUES (?, ?, ?, 'ADMIN', (SELECT id FROM users WHERE email = ?), ?, CURRENT_TIMESTAMP - INTERVAL '2 days', CURRENT_TIMESTAMP)",
                UUID.randomUUID(), tenantId, targetEmail, ownerEmail, expiredToken);

        InvitationRegisterRequest registerRequest = new InvitationRegisterRequest("Expired User", targetEmail, "MemberPass123!");

        mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(expiredToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /{token}/register — weak password → 400")
    void registerAndAccept_WeakPassword() throws Exception {
        String token = createInvitationAndGetToken(targetEmail, RoleName.ADMIN);
        InvitationRegisterRequest registerRequest = new InvitationRegisterRequest("Weak User", targetEmail, "123");

        mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /{token}/register — email distinto al invitado → 400, sin usuario ni consumo (DS-004)")
    void registerAndAccept_EmailMismatch() throws Exception {
        String token = createInvitationAndGetToken(targetEmail, RoleName.VIEWER);
        String otherEmail = "int-other-" + uniqueId + "@test.com";

        InvitationRegisterRequest registerRequest = new InvitationRegisterRequest("Intruder", otherEmail, "MemberPass123!");
        mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isBadRequest());

        // La identidad no verificada no se crea y la invitación no se consume (DS-004)
        Integer users = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, otherEmail);
        org.assertj.core.api.Assertions.assertThat(users).isZero();
        String acceptedAt = jdbcTemplate.queryForObject(
                "SELECT accepted_at::text FROM invitations WHERE token = ?", String.class, token);
        org.assertj.core.api.Assertions.assertThat(acceptedAt).isNull();
    }

    @Test
    @DisplayName("POST /{token}/register — mismo correo en mayúsculas → 200 (normalización, DS-004)")
    void registerAndAccept_EmailCaseInsensitive() throws Exception {
        String token = createInvitationAndGetToken(targetEmail, RoleName.VIEWER);

        InvitationRegisterRequest registerRequest = new InvitationRegisterRequest("Case User", targetEmail.toUpperCase(), "MemberPass123!");
        mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.email").value(targetEmail.toLowerCase()));
    }
}