package auth.pymes.unit;

import auth.pymes.utils.tools.ClientIpResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    @Test
    @DisplayName("CF-Connecting-IP presente: es la IP del cliente (Cloudflare la sobreescribe)")
    void cfConnectingIp_Presente() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setRemoteAddr("172.18.0.5"); // IP del gateway dentro de la red Docker
        request.addHeader("CF-Connecting-IP", "203.0.113.7");
        // XFF forjado por el cliente: debe ignorarse
        request.addHeader("X-Forwarded-For", "8.8.8.8, 203.0.113.7");

        assertThat(ClientIpResolver.resolve(request)).isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("Sin Cloudflare (local): cae al peer TCP; el XFF forjado NO se usa")
    void sinCf_RemoteAddrYZxffIgnorado() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setRemoteAddr("172.18.0.5");
        request.addHeader("X-Forwarded-For", "8.8.8.8");

        assertThat(ClientIpResolver.resolve(request)).isEqualTo("172.18.0.5");
    }

    @Test
    @DisplayName("Request nulo o CF vacío: null / peer TCP")
    void edgeCases() {
        assertThat(ClientIpResolver.resolve(null)).isNull();

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ping");
        request.setRemoteAddr("10.0.0.1");
        request.addHeader("CF-Connecting-IP", "  ");

        assertThat(ClientIpResolver.resolve(request)).isEqualTo("10.0.0.1");
    }
}
