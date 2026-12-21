package app.storage.web.agent;

import app.storage.access.Failure;
import app.storage.operations.*;
import app.storage.web.Content;
import jakarta.servlet.http.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/agent")
record AgentApi(Storage storage, FilesApi files) {
    @GetMapping("/root")
    Object agentRoot() { return storage.agentRoot(); }

    @GetMapping("/nodes/{id}")
    Object agentStat(@PathVariable String id) { return storage.stat(Content.uuid(id)); }

    @GetMapping("/folders/{id}/children")
    Object agentList(@PathVariable String id, @RequestParam(required = false) String after,
                     @RequestParam(required = false) Integer limit) {
        return storage.list(Content.uuid(id), after, limit);
    }

    record Named(JsonNode name) {}

    @PostMapping(value = "/folders/{id}/children", consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    Object agentMkdir(@PathVariable String id, @RequestBody Named body) {
        if (body.name == null || !body.name.isString()) throw Failure.invalid();
        return storage.mkdir(Content.uuid(id), body.name.asString());
    }

    @PostMapping(value = "/folders/{id}/files", consumes = "application/octet-stream")
    @ResponseStatus(HttpStatus.CREATED)
    Object agentCreateFile(@PathVariable String id, @RequestParam String name, HttpServletRequest req)
            throws java.io.IOException {
        return Content.upload(files, id, name, false, req);
    }

    @PutMapping(value = "/files/{id}/content", consumes = "application/octet-stream")
    Object agentReplace(@PathVariable String id, HttpServletRequest req) throws java.io.IOException {
        return Content.upload(files, id, null, true, req);
    }

    @GetMapping("/files/{id}/content")
    void agentDownload(@PathVariable String id, HttpServletResponse response) {
        Content.download(files, id, response);
    }
}
