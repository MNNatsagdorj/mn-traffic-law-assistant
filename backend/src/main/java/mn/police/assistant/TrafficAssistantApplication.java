package mn.police.assistant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling   // QaLogPurge
public class TrafficAssistantApplication {

    public static void main(String[] args) {
        SpringApplication.run(TrafficAssistantApplication.class, args);
    }
}
