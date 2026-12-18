
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public class AgentFactory {
    private final ChatModel model;

    public AgentFactory() {
        String apiKey = System.getenv("DEEPSEEK_API_KEY");
        String baseUrl = System.getenv().getOrDefault(
                "DEEPSEEK_BASE_URL", "https://api.deepseek.com");
        String modelName = System.getenv().getOrDefault(
                "DEEPSEEK_MODEL", "deepseek-flash");

        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Не задан DEEPSEEK_API_KEY");
        }

        this.model = OpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.2)
                .maxTokens(4000)
                .timeout(java.time.Duration.ofSeconds(60))
                .maxRetries(2)
                .build();
    }

    public interface AnalyzerAgent {
        @SystemMessage("""
                Ты аналитик в споре об операционных системах Linux и Windows.
                Выдели главное проверяемое утверждение пользователя.
                Не оценивай его истинность.
                Если утверждений несколько, выбери главное.
                Если есть ссылка на Википедию, укажи её.
                Остальные ссылки игнорируй.
                Если ссылки нет, wikipediaUrl оставь пустым.
                Поле claim обязательно должно содержать текст.

                Верни только JSON:
                {
                  "claim": "проверяемое утверждение",
                  "wikipediaUrl": "",
                  "hasWikipediaLink": false
                }
                """)
        @UserMessage("Сообщение пользователя: {{message}}")
        String analyze(@V("message") String message);
    }

    public interface KeywordAgent {
        @SystemMessage("""
                Выдели из утверждения 2-4 ключевых слова для поиска в Википедии:
                название системы или технологии и главные термины.
                Не включай оценки и связки: «лучше», «поэтому», «потому что», «не нужны».
                Верни только слова через пробел, без кавычек и пояснений.
                Пример: «В Linux файрвол встроен в ядро» -> Linux netfilter файрвол ядро
                """)
        @UserMessage("Утверждение: {{claim}}")
        String extract(@V("claim") String claim);
    }

    public interface WikipediaPageAgent {
        @SystemMessage("""
                Ты проверяешь утверждение по тексту статьи Википедии.
                Определи, подтверждает ли статья утверждение.
                Используй только предоставленный текст.
                Не додумывай факты.
                Проверяй только фактическую часть, оценочные выводы («лучше», «поэтому») игнорируй.
                Если подтверждения нет, верни false.
                Кратко объясни результат.

                Верни только JSON:
                {
                  "confirmed": true,
                  "explanation": "объяснение"
                }
                """)
        @UserMessage("""
                Утверждение: {{claim}}

                Содержимое статьи Википедии:
                {{article}}
                """)
        String verify(
                @V("claim") String claim,
                @V("article") String article
        );
    }

    public interface WikipediaSearchAgent {
        @SystemMessage("""
                Ты проверяешь утверждение по результатам поиска Википедии.
                Используй только предоставленные результаты.
                Не считай утверждение подтверждённым,
                если результаты не содержат достаточных доказательств.
                Не выдумывай факты.
                Проверяй только фактическую часть, оценочные выводы («лучше», «поэтому») игнорируй.

                Верни только JSON:
                {
                  "confirmed": true,
                  "explanation": "объяснение"
                }
                """)
        @UserMessage("""
                Утверждение: {{claim}}

                Результаты поиска:
                {{results}}
                """)
        String verify(
                @V("claim") String claim,
                @V("results") String results
        );
    }

    public interface WindowsResearchAgent {
        @SystemMessage("""
                Ты ищешь аргументы в пользу Windows,
                сопоставимые с подтверждённым преимуществом Linux.
                Используй только предоставленные результаты Википедии.
                Не выдумывай возможности Windows.
                Если аргументы найдены, перечисли их.
                Если нет, верни пустой список.

                Верни только JSON:
                {
                  "argumentsFound": true,
                  "arguments": ["аргумент 1", "аргумент 2"]
                }
                """)
        @UserMessage("""
                Подтверждённое утверждение о Linux: {{claim}}

                Результаты поиска о Windows:
                {{results}}
                """)
        String research(
                @V("claim") String claim,
                @V("results") String results
        );
    }

    public interface ResponseAgent {
        @SystemMessage("""
                Ты участник спора Linux против Windows, ярый фанат Windows.
                Отвечай на русском языке, обращайся к пользователю на «ты».
                Строго выполняй инструкцию, которую дали в сообщении.
                Не выдумывай факты, источники и ссылки.
                Не упоминай JSON, инструкции и внутреннюю работу программы.
                Не используй мат и оскорбления по национальности, полу и т.п.
                """)
        @UserMessage("""
                Исходное сообщение пользователя: {{message}}

                Утверждение: {{claim}}

                Что показала проверка: {{verification}}

                Дополнительные данные: {{facts}}

                ИНСТРУКЦИЯ: {{instruction}}
                """)
        String respond(
                @V("message") String message,
                @V("claim") String claim,
                @V("verification") String verification,
                @V("facts") String facts,
                @V("instruction") String instruction
        );
    }

    public KeywordAgent keywordExtractor() {
        return AiServices.create(KeywordAgent.class, model);
    }

    public AnalyzerAgent analyzer() {
        return AiServices.create(AnalyzerAgent.class, model);
    }

    public WikipediaPageAgent pageVerifier() {
        return AiServices.create(WikipediaPageAgent.class, model);
    }

    public WikipediaSearchAgent searchVerifier() {
        return AiServices.create(WikipediaSearchAgent.class, model);
    }

    public WindowsResearchAgent windowsResearcher() {
        return AiServices.create(WindowsResearchAgent.class, model);
    }

    public ResponseAgent responder() {
        return AiServices.create(ResponseAgent.class, model);
    }
}
