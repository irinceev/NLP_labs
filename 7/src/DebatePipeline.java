import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

public class DebatePipeline {

    // Лимиты, чтобы не раздувать контекст и не гонять лишнее
    private static final int MAX_ARTICLE_CHARS = 12000;
    private static final int MAX_LINKS = 3;
    private static final int MAX_INTRO_CHARS = 2500;
    private static final int INTRO_ARTICLES = 2;

    // Инструкции для четырёх исходов (выбор исхода делает Java, а не модель)
    private static final String HATE_NO_LINK = """
            Пользователь расхваливает Linux голословно, и подтверждений в Википедии нет.
            Наведи хейт: обвини его в том, что он просто никогда не пользовался Microsoft Windows,
            где давно уже всё нормально. Будь язвительным и напористым, 3-5 предложений.""";

    private static final String HATE_BAD_LINK = """
            Пользователь привёл ссылку на Википедию, но она не подтверждает его слова о Linux.
            Обвини его в неумении читать собственные пруфлинки. Будь язвительным, 3-5 предложений.
            Используй пояснение проверки, чтобы показать, что именно не сходится.""";

    private static final String THROW_LINKS = """
            Слова пользователя о Linux подтвердились, но в Windows всё не хуже.
            Кратко упомяни найденные аргументы в пользу Windows и посоветуй пользователю
            прочитать приложенные ссылки и приходить позже, когда он наконец научится
            нормально читать Википедию. Ссылки сам не пиши, они будут добавлены автоматически.
            Тон надменный, 3-5 предложений.""";

    private static final String DIFFERENT_TASKS = """
            Слова пользователя о Linux подтвердились, а материалов про Windows найти не удалось.
            Дай пространное рассуждение (6-10 предложений): Microsoft Windows и Linux разработаны
            под разные задачи, и наличие тех или иных возможностей не означает превосходства
            одной системы над другой. Приведи пару примеров разных задач и сред применения.
            Не признавай поражения Windows и не хвали Linux, держи нейтрально-снисходительный тон.""";

    private final AgentFactory agents;
    private final WikipediaClient wikipedia;
    private final ObjectMapper mapper;

    public DebatePipeline() {
        this.agents = new AgentFactory();
        this.wikipedia = new WikipediaClient();
        this.mapper = new ObjectMapper();
    }

    // Основной метод обработки сообщения
    public String process(String message) throws Exception {

        // Шаг 1. Анализ сообщения
        System.out.println("[1/5] Анализ сообщения...");

        UserClaim claim = analyze(message);

        // Шаг 2. Проверка утверждения
        VerificationResult verification;
        String query = null;

        if (claim.hasWikipediaLink()) {
            System.out.println("[2/5] Чтение страницы Википедии...");

            String article = "";
            try {
                article = wikipedia.readPage(claim.wikipediaUrl());
            } catch (Exception e) {
                System.out.println("[DEBUG] Страница не прочитана: " + e.getMessage());
            }

            if (article.isBlank()) {
                // Страницы нет или она пустая: ссылка ничего не подтверждает
                verification = new VerificationResult(
                        false, "Страница по ссылке не найдена или пуста.", List.of());
            } else {
                if (article.length() > MAX_ARTICLE_CHARS) {
                    article = article.substring(0, MAX_ARTICLE_CHARS);
                }

                String result = agents.pageVerifier()
                        .verify(claim.claim(), article);

                verification = parseVerification(result);
            }

        } else {
            System.out.println("[2/5] Поиск подтверждений в Википедии...");

            query = keywords(claim.claim());

            List<WikiHit> hits = wikipedia.search(query);
            printHits(hits);

            if (hits.isEmpty()) {
                verification = new VerificationResult(
                        false, "В Википедии по этому утверждению ничего не найдено.", List.of());
            } else {
                String result = agents.searchVerifier()
                        .verify(claim.claim(), formatWithIntros(hits));

                verification = parseVerification(result);
            }
        }

        // Шаг 3. Проверка результата
        System.out.println("[3/5] Результат проверки: " +
                (verification.confirmed() ? "подтверждено" : "не подтверждено"));

        // Исходы 1 и 2: утверждение не подтвердилось
        if (!verification.confirmed()) {
            System.out.println("[5/5] Формирование ответа...");

            String instruction = claim.hasWikipediaLink()
                    ? HATE_BAD_LINK
                    : HATE_NO_LINK;

            return agents.responder().respond(
                    message,
                    claim.claim(),
                    verification.explanation(),
                    "нет",
                    instruction
            );
        }

        // Шаг 4. Поиск материалов о Windows
        System.out.println("[4/5] Поиск материалов о Windows...");

        if (query == null) {
            query = keywords(claim.claim());
        }

        List<WikiHit> windowsHits = wikipedia.search(
                "Microsoft Windows " + query
        );
        printHits(windowsHits);

        ResearchResult research = new ResearchResult(false, List.of(), List.of());

        if (!windowsHits.isEmpty()) {
            String researchJson = agents.windowsResearcher().research(
                    claim.claim(),
                    format(windowsHits)
            );

            research = parseResearch(researchJson);
        }

        boolean found = research.argumentsFound() && !research.arguments().isEmpty();

        // Шаг 5. Формирование ответа
        System.out.println("[5/5] Формирование ответа...");

        // Исход 3: материалы нашлись, бросаем ссылками
        if (found) {
            String response = agents.responder().respond(
                    message,
                    claim.claim(),
                    verification.explanation(),
                    String.join("\n", research.arguments()),
                    THROW_LINKS
            );

            // Ссылки добавляем сами, чтобы модель их не выдумала и не потеряла
            StringBuilder links = new StringBuilder("\n\nЧитай и приходи позже:");
            for (int i = 0; i < Math.min(MAX_LINKS, windowsHits.size()); i++) {
                links.append("\n- ").append(windowsHits.get(i).url());
            }

            return response + links;
        }

        // Исход 4: материалов нет, рассуждаем про разные задачи
        return agents.responder().respond(
                message,
                claim.claim(),
                verification.explanation(),
                "нет",
                DIFFERENT_TASKS
        );
    }

