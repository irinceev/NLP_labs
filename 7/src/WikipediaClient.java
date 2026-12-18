import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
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

        String host = URI.create(url).getHost();

        String language = host.substring(0, host.indexOf(".wikipedia.org"));

        String title = URI.create(url).getPath()
                .replaceFirst("^/wiki/", "")
                .replace('_', ' ');

        if (title.isBlank()) {
            throw new IllegalArgumentException("Некорректная ссылка");
        }

        String apiUrl = "https://" + language +
                ".wikipedia.org/w/api.php?action=query" +
                "&prop=extracts&explaintext=1&format=json&redirects=1" +
                "&titles=" + encode(title);

        JsonNode root = getJson(apiUrl);
        JsonNode pages = root.path("query").path("pages");

        for (JsonNode page : pages) {
            return page.path("extract").asText();
        }

        return "";
    }

    // Поиск статей по утверждению (с готовыми ссылками)
    public List<WikiHit> search(String query) throws Exception {
        String apiUrl = API_URL +
                "?action=query&list=search&srsearch=" +
                encode(query) +
                "&srlimit=5&format=json";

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

        return hits;
    }

    // Вводная часть статьи по заголовку (для проверки утверждений)
    public String readIntro(String title) throws Exception {
        String apiUrl = API_URL +
                "?action=query&prop=extracts&exintro=1&explaintext=1" +
                "&format=json&redirects=1&titles=" + encode(title);

        JsonNode pages = getJson(apiUrl).path("query").path("pages");

        for (JsonNode page : pages) {
            return page.path("extract").asText();
        }

        return "";
    }

    // Получение JSON через HTTP
    private JsonNode getJson(String url) throws Exception {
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
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
