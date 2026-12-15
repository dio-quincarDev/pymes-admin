package dev.dioquincar.gateway_pymes;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class GatewayPymesApplicationTests {

    @Autowired
    private GatewayProperties gatewayProperties;

    @Test
    void contextLoads() {
    }

    // Boot 3.5/Cloud 2025: un boot con rutas huérfanas sería un gateway vacío en silencio
    @Test
    void yamlRoutesBind() {
        List<RouteDefinition> routes = gatewayProperties.getRoutes();
        assertThat(routes).extracting(RouteDefinition::getId)
                .containsExactlyInAnyOrder("core-service-api", "auth-service-api", "auth-service-oauth2");
    }

}
