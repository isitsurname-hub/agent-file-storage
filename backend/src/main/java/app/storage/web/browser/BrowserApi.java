package app.storage.web.browser;

import app.storage.access.Failure;
import app.storage.identity.Sessions;
import app.storage.operations.*;
import app.storage.web.Content;
import java.time.Instant;
import static app.storage.web.Content.uuid;
import app.storage.operations.Storage.User;
import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/browser")
class BrowserApi {
    private final Storage storage;
    private final Sessions sessions;

    private final AccessApi access;
    private final Moves moves;
    private final FilesApi files;

    BrowserApi(Storage storage, Sessions sessions, AccessApi access, Moves moves, FilesApi files) {
        this.access = access;
        this.moves = moves;
        this.files = files;
        this.storage = storage;
        this.sessions = sessions;
    }

    private static String text(JsonNode value) {
        if (value == null || !value.isString()) throw Failure.invalid();
        return value.asString();
    }

    record Credentials(JsonNode login, JsonNode password) {
        @Override public String toString() { return "Credentials"; }
    }
    record Named(JsonNode name) {}

    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken csrf) {
        return Map.of("token", csrf.getToken());
    }

    @PostMapping(value = "/users", consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    User register(@RequestBody Credentials body, HttpServletRequest request) {
        return storage.register(text(body.login), text(body.password), request.getRemoteAddr());
    }

    @PostMapping(value = "/session", consumes = "application/json")
    User login(@RequestBody Credentials body, HttpServletRequest request, HttpServletResponse response) {
        var owner = sessions.login(text(body.login), text(body.password), request, response);
        return new User(owner.user(), owner.login());
    }

    @GetMapping("/session")
    User current() {
        var owner = sessions.require();
        return new User(owner.user(), owner.login());
    }

    @DeleteMapping("/session")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response) {
        sessions.require();
        sessions.clear(request, response);
    }

    @GetMapping("/workspace")
    Object workspace() { return storage.workspace(); }

    @GetMapping("/nodes/{id}")
    Object stat(@PathVariable String id) { return storage.stat(uuid(id)); }

    @PatchMapping(value = "/nodes/{id}", consumes = "application/json")
    Object rename(@PathVariable String id, @RequestBody Named body) {
        return storage.rename(uuid(id), text(body.name));
    }

    @GetMapping("/folders/{id}/children")
    Object list(@PathVariable String id, @RequestParam(required = false) String after,
                @RequestParam(required = false) Integer limit) {
        return storage.list(uuid(id), after, limit);
    }

    @PostMapping(value = "/folders/{id}/children", consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    Object mkdir(@PathVariable String id, @RequestBody Named body) {
        return storage.mkdir(uuid(id), text(body.name));
    }

    @PostMapping(value = "/folders/{id}/files", consumes = "application/octet-stream")
    @ResponseStatus(HttpStatus.CREATED)
    Object createFile(@PathVariable String id, @RequestParam String name, HttpServletRequest req)
            throws java.io.IOException {
        return Content.upload(files, id, name, false, req);
    }

    @PutMapping(value = "/files/{id}/content", consumes = "application/octet-stream")
    Object replace(@PathVariable String id, HttpServletRequest req) throws java.io.IOException {
        return Content.upload(files, id, null, true, req);
    }

    @GetMapping("/files/{id}/content")
    void download(@PathVariable String id, HttpServletResponse response) {
        Content.download(files, id, response);
    }

    @DeleteMapping("/nodes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteNode(@PathVariable String id) { files.delete(uuid(id)); }

    record Grant(String rootId, String label, String mode, Integer ttlSeconds) {}
    record Destination(String parentId) {}
    record Confirmation(String previewId) {}

    @PostMapping(value = "/tokens", consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    Object issue(@RequestBody Grant grant, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return access.issue(uuid(grant.rootId), grant.label, grant.mode, grant.ttlSeconds);
    }

    @DeleteMapping("/tokens/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@PathVariable String id) { access.revoke(uuid(id)); }

    @GetMapping("/tokens")
    Object tokens(@RequestParam(required = false) Instant beforeTime,
                  @RequestParam(required = false) String beforeId,
                  @RequestParam(required = false) Integer limit) {
        return access.tokens(beforeTime, beforeId == null ? null : uuid(beforeId), limit);
    }

    @GetMapping("/history")
    Object history(@RequestParam(required = false) Instant beforeTime,
                   @RequestParam(required = false) Long beforeId,
                   @RequestParam(required = false) Integer limit) {
        return access.history(beforeTime, beforeId, limit);
    }

    private Moves.Book book(HttpSession session) {
        synchronized (session) {
            if (session.getAttribute("moves") == null) session.setAttribute("moves", new Moves.Book());
            return (Moves.Book) session.getAttribute("moves");
        }
    }

    @PostMapping(value = "/nodes/{id}/move-preview", consumes = "application/json")
    Object preview(@PathVariable String id, @RequestBody Destination dest, HttpSession session) {
        return moves.preview(uuid(id), uuid(dest.parentId), book(session));
    }

    @PostMapping(value = "/nodes/{id}/move", consumes = "application/json")
    Object move(@PathVariable String id, @RequestBody Confirmation confirmation, HttpSession session) {
        return moves.move(uuid(id), uuid(confirmation.previewId), book(session));
    }
}
