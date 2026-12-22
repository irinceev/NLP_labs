import java.util.List;

// Утверждение, извлечённое из сообщения пользователя
record UserClaim(
        String originalMessage,
        String claim,
        String wikipediaUrl,
        boolean hasWikipediaLink
) {}

// Результат проверки утверждения
record VerificationResult(
        boolean confirmed,
        String explanation,
        List<String> sources
) {}

// Результат поиска аргументов в пользу Windows
record ResearchResult(
        boolean argumentsFound,
        List<String> arguments,
        List<String> sources
) {}

// Итоговый результат обработки сообщения
record DebateResult(
        String response,
        boolean confirmed,
        boolean windowsArgumentsFound
) {}

// Результат поиска в Википедии
record WikiHit(
        String title,
        String url,
        String snippet
) {}