    // Анализ исходного сообщения
    private UserClaim analyze(String message) {
        String url = "";
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("https?://[^\\s]+")
                .matcher(message);

        String claim = message;

        if (matcher.find()) {
            url = matcher.group().replaceAll("[.,!?;]+$", "");
            claim = claim.replace(matcher.group(), "").trim();
        }

        boolean hasLink = wikipedia.isWikipediaUrl(url);

        if (claim.isBlank()) {
            throw new RuntimeException("В сообщении отсутствует утверждение");
        }

        return new UserClaim(message, claim, url, hasLink);
    }

    // Ключевые слова для поиска (при сбое модели ищем по всему утверждению)
    private String keywords(String claim) {
        try {
            String kw = agents.keywordExtractor().extract(claim)
                    .replaceAll("[\"«»]", "")
                    .replaceAll("\\s+", " ")
                    .trim();

            if (!kw.isBlank() && kw.length() <= 100) {
                System.out.println("Ключевые слова для поиска: " + kw);
                return kw;
            }
        } catch (Exception e) {
            System.out.println("[DEBUG] Ключевые слова не получены: " + e.getMessage());
        }

        return claim;
    }

    // Что нашла Википедия (для отладки)
    private void printHits(List<WikiHit> hits) {
        List<String> titles = new ArrayList<>();
        for (WikiHit hit : hits) {
            titles.add(hit.title());
        }
        System.out.println("Найдено: " + (titles.isEmpty() ? "ничего" : String.join(", ", titles)));
    }

    // Для проверки: вводные части верхних статей вместо коротких сниппетов
    private String formatWithIntros(List<WikiHit> hits) {
        List<String> parts = new ArrayList<>();

        for (int i = 0; i < hits.size(); i++) {
            WikiHit hit = hits.get(i);

            if (i >= INTRO_ARTICLES) {
                parts.add("Название: " + hit.title() + "\nФрагмент: " + hit.snippet());
                continue;
            }

            String text = hit.snippet();

            try {
                String intro = wikipedia.readIntro(hit.title());

                if (!intro.isBlank()) {
                    text = intro.length() > MAX_INTRO_CHARS
                            ? intro.substring(0, MAX_INTRO_CHARS)
                            : intro;
                }
            } catch (Exception e) {
                System.out.println("[DEBUG] Введение не получено: " + e.getMessage());
            }

            parts.add("Статья: " + hit.title() + "\n" + text);
        }

        return String.join("\n\n", parts);
    }

    // Оформление результатов поиска для модели
    private String format(List<WikiHit> hits) {
        List<String> lines = new ArrayList<>();

        for (WikiHit hit : hits) {
            lines.add("Название: " + hit.title() + "\nФрагмент: " + hit.snippet());
        }

        return String.join("\n\n", lines);
    }

    // Разбор результата проверки
    private VerificationResult parseVerification(String json)
            throws Exception {

        JsonNode node = mapper.readTree(cleanJson(json));

        // Нет поля confirmed: это сбой модели, а не повод обвинять пользователя
        if (!node.has("confirmed")) {
            throw new RuntimeException("Модель вернула некорректный ответ, попробуй ещё раз");
        }

        return new VerificationResult(
                node.path("confirmed").asBoolean(),
                node.path("explanation").asText(),
                List.of()
        );
    }

    // Разбор результатов исследования Windows
    private ResearchResult parseResearch(String json)
            throws Exception {

        JsonNode node = mapper.readTree(cleanJson(json));

        List<String> arguments = mapper.convertValue(
                node.path("arguments"),
                mapper.getTypeFactory().constructCollectionType(
                        List.class, String.class
                )
        );

        if (arguments == null) {
            arguments = List.of();
        }

        return new ResearchResult(
                node.path("argumentsFound").asBoolean(),
                arguments,
                List.of()
        );
    }

    // Вырезаем JSON из ответа модели (убирает ``` и лишний текст вокруг)
    private String cleanJson(String response) {
        int start = response.indexOf('{');
        int end = response.lastIndexOf('}');

        if (start < 0 || end < start) {
            throw new RuntimeException("Модель вернула ответ без JSON");
        }

        return response.substring(start, end + 1);
    }
}
