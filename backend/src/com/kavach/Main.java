package com.kavach;

import java.nio.file.*;

public class Main {
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path web = Path.of("frontend", "web");

if (!Files.isDirectory(web)) {
    web = Path.of("..", "frontend", "web");
}
        if (!Files.isDirectory(web)) {
            System.err.println("Run this from the project folder (the 'web' folder was not found).");
            System.exit(1);
        }
        FxService fx = new FxService(true);
        FraudService service = new FraudService(new DataStore(Path.of("..","data", "db.json")), fx);
        int used = new ApiServer(service, fx, web).start(port);
        System.out.println("Kavach Fraud Guard running at http://localhost:" + used + "/  (Ctrl+C to stop)");
    }
}
