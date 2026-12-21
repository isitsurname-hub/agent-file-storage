package app.storage;

import app.storage.access.*;
import app.storage.identity.*;
import app.storage.operations.Storage;
import app.storage.volume.PairLease;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class PolicyTest {
    @MockitoBean PairLease lease;
    @Autowired Storage storage;
    @Autowired Sessions sessions;
    @Autowired app.storage.operations.FilesApi files;
    @Autowired app.storage.operations.AccessApi access;
    @Autowired app.storage.operations.Moves moves;
    @Autowired RequestMappingHandlerMapping routes;

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void perimeter(@Autowired org.springframework.web.context.WebApplicationContext app,
                         @Autowired org.springframework.security.web.FilterChainProxy security) throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(app)
                .addFilters(security).build();
        for (String path : List.of("/login", "/logout", "/private/marker", "/actuator/env",
                "/error", "/api/agent/root", "/api/browser/workspace", "/api/browser/history")) {
            var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get(path).secure(true).header("Host", "localhost:8443")).andReturn();
            assertTrue(Set.of(401, 403).contains(result.getResponse().getStatus()), path);
            assertNull(result.getRequest().getSession(false));
        }
    }

    @Test void noDirectAccess() {
        UUID id = UUID.randomUUID();
        for (Runnable operation : List.<Runnable>of(storage::workspace, () -> storage.stat(id),
                () -> storage.list(id, null, null), () -> storage.mkdir(id, "a"), () -> storage.rename(id, "b"))) {
            assertEquals(401, assertThrows(Failure.class, operation::run).status);
        }
        var context = SecurityContextHolder.getContext();
        var agent = new Actor(new Owner(id, null, id, null), id, id, true);
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(agent, null, List.of()));
        var book = new app.storage.operations.Moves.Book();
        for (Runnable operation : List.<Runnable>of(storage::workspace, () -> storage.rename(id, "x"),
                () -> files.delete(id), () -> moves.preview(id, id, book), () -> moves.move(id, id, book),
                () -> access.revoke(id), () -> access.tokens(null, null, null), () -> access.history(null, null, null),
                () -> access.issue(id, "a", "READ", 1))) {
            assertThrows(Failure.class, operation::run);
        }
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("untrusted", null, List.of()));
        assertThrows(Failure.class, storage::workspace);
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new Owner(id, "test", id, Instant.now().minusSeconds(28800)), null, List.of()));
        assertEquals(401, assertThrows(Failure.class, sessions::require).status);
    }

    @Test void apiMatchesContract() throws Exception {
        Map<String, Object> spec = new Yaml().load(Files.readString(Path.of("../api/openapi.yaml")));
        Set<String> expected = new TreeSet<>();
        ((Map<?, ?>) spec.get("paths")).forEach((path, methods) ->
                ((Map<?, ?>) methods).forEach((verb, definition) -> {
                    Map<?, ?> op = (Map<?, ?>) definition;
                    expected.add(verb + " " + path + " " + op.get("operationId"));
                }));
        Set<String> actual = new TreeSet<>();
        routes.getHandlerMethods().forEach((info, handler) -> {
            if (handler.getBeanType().getPackageName().startsWith("app.storage.web")) {
                for (String pattern : info.getPatternValues())
                    for (var method : info.getMethodsCondition().getMethods())
                        actual.add(method.name().toLowerCase(Locale.ROOT) + " " + pattern + " " + handler.getMethod().getName());
            }
        });
        assertEquals(27, expected.size());
        assertEquals(expected, actual);
    }

    @Test void adaptersStayInternal() throws Exception {
        Path root = Path.of("src/main/java/app/storage");
        try (var files = Files.walk(root)) {
            for (var file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String module = root.relativize(file).getName(0).toString();
                if (Set.of("config", "jdbc").contains(module)) continue;
                String source = Files.readString(file);
                for (String forbidden : List.of("app.storage.jdbc", "org.springframework.jdbc", "java.sql."))
                    assertFalse(source.contains(forbidden), file.toString());
                if (module.equals("web")) {
                    for (String forbidden : List.of("app.storage.catalog", "app.storage.audit", "app.storage.volume"))
                        assertFalse(source.contains(forbidden), file.toString());
                }
            }
        }
    }
}
