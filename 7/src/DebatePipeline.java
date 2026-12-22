import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DebatePipeline {

    // Лимиты, чтобы не раздувать контекст и не гонять лишнее
    private static final int MAX_ARTICLE_CHARS = 12000;
    private static final int MAX_LINKS = 3;
    private static final int MAX_INTRO_CHARS = 2500;
    private static final int INTRO_ARTICLES = 2;
    private static final int MAX_SEARCH_WORDS = 4;
    private static final int MODEL_ATTEMPTS = 2;

    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s]+");
    private static final Pattern WINDOWS_WORDS =
            Pattern.compile("(?iU)\\b(windows|виндовс|винда)\\b");
    private static final Pattern LINUX_WORDS =
            Pattern.compile("(?iU)\\b(linux|линукс)\\b");

    // Инструкции для исходов (выбор исхода делает Java, а не модель)
    private static final String ASK_CLAIM = """
            Пользователь не высказал утверждения о Linux (это вопрос, приветствие или болтовня).
            Не обвиняй его. Коротко (1-2 предложения), в своём образе, попроси сказать,
            что именно хорошего он находит в Linux, чтобы ты это проверил.
            Не упоминай поиск и проверку.""";

    private static final String HATE_NO_LINK = """
            Сначала оцени исходное сообщение пользователя.
            Если это вопрос, приветствие или болтовня и утверждения о Linux в нём нет,
            НЕ обвиняй пользователя: коротко (1-2 предложения), в своём образе,
            попроси сказать, что именно хорошего он находит в Linux, чтобы ты это проверил.
            Иначе пользователь расхваливает Linux голословно, и подтверждений в Википедии нет:
            наведи хейт, обвини его в том, что он просто никогда не пользовался Microsoft Windows,
            где давно уже всё нормально. Будь язвительным и напористым, 3-5 предложений.
            Не называй технологий, названий и фактов, которых нет в данных проверки.
            Критикуй только отсутствие подтверждения.
            Не упоминай поиск и проверку как процесс.""";

    private static final String HATE_BAD_LINK = """
            Пользователь привёл ссылку на Википедию, но она не подтверждает его слова о Linux.
            Обвини его в неумении читать собственные пруфлинки. Будь язвительным, 3-5 предложений.
            Используй пояснение проверки, чтобы показать, что именно не сходится.
            Не называй технологий, названий и фактов, которых нет в данных проверки.""";

    private static final String HATE_WINDOWS_CLAIM = """
            Слова пользователя о Linux не подтвердились. Кроме того, он заявил что-то про Windows.
            Обвини его, что он просто никогда не пользовался Microsoft Windows, и опровергни
            его слова про Windows, опираясь ТОЛЬКО на материалы Википедии из дополнительных данных.
            Если эти материалы его слов не опровергают, не придумывай опровержений:
            скажи лишь, что подтверждений у него нет.
            Будь язвительным, 4-6 предложений. Ссылки сам не пиши, они будут добавлены автоматически.""";

    private static final String THROW_LINKS = """
            Слова пользователя о Linux подтвердились, но в Windows всё не хуже.
            Кратко упомяни найденные аргументы в пользу Windows и посоветуй пользователю
            прочитать приложенные ссылки и приходить позже, когда он наконец научится
            нормально читать Википедию. Используй только аргументы из дополнительных данных,
            свои не добавляй. Ссылки сам не пиши, они будут добавлены автоматически.
            Тон надменный, 3-5 предложений.""";

    private static final String DIFFERENT_TASKS = """
            Слова пользователя о Linux подтвердились, а материалов про Windows найти не удалось.
            Дай пространное рассуждение (6-10 предложений): Microsoft Windows и Linux разработаны
            под разные задачи, и наличие тех или иных возможностей не означает превосходства
            одной системы над другой. Приведи пару общеизвестных примеров разных задач
            и сред применения. Не придумывай конкретных функций, версий и цифр.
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

        // Шаг 1. Разбор сообщения (Java)
        UserClaim claim = analyze(message);

        // Шаг 2. Проверка утверждения (Википедия используется всегда;
        // если утверждения о Linux нет, HATE_NO_LINK просит пользователя высказаться)
        System.out.println("Поиск подтверждений в Википедии...");

        VerificationResult verification;
        String query = null;

        if (claim.hasWikipediaLink()) {
            String article = "";
            try {
                article = wikipedia.readPage(claim.wikipediaUrl());
            } catch (IllegalArgumentException e) {
                // Некорректная ссылка: она ничего не подтверждает.
                // Сетевые сбои сюда не попадают и завершают запрос ошибкой,
                // чтобы не обвинять пользователя из-за недоступной Википедии.
            }

            if (article.isBlank()) {
                verification = new VerificationResult(
                        false, "Страница по ссылке не найдена или пуста.", List.of());
            } else {
                if (article.length() > MAX_ARTICLE_CHARS) {
                    article = article.substring(0, MAX_ARTICLE_CHARS);
                }

                final String text = article;
                verification = verify(() ->
                        agents.pageVerifier().verify(claim.claim(), text));
            }

        } else {
            query = keywords(claim.claim());

            String searchWords = strip(WINDOWS_WORDS, query);
            if (searchWords.isBlank()) {
                searchWords = query;
            }

            List<WikiHit> hits = searchShrinking("", searchWords);

            if (hits.isEmpty()) {
                verification = new VerificationResult(
                        false, "В Википедии по этому утверждению ничего не найдено.", List.of());
            } else {
                final String found = formatWithIntros(hits);
                verification = verify(() ->
                        agents.searchVerifier().verify(claim.claim(), found));
            }
        }

        // Шаг 3. Результат проверки
        System.out.println("Результат проверки: " +
                (verification.confirmed() ? "подтверждено" : "не подтверждено"));

        // Исходы 1 и 2: утверждение не подтвердилось
        if (!verification.confirmed()) {
            // Если пользователь ещё и наговорил про Windows, проверяем и это
            if (!claim.hasWikipediaLink()) {
                String rebuttal = rebutWindows(message, claim, verification);
                if (rebuttal != null) {
                    return rebuttal;
                }
            }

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

        // Шаг 4. Поиск материалов о Windows (слово Linux из запроса убираем)
        if (query == null) {
            query = keywords(claim.claim());
        }

        String windowsWords = strip(LINUX_WORDS, query);

        List<WikiHit> windowsHits = onlyWindows(
                searchShrinking("Microsoft Windows ", windowsWords));

        ResearchResult research = new ResearchResult(false, List.of(), List.of());

        if (!windowsHits.isEmpty()) {
            try {
                String researchJson = agents.windowsResearcher().research(
                        claim.claim(),
                        format(windowsHits)
                );
                research = parseResearch(researchJson);
            } catch (Exception e) {
                // Некорректный ответ модели: считаем, что материалов нет
            }
        }

        boolean found = research.argumentsFound() && !research.arguments().isEmpty();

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
            for (WikiHit hit : pickLinks(research, windowsHits)) {
                links.append("\n- ").append(hit.url());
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

    // Проверка слов пользователя про Windows: ищем материалы в Википедии и опровергаем по ним.
    // Возвращает null, если про Windows ничего не сказано или материалов нет.
    private String rebutWindows(String message, UserClaim claim, VerificationResult verification) {
        if (!WINDOWS_WORDS.matcher(claim.claim()).find()) {
            return null;
        }

        try {
            String topic = agents.keywordExtractor().extractWindowsTopic(claim.claim())
                    .replaceAll("[\"«»]", "")
                    .replaceAll("\\s+", " ")
                    .trim();

            if (topic.isBlank() || topic.equalsIgnoreCase("НЕТ") || topic.length() > 100) {
                return null;
            }

            List<WikiHit> hits = onlyWindows(searchShrinking("", topic));
            if (hits.isEmpty()) {
                return null;
            }

            String response = agents.responder().respond(
                    message,
                    claim.claim(),
                    verification.explanation(),
                    formatWithIntros(hits),
                    HATE_WINDOWS_CLAIM
            );

            StringBuilder links = new StringBuilder("\n\nЧитай про Windows:");
            for (WikiHit hit : hits.subList(0, Math.min(MAX_LINKS, hits.size()))) {
                links.append("\n- ").append(hit.url());
            }

            return response + links;

        } catch (Exception e) {
            // Не получилось: остаётся обычный хейт без проверки части про Windows
            return null;
        }
    }

    // Разбор исходного сообщения: утверждение и первая ссылка на Википедию
    private UserClaim analyze(String message) {
        String wikiUrl = "";

        Matcher matcher = URL_PATTERN.matcher(message);
        while (matcher.find()) {
            String url = matcher.group().replaceAll("[.,!?;]+$", "");

            if (wikiUrl.isEmpty() && wikipedia.isWikipediaUrl(url)) {
                wikiUrl = url;
            }
        }

        // Все ссылки убираем из текста утверждения
        String claim = URL_PATTERN.matcher(message).replaceAll(" ")
                .replaceAll("\\s+", " ")
                .trim();

        if (claim.isBlank()) {
            throw new RuntimeException(
                    "В сообщении только ссылка. Напиши, что именно ты хвалишь в Linux");
        }

        return new UserClaim(message, claim, wikiUrl, !wikiUrl.isEmpty());
    }

    // Есть ли в сообщении утверждение о Linux (при сбое модели считаем, что есть)
    private boolean hasClaim(String text) {
        try {
            String json = agents.claimDetector().detect(text);
            return mapper.readTree(cleanJson(json)).path("hasClaim").asBoolean(true);
        } catch (Exception e) {
            return true;
        }
    }

    // Ключевые слова для поиска (при сбое модели ищем по всему утверждению)
    private String keywords(String claim) {
        try {
            String kw = agents.keywordExtractor().extract(claim)
                    .replaceAll("[\"«»]", "")
                    .replaceAll("\\s+", " ")
                    .trim();

            if (!kw.isBlank() && kw.length() <= 100) {
                return kw;
            }
        } catch (Exception e) {
            // ищем по всему утверждению
        }

        return claim;
    }

    // Поиск, который при пустой выдаче сокращает запрос: 4, 3, 2, 1 слово
    private List<WikiHit> searchShrinking(String prefix, String words) throws Exception {
        String[] w = words.isBlank() ? new String[0] : words.trim().split("\\s+");

        for (int n = Math.min(w.length, MAX_SEARCH_WORDS); n >= 1; n--) {
            String q = (prefix + String.join(" ", Arrays.copyOf(w, n))).trim();
            List<WikiHit> hits = wikipedia.search(q);

            if (!hits.isEmpty()) {
                return hits;
            }
        }

        if (w.length == 0 && !prefix.isBlank()) {
            return wikipedia.search(prefix.trim());
        }

        return List.of();
    }

    private String strip(Pattern pattern, String text) {
        return pattern.matcher(text).replaceAll(" ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    // Оставляем только статьи, связанные с Windows (и не про Linux по названию)
    private List<WikiHit> onlyWindows(List<WikiHit> hits) {
        List<WikiHit> result = new ArrayList<>();

        for (WikiHit hit : hits) {
            String title = hit.title().toLowerCase();
            String text = (hit.title() + " " + hit.snippet()).toLowerCase();

            if (title.contains("linux")) {
                continue;
            }

            if (text.contains("windows")) {
                result.add(hit);
            }
        }

        return result;
    }

    // Ссылки: только статьи, из которых модель взяла аргументы
    private List<WikiHit> pickLinks(ResearchResult research, List<WikiHit> hits) {
        List<WikiHit> picked = new ArrayList<>();

        for (WikiHit hit : hits) {
            for (String source : research.sources()) {
                if (source.equalsIgnoreCase(hit.title())) {
                    picked.add(hit);
                    break;
                }
            }
            if (picked.size() >= MAX_LINKS) {
                return picked;
            }
        }

        if (!picked.isEmpty()) {
            return picked;
        }

        return hits.subList(0, Math.min(MAX_LINKS, hits.size()));
    }

    // Для проверки: вводные части верхних статей вместо коротких сниппетов
    private String formatWithIntros(List<WikiHit> hits) throws Exception {
        List<String> parts = new ArrayList<>();

        for (int i = 0; i < hits.size(); i++) {
            WikiHit hit = hits.get(i);

            if (i >= INTRO_ARTICLES) {
                parts.add("Название: " + hit.title() + "\nФрагмент: " + hit.snippet());
                continue;
            }

            // Сетевой сбой после повторов не глотаем: иначе проверка пойдёт по сниппету
            // и пользователя обвинят зря
            String text = hit.snippet();
            String intro = wikipedia.readIntro(hit.title());

            if (!intro.isBlank()) {
                text = intro.length() > MAX_INTRO_CHARS
                        ? intro.substring(0, MAX_INTRO_CHARS)
                        : intro;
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

    // Вызов проверяющего агента с повтором при некорректном JSON
    private VerificationResult verify(Supplier<String> call) throws Exception {
        Exception last = null;

        for (int i = 0; i < MODEL_ATTEMPTS; i++) {
            try {
                return parseVerification(call.get());
            } catch (Exception e) {
                last = e;
            }
        }

        throw last;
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

        List<String> arguments = new ArrayList<>();
        for (JsonNode item : node.path("arguments")) {
            arguments.add(item.asText());
        }

        List<String> sources = new ArrayList<>();
        for (JsonNode item : node.path("sources")) {
            sources.add(item.asText());
        }

        return new ResearchResult(
                node.path("argumentsFound").asBoolean(),
                arguments,
                sources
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
