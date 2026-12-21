package app.storage;

import app.storage.config.Migration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(exclude = org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration.class)
public class Application {
    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("migrate")) {
            Migration.run();
            return;
        }
        if (args.length == 1 && (args[0].equals("verify") || args[0].equals("restore"))) {
            app.storage.config.OfflineMode.check(args[0].equals("restore"));
            return;
        }
        SpringApplication.run(Application.class, args);
    }
}
