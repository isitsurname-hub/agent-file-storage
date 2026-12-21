package app.storage.identity;

import app.storage.access.*;
import jakarta.servlet.http.*;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.stereotype.Component;

@Component
public final class Sessions {
    public final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();
    public final HttpSessionCsrfTokenRepository csrf = new HttpSessionCsrfTokenRepository();
    private final AuthenticationManager manager;
    private final Attempts attempts;
    private final Duration lifetime;

    public Sessions(AuthenticationManager manager, Attempts attempts, @Value("${storage.lifetime}") Duration lifetime) {
        this.manager = manager;
        this.attempts = attempts;
        this.lifetime = lifetime;
    }

    public Owner active() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof Owner owner)) return null;
        if (!Instant.now().isBefore(owner.since().plus(lifetime))) throw Failure.unauthorized();
        return owner;
    }

    public Actor actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof Actor a && a.agent()) return a;
        Owner owner = require();
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attrs) {
            var session = attrs.getRequest().getSession(false);
            if (session == null || session.getAttribute("SPRING_SECURITY_CONTEXT") == null)
                throw Failure.unauthorized();
        }
        return Actor.browser(owner);
    }

    public Owner require() {
        Owner owner = active();
        if (owner == null) throw Failure.unauthorized();
        return owner;
    }

    public void guest() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && !(auth instanceof AnonymousAuthenticationToken)) throw Failure.forbidden();
    }

    public Owner login(String input, String password, HttpServletRequest request, HttpServletResponse response) {
        guest();
        String login = Passwords.validate(input, password);
        var release = attempts.login(request.getRemoteAddr(), login);
        try {
            var auth = manager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(login, password));
            release.run();
            request.changeSessionId();
            csrf.saveToken(null, request, response);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(auth);
            SecurityContextHolder.setContext(context);
            contexts.saveContext(context, request, response);
            return (Owner) auth.getPrincipal();
        } catch (BadCredentialsException e) {
            throw Failure.unauthorized();
        }
    }

    public void clear(HttpServletRequest request, HttpServletResponse response) {
        SecurityContextHolder.clearContext();
        var session = request.getSession(false);
        if (session != null) session.invalidate();
        response.addHeader("Set-Cookie", ResponseCookie.from("SESSION", "").maxAge(0)
                .path("/").httpOnly(true).secure(true).sameSite("Lax").build().toString());
    }
}
