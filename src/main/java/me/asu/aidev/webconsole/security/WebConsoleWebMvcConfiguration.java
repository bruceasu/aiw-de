package me.asu.aidev.webconsole.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConsoleWebMvcConfiguration implements WebMvcConfigurer {
    private final WebConsoleSecurityInterceptor interceptor;
    private final me.asu.aidev.worker.protocol.http.WorkerProtocolAccessInterceptor workers;

    public WebConsoleWebMvcConfiguration(WebConsoleSecurityInterceptor interceptor,me.asu.aidev.worker.protocol.http.WorkerProtocolAccessInterceptor workers) {
        this.interceptor = interceptor;
        this.workers=workers;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // The sandbox gives the frame an opaque origin. Only public diagram modules accept it.
        registry.addMapping("/ui/vendor/archyne/assets/**").allowedOrigins("null").allowedMethods("GET", "HEAD");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(workers).addPathPatterns("/api/r1/worker-protocol/**").order(-200);
        registry.addInterceptor(interceptor).addPathPatterns("/ui", "/ui/**","/api/r1/**","/api/tasks","/api/tasks/**","/api/skills","/api/skills/**","/api/issues","/api/issues/**","/api/client-work","/api/client-work/**","/api/telegram","/api/telegram/**")
                .excludePathPatterns("/api/r1/worker-protocol/**","/api/r1/authority/**").order(-100);
    }
}
