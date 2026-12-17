import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;

import java.io.PrintStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Scanner;

public final class Main {

    public static void main(String[] args) {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));

        Agent agent = new Agent(buildModel());
        System.out.println("Endpoint: " + baseUrl() + " | Model: " + modelName());
        System.out.println("Type a question (a line with a URL triggers fetchURL), /exit to quit.");

        Scanner in = new Scanner(System.in, StandardCharsets.UTF_8);
        while (in.hasNextLine()) {
            String line = in.nextLine().trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equals("/exit")) {
                break;
            }
            System.out.println("\n>> question: " + line);
            try {
                Agent.Result r = agent.ask(line);
                System.out.println("<< answer: " + r.answer());
                System.out.printf(Locale.ROOT, "time: %.2f s%n", r.millis() / 1000.0);
            } catch (RuntimeException e) {
                System.out.println("[error] " + e.getMessage());
            }
        }
    }

    private static String baseUrl() {
        return System.getenv().getOrDefault("VLLM_BASE_URL", "http://127.0.0.1:8000/v1");
    }

    private static String modelName() {
        return System.getenv().getOrDefault("VLLM_MODEL", "Qwen/Qwen2.5-0.5B-Instruct");
    }

    private static ChatModel buildModel() {
        return OpenAiChatModel.builder()
                .httpClientBuilder(new JdkHttpClientBuilder()
                        .httpClientBuilder(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)))
                .baseUrl(baseUrl())
                .apiKey("not-needed")
                .modelName(modelName())
                .temperature(0.0)
                .maxTokens(400)
                .maxRetries(0)               
                .timeout(Duration.ofMinutes(10)) 
                .build();
    }
}
