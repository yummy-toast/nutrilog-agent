package com.nutrilog;
import com.nutrilog.mcp.FoodMcpServer;
import java.io.IOException;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
@SpringBootApplication
public class NutriLogApplication {
    public static void main(String[] args) throws IOException {
        if (args.length == 1 && "--food-mcp-stdio".equals(args[0])) {
            FoodMcpServer.run();
            return;
        }
        SpringApplication.run(NutriLogApplication.class, args);
    }
}
