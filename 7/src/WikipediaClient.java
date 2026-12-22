import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

public class WikipediaClient {

    private static final String API_URL =
            "https://ru.wikipedia.org/w/api.php";

    private static final int HTTP_ATTEMPTS = 3;

    private final HttpClient httpClient;
    private final ObjectMapper mapper;

    public WikipediaClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        this.mapper = new ObjectMapper();
    }

    // Проверка принадлежности ссылки Википедии
    public boolean isWikipediaUrl(String url) {
        try {
            String host = URI.create(url).getHost();

            return host != null &&
                    (host.equalsIgnoreCase("wikipedia.org") ||
                     host.toLowerCase().endsWith(".wikipedia.org"));
        } catch (Exception e) {
            return false;
        }
    }

    // Получение содержимого конкретной страницы
    public String readPage(String url) throws Exception {
        if (!isWikipediaUrl(url)) {
            throw new IllegalArgumentException(
                    "Ссылка не принадлежит Википедии");
        }

        URI uri = URI.create(url);
        String host = uri.getHost().toLowerCase();

        int dot = host.indexOf(".wikipedia.org");
        String language = dot > 0 ? host.substring(0, dot) : "ru";

        String path = uri.getPath() == null ? "" : uri.getPath();
        String title;

        if (path.startsWith("/wiki/")) {
            title = path.substring("/wiki/".length());
        } else {
            title = queryParam(uri.getRawQuery(), "title");
        }

        title = title.replace('_', ' ').trim();

        if (title.isBlank()) {
            throw new IllegalArgumentException("Некорректная ссылка");
        }

        String apiUrl = "https://" + language +
                ".wikipedia.org/w/api.php?action=query" +
                "&prop=extracts&explaintext=1&format=json&redirects=1" +
                "&titles=" + encode(title);

        log("чтение страницы «" + title + "» (" + language + ")");

        JsonNode root = getJson(apiUrl);
        JsonNode pages = root.path("query").path("pages");

        String extract = "";
        for (JsonNode page : pages) {
            extract = page.path("extract").asText();
            break;
        }

        log("получено " + extract.length() + " символов");
        return extract;
    }

    // Поиск статей по утверждению (с готовыми ссылками)
    public List<WikiHit> search(String query) throws Exception {
        String apiUrl = API_URL +
                "?action=query&list=search&srsearch=" +
                encode(query) +
                "&srlimit=5&format=json";

        log("поиск «" + query + "»");

        JsonNode root = getJson(apiUrl);
        JsonNode results = root.path("query").path("search");

        List<WikiHit> hits = new ArrayList<>();

        for (JsonNode result : results) {
            String title = result.path("title").asText();
            String snippet = result.path("snippet").asText()
                    .replaceAll("<[^>]+>", "");
            String url = "https://ru.wikipedia.org/wiki/" +
                    title.replace(' ', '_');

            hits.add(new WikiHit(title, url, snippet));
        }

        if (hits.isEmpty()) {
            log("найдено: ничего");
        } else {
            List<String> titles = new ArrayList<>();
            for (WikiHit hit : hits) {
                titles.add(hit.title());
            }
            log("найдено: " + String.join(", ", titles));
        }

        return hits;
    }

    // Вводная часть статьи по заголовку (для проверки утверждений)
    public String readIntro(String title) throws Exception {
        String apiUrl = API_URL +
                "?action=query&prop=extracts&exintro=1&explaintext=1" +
                "&format=json&redirects=1&titles=" + encode(title);

        log("чтение введения «" + title + "»");

        JsonNode pages = getJson(apiUrl).path("query").path("pages");

        String extract = "";
        for (JsonNode page : pages) {
            extract = page.path("extract").asText();
            break;
        }

        log("получено " + extract.length() + " символов");
        return extract;
    }

    // Получение JSON через HTTP (до 3 попыток при сетевых сбоях)
    private JsonNode getJson(String url) throws Exception {
        Exception last = null;

        for (int attempt = 1; attempt <= HTTP_ATTEMPTS; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(20))
                        .header("User-Agent", "LinuxWindowsDebateBot/1.0")
                        .GET()
                        .build();

                HttpResponse<String> response = httpClient.send(
                        request,
                        HttpResponse.BodyHandlers.ofString()
                );

                if (response.statusCode() != 200) {
                    throw new RuntimeException(
                            "Ошибка Wikipedia API: HTTP " + response.statusCode());
                }

                return mapper.readTree(response.body());

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            } catch (Exception e) {
                last = e;
                log("ошибка запроса (попытка " + attempt + "/" + HTTP_ATTEMPTS + "): "
                        + e.getMessage());

                if (attempt < HTTP_ATTEMPTS) {
                    Thread.sleep(500L * attempt);
                }
            }
        }

        throw last;
    }

    // Лог обращений к Википедии
    private void log(String text) {
        System.out.println("  [Википедия] " + text);
    }

    // Значение параметра из строки запроса (для ссылок вида /w/index.php?title=...)
    private String queryParam(String rawQuery, String name) {
        if (rawQuery == null) {
            return "";
        }

        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');

            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }

        return "";
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
