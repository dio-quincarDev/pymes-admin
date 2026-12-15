package core_pymes.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final BusinessAuditInterceptor businessAuditInterceptor;

    public WebMvcConfig(BusinessAuditInterceptor businessAuditInterceptor) {
        this.businessAuditInterceptor = businessAuditInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(businessAuditInterceptor);
    }
}
