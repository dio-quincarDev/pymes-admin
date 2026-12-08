package auth.pymes.integration.api;

import auth.pymes.common.config.OAuth2AuthenticationSuccessHandler;
import auth.pymes.common.models.dto.request.CreateInvitationRequest;
import auth.pymes.common.models.dto.request.InvitationRegisterRequest;
import auth.pymes.common.models.dto.request.OAuth2IntentRequest;
import auth.pymes.common.models.dto.request.RegisterRequest;
import auth.pymes.common.models.dto.request.VerifyEmailRequest;
import auth.pymes.common.models.enums.RoleName;
import auth.pymes.integration.AbstractIntegrationTest;
import auth.pymes.service.OAuth2IntentService;
import auth.pymes.testutil.TestApiPaths;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DS-030 (DEXA): los cupos del plan no se eluden. El flujo real es
 * registro → email de verificación → completeRegistration (crea user + tenant FREE), y la
 * materialización de una invitación es POST /{token}/register (email + aceptar, público) o
 * POST /accept (usuario ya autenticado). El re-check con lock en esa transacción es la
 * garantía; el rechazo temprano al invitar es advisory.
 */
@AutoConfigureMockMvc
@DisplayName("Integration: DS-030 — cupos del plan no se eluden (invitaciones + OAuth)")
class InvitacionCupoIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OAuth2IntentService oauth2IntentService;

    @Autowired
    private OAuth2AuthenticationSuccessHandler oauthHandler;

    private final String uniqueId = UUID.randomUUID().toString();
    private final String ownerEmail = "cupo-owner-" + uniqueId + "@test.com";
    private final String ownerPassword = "SecurePass123!";
    private final String tenantSlug = "cupo-" + uniqueId;

    private String ownerToken;
    private UUID tenantId;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        flushRedis();

        // 1. Registro pendiente en Redis (no crea usuario ni tenant todavía)
        RegisterRequest registerRequest = new RegisterRequest(
                "Cupo Owner", ownerEmail, ownerPassword, "Cupo Corp", tenantSlug);
        mockMvc.perform(post(TestApiPaths.AUTH_REGISTER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isOk());

        // 2. Token del email de verificación (mock de EmailService, patrón del repo)
        ArgumentCaptor<Map<String, Object>> variablesCaptor = ArgumentCaptor.forClass(Map.class);
        verify(emailService, atLeastOnce()).send(
                eq(ownerEmail), anyString(), eq("verification"), variablesCaptor.capture());
        String url = (String) variablesCaptor.getValue().get("url");
        String token = url.substring(url.indexOf("token=") + 6, url.indexOf("&email="));

        // 3. Verificar email → completeRegistration materializa user + tenant FREE
        MvcResult result = mockMvc.perform(post(TestApiPaths.AUTH_VERIFY_EMAIL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new VerifyEmailRequest(token, ownerEmail))))
                .andExpect(status().isOk())
                .andReturn();
        ownerToken = objectMapper.readTree(result.getResponse().getContentAsString())
                .at("/data/accessToken").asText();
        tenantId = jdbcTemplate.queryForObject(
                "SELECT id FROM tenants WHERE slug = ?", UUID.class, tenantSlug);

        // El tenant FREE nace con maxUsers=2 (owner + 1): el escenario ya tiene 1 asiento libre.
    }

    @Test
    @DisplayName("2 invitaciones con 1 cupo libre → A 200, B 409 TNT007 (las pendientes cuentan)")
    void invitacionesPendientesConsumenCupo() throws Exception {
        invitar("cupo-a-" + uniqueId + "@test.com")
                .andExpect(status().isOk());

        invitar("cupo-b-" + uniqueId + "@test.com")
                .andExpect(status().isConflict())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("TNT007"));
    }

    @Test
    @DisplayName("2 invitaciones legacy (SQL), 1 cupo: registrar+aceptar A y B → A 200, B 409")
    void aceptarLegacySecuencial() throws Exception {
        String emailA = "legacy-a-" + uniqueId + "@test.com";
        String emailB = "legacy-b-" + uniqueId + "@test.com";
        String tokenA = insertarInvitacionLegacy(emailA);
        String tokenB = insertarInvitacionLegacy(emailB);

        registrarYAceptar(tokenA, emailA).andExpect(status().isOk());

        registrarYAceptar(tokenB, emailB)
                .andExpect(status().isConflict())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("TNT007"));

        assertThat(contarMiembros()).isEqualTo(2);
    }

    @Test
    @DisplayName("2 invitaciones legacy, 1 cupo, EN PARALELO → 1 éxito, 1 TNT007 (lock del tenant)")
    void aceptarLegacyConcurrente() throws Exception {
        String emailA = "conc-a-" + uniqueId + "@test.com";
        String emailB = "conc-b-" + uniqueId + "@test.com";
        String tokenA = insertarInvitacionLegacy(emailA);
        String tokenB = insertarInvitacionLegacy(emailB);

        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> tasks = List.of(
                    () -> aceptarEnHilo(tokenA, emailA, barrier),
                    () -> aceptarEnHilo(tokenB, emailB, barrier));
            List<Future<Integer>> futures = pool.invokeAll(tasks);
            List<Integer> statuses = futures.stream().map(f -> {
                try {
                    return f.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).toList();

            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(contarMiembros()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("OAuth con intent y usuario ya OWNER → redirect error=TNT008, sin 2ª empresa")
    void oauthIntentNoCreaSegundaEmpresa() throws Exception {
        String intentId = oauth2IntentService
                .createIntent(new OAuth2IntentRequest("OAuth Corp", "oauth-" + uniqueId)).intentId();

        // El handler se invoca directo: simular el callback OAuth2 es más costoso que esto
        MockHttpServletRequest oauthRequest = new MockHttpServletRequest();
        oauthRequest.setCookies(new Cookie("oauth2_intent", intentId));
        MockHttpServletResponse oauthResponse = new MockHttpServletResponse();
        OAuth2User principal = new DefaultOAuth2User(
                List.of(), Map.of("email", ownerEmail, "name", "Owner"), "email");
        Authentication oauthAuth = new OAuth2AuthenticationToken(
                principal, principal.getAuthorities(), "google");

        oauthHandler.onAuthenticationSuccess(oauthRequest, oauthResponse, oauthAuth);

        assertThat(oauthResponse.getRedirectedUrl()).contains("error=TNT008");
        assertThat(contarEmpresasOwner(ownerEmail)).isEqualTo(1);
    }

    // --- Helpers ---

    private ResultActions invitar(String email) throws Exception {
        CreateInvitationRequest request = new CreateInvitationRequest(tenantId, email, RoleName.VIEWER);
        return mockMvc.perform(post(TestApiPaths.INVITATIONS)
                .header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)));
    }

    private ResultActions registrarYAceptar(String token, String email) throws Exception {
        InvitationRegisterRequest request = new InvitationRegisterRequest("Invitado", email, "MemberPass123!");
        return mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)));
    }

    private int aceptarEnHilo(String token, String email, CyclicBarrier barrier) throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        InvitationRegisterRequest request = new InvitationRegisterRequest("Invitado", email, "MemberPass123!");
        return mockMvc.perform(post(TestApiPaths.invitationsTokenRegister(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andReturn().getResponse().getStatus();
    }

    /** Invitación "legacy": insertada sin pasar por el rechazo temprano de createInvitation. */
    private String insertarInvitacionLegacy(String email) {
        String token = UUID.randomUUID().toString();
        UUID ownerId = jdbcTemplate.queryForObject(
                "SELECT user_id FROM user_tenants WHERE tenant_id = ? AND role = 'OWNER'",
                UUID.class, tenantId);
        jdbcTemplate.update("""
                INSERT INTO invitations (id, tenant_id, email, role, invited_by, token, expires_at, created_at)
                VALUES (?, ?, ?, 'VIEWER', ?, ?, CURRENT_TIMESTAMP + INTERVAL '7 days', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), tenantId, email, ownerId, token);
        return token;
    }

    private int contarMiembros() {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_tenants WHERE tenant_id = ? AND is_active = true",
                Integer.class, tenantId);
    }

    private int contarEmpresasOwner(String email) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM user_tenants ut
                JOIN users u ON u.id = ut.user_id
                WHERE u.email = ? AND ut.role = 'OWNER' AND ut.is_active = true
                """, Integer.class, email);
    }
}
