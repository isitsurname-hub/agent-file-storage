package app.storage.web;

import app.storage.access.Failure;
import app.storage.operations.FilesApi;
import jakarta.servlet.http.*;
import java.util.*;
import java.io.IOException;

public final class Content {
    private Content() {}

    public static UUID uuid(String text) {
        if (text == null) throw Failure.invalid();
        try {
            UUID id = UUID.fromString(text);
            if (!id.toString().equalsIgnoreCase(text)) throw Failure.invalid();
            return id;
        } catch (IllegalArgumentException e) {
            throw Failure.invalid();
        }
    }

    public static Object upload(FilesApi files, String id, String name, boolean replace, HttpServletRequest req)
            throws IOException {
        var conditions = Collections.list(req.getHeaders("If-Match"));
        if (conditions.size() > 1 || req.getHeader("Content-Encoding") != null
                || req.getHeader("Content-Range") != null) throw Failure.invalid();
        return files.upload(uuid(id), name, replace, req.getHeader("If-Match"),
                req.getContentLengthLong(), req.getInputStream());
    }

    public static void download(FilesApi files, String id, HttpServletResponse response) {
        files.download(uuid(id), node -> {
            response.setContentType("application/octet-stream");
            response.setContentLengthLong(Long.parseLong(node.bytes()));
            response.setHeader("ETag", node.etag());
            response.setHeader("Content-Disposition", "attachment; filename=\"download.bin\"");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Cache-Control", "no-store");
            return response.getOutputStream();
        });
    }
}
