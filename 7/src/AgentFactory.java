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
                "DEEPSEEK_MODEL", "deepseek-v4-flash");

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

    public interface ClaimAgent {
        @SystemMessage("""
                Определи, есть ли в сообщении утверждение, похвала или факт о Linux.
                Вопросы, приветствия и болтовня утверждениями не являются.

                Верни только JSON:
                {"hasClaim": true}
                """)
        @UserMessage("Сообщение: {{message}}")
        String detect(@V("message") String message);
    }

    public interface KeywordAgent {
        @SystemMessage("""
                Выдели из утверждения ровно 2-3 ключевых слова для поиска в Википедии:
                название технологии, программы или системы и главный термин.
                Бери только то, что относится к Linux и проверяемому факту.
                Не включай слова Windows и Виндовс, сравнения и оценки:
                «лучше», «хуже», «поэтому», «потому что», «не нужны», «обломись».
                Верни только слова через пробел, без кавычек и пояснений.
                Пример: «В Linux файрвол встроен в ядро» -> Linux netfilter ядро
                Пример: «На Orange Pi работает Debian, а Windows нет» -> Orange Pi Debian
                """)
        @UserMessage("Утверждение: {{claim}}")
        String extract(@V("claim") String claim);

        @SystemMessage("""
                Из сообщения выдели, что именно в нём сказано про Windows,
                и верни 2-3 слова для поиска в Википедии.
                Пример: «Windows не может нормально на ARM» -> Windows ARM
                Если про Windows ничего не сказано, верни слово НЕТ.
                Верни только слова через пробел, без кавычек и пояснений.
                """)
        @UserMessage("Сообщение: {{claim}}")
        String extractWindowsTopic(@V("claim") String claim);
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
                Аргумент должен относиться именно к Windows.
                Если аргументы найдены, перечисли их и укажи названия статей,
                из которых они взяты, ровно так, как они даны в результатах.
                Если нет, верни пустые списки.

                Верни только JSON:
                {
                  "argumentsFound": true,
                  "arguments": ["аргумент 1", "аргумент 2"],
                  "sources": ["Название статьи 1", "Название статьи 2"]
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

    public ClaimAgent claimDetector() {
        return AiServices.create(ClaimAgent.class, model);
    }

    public KeywordAgent keywordExtractor() {
        return AiServices.create(KeywordAgent.class, model);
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
