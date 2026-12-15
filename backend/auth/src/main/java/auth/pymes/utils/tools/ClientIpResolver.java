package auth.pymes.utils.tools;

import jakarta.servlet.http.HttpServletRequest;

/**
 * IP real del cliente para rate limit y auditoría.
 *
 * CF-Connecting-IP: Cloudflare lo sobreescribe en cada request que pasa por él,
 * así que no es spoofable desde el cliente (Lab 3, TM-09/TM-10). En prod todo el
 * tráfico entra por CF, así que este header siempre gana. El X-Forwarded-For NO
 * se lee: su primera entrada la controla el cliente (verificado: curl con XFF
 * forjado terminaba en audit_log.ip_address).
 *
 * shortcut: sin CF, getRemoteAddr() NO es el peer TCP — el RemoteIpValve de Tomcat
 * (forward-headers-strategy: native, proxies internos por defecto) lo reescribe
 * desde el XFF, así que local/red-interna un XFF forjado sigue pasando (verificado
 * e2e). Cubierto por la zona de confianza interna (TM-05/06); si duele, restringir
 * server.tomcat.remoteip.internal-proxies.
 */
public final class ClientIpResolver {

    private ClientIpResolver() {}

    public static String resolve(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String cfIp = request.getHeader("CF-Connecting-IP");
        if (cfIp != null && !cfIp.isBlank()) {
            return cfIp.trim();
        }
        return request.getRemoteAddr();
    }
}
