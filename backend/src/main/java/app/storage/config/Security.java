package app.storage.config;

import app.storage.access.*;
import app.storage.identity.*;
import app.storage.web.errors.Errors;
import app.storage.operations.AccessApi;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Collections;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class Security {
    private static final String API = "/api/browser";

    private HttpSecurity common(HttpSecurity http) throws Exception {
        return http.formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives(
                        "default-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, _) -> Errors.send(res,
                                req.getRequestURI().startsWith(API + "/") ? Failure.unauthorized() : Failure.forbidden()))
                        .accessDeniedHandler((_, res, _) -> Errors.send(res, Failure.forbidden())));
    }

    @Bean @Order(1)
    SecurityFilterChain agent(HttpSecurity http, Bearers bearers, Attempts attempts, AccessApi access) throws Exception {
        return common(http.securityMatcher("/api/agent/**"))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterBefore(new AgentGate(bearers, attempts, access), AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(r -> r
                        .requestMatchers(HttpMethod.GET, "/api/agent/root", "/api/agent/nodes/{id}",
                                "/api/agent/folders/{id}/children", "/api/agent/files/{id}/content").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/agent/folders/{id}/children",
                                "/api/agent/folders/{id}/files").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/agent/files/{id}/content").authenticated()
                        .anyRequest().denyAll()).build();
    }

    @Bean
    SecurityFilterChain browser(HttpSecurity http, Sessions sessions, Attempts attempts) throws Exception {
        return common(http)
                .securityContext(c -> c.securityContextRepository(sessions.contexts).requireExplicitSave(true))
                .csrf(c -> c.csrfTokenRepository(sessions.csrf))
                .addFilterBefore(new BrowserGate(sessions, attempts), CsrfFilter.class)
                .authorizeHttpRequests(r -> r
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/assets/**",
                                "/internal/live", "/internal/ready", API + "/csrf").permitAll()
                        .requestMatchers(HttpMethod.POST, API + "/users", API + "/session").anonymous()
                        .requestMatchers(HttpMethod.GET, API + "/session", API + "/workspace",
                                API + "/nodes/{id}", API + "/folders/{id}/children").authenticated()
                        .requestMatchers(HttpMethod.DELETE, API + "/session").authenticated()
                        .requestMatchers(HttpMethod.POST, API + "/folders/{id}/children").authenticated()
                        .requestMatchers(HttpMethod.GET, API + "/tokens", API + "/history",
                                API + "/files/{id}/content").authenticated()
                        .requestMatchers(HttpMethod.DELETE, API + "/tokens/{id}", API + "/nodes/{id}").authenticated()
                        .requestMatchers(HttpMethod.POST, API + "/tokens", API + "/nodes/{id}/move-preview",
                                API + "/nodes/{id}/move", API + "/folders/{id}/files").authenticated()
                        .requestMatchers(HttpMethod.PUT, API + "/files/{id}/content").authenticated()
                        .requestMatchers(HttpMethod.PATCH, API + "/nodes/{id}").authenticated()
                        .anyRequest().denyAll()).build();
    }

    private static final class AgentGate extends OncePerRequestFilter {
        private final Bearers bearers;
        private final Attempts attempts;
        private final AccessApi access;

        AgentGate(Bearers bearers, Attempts attempts, AccessApi access) {
            this.bearers = bearers;
            this.attempts = attempts;
            this.access = access;
        }

        @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws IOException, ServletException {
            try {
                if (!req.isSecure() || !Collections.list(req.getHeaders("Host")).equals(java.util.List.of("localhost:8443"))
                        || req.getHeader("Cookie") != null || req.getHeader("X-CSRF-TOKEN") != null)
                    throw Failure.forbidden();
                attempts.request(req.getRemoteAddr(), null);
                var headers = Collections.list(req.getHeaders("Authorization"));
                if (headers.size() != 1) throw Failure.unauthorized();
                var actor = bearers.authenticate(headers.getFirst());
                attempts.subject(actor.token());
                SecurityContextHolder.getContext().setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(actor, null, java.util.List.of()));
                var method = req.getMethod();
                var path = req.getRequestURI();
                if (method.equals("DELETE") || method.equals("PATCH") || path.endsWith("/move")
                        || path.endsWith("/move-preview")) access.forbidden(method, path);
            } catch (Failure e) {
                Errors.send(res, e);
                return;
            } catch (RuntimeException error) {
                Errors.send(res, Failure.unavailable());
                return;
            }
            chain.doFilter(req, res);
        }
    }

    private static final class BrowserGate extends OncePerRequestFilter {
        private final Sessions sessions;
        private final Attempts attempts;

        BrowserGate(Sessions sessions, Attempts attempts) {
            this.sessions = sessions;
            this.attempts = attempts;
        }

        private boolean single(HttpServletRequest request, String name, String expected) {
            var values = Collections.list(request.getHeaders(name));
            return values.size() == 1 && values.getFirst().equals(expected);
        }

        @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws IOException, ServletException {
            boolean write = !req.getMethod().equals("GET");
            try {
                if (!req.isSecure() || !single(req, "Host", "localhost:8443")
                        || req.getHeader("Authorization") != null
                        || ((write || req.getHeader("Origin") != null)
                            && !single(req, "Origin", "https://localhost:8443"))) throw Failure.forbidden();
                Owner owner = sessions.active();
                if (req.getRequestURI().startsWith("/api/")) {
                    if (owner != null && req.getMethod().equals("DELETE") && req.getRequestURI().startsWith(API + "/tokens/"))
                        attempts.revocation(owner.user());
                    else attempts.request(req.getRemoteAddr(), owner == null ? null : owner.user());
                }
                if (write && Collections.list(req.getHeaders("X-CSRF-TOKEN")).size() != 1)
                    throw Failure.forbidden();
            } catch (Failure e) {
                if (e.status == 401) sessions.clear(req, res);
                Errors.send(res, e);
                return;
            }
            chain.doFilter(req, res);
        }
    }
}
