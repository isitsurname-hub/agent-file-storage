package app.storage.access;

public class Failure extends RuntimeException {
    public final int status;
    public final String code;

    public Failure(int status, String code) {
        super(code);
        this.status = status;
        this.code = code;
    }

    public static Failure invalid() { return new Failure(400, "INVALID_INPUT"); }
    public static Failure unauthorized() { return new Failure(401, "UNAUTHORIZED"); }
    public static Failure forbidden() { return new Failure(403, "FORBIDDEN"); }
    public static Failure hidden() { return new Failure(404, "NOT_FOUND"); }
    public static Failure unavailable() { return new Failure(503, "UNAVAILABLE"); }
}
