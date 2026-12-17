import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class FetchUrlTool {
    public static final String NAME = "fetchURL";

    public enum Kind { OK, BINARY, ERROR }

    public record Outcome(Kind kind, String forModel, String url, String info) {}

    private static final int MAX_DOWNLOAD_BYTES = 400_000;
    private static final int MAX_TEXT_CHARS = 3500;
    private static final Pattern CHARSET = Pattern.compile("charset\\s*=\\s*\"?([\\w.:-]+)", Pattern.CASE_INSENSITIVE);

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public static ToolSpecification spec() {
        return ToolSpecification.builder()
                .name(NAME)
                .description("Downloads a web page by its URL (http or https) and returns the text content of the page.")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("url", "Full address of the page, starting with http:// or https://")
                        .required("url")
                        .build())
                .build();
    }

    public Outcome fetch(String rawUrl) {
        URI uri = parse(rawUrl);
        if (uri == null) {
            return new Outcome(Kind.ERROR,
                    "Error: \"" + rawUrl + "\" is not a valid http(s) URL. "
                            + "Call fetchURL again with a full address that starts with http:// or https://.",
                    String.valueOf(rawUrl), "invalid URL");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "webreader-lab/1.0")
                    .header("Accept", "text/html,text/plain;q=0.9,*/*;q=0.5")
                    .GET()
                    .build();
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());

            String contentType = response.headers().firstValue("Content-Type").orElse("");
            String mime = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            byte[] data;
            try (InputStream in = response.body()) {
                data = in.readNBytes(MAX_DOWNLOAD_BYTES);
            }
            String finalUrl = response.uri().toString();
            int status = response.statusCode();
            String info = "HTTP " + status + " | " + (mime.isEmpty() ? "unknown" : mime);

            if (status >= 400) {
                return new Outcome(Kind.ERROR,
                        "Error: the server answered HTTP " + status + " for " + finalUrl
                                + ". The page is not available. Tell the user, or try another URL they gave.",
                        finalUrl, info);
            }
            if (isBinary(mime, data)) {
                String shownType = mime.isEmpty() ? "unknown (binary bytes detected)" : mime;
                return new Outcome(Kind.BINARY,
                        "The Content-Type of " + finalUrl + " is " + shownType
                                + ", which is binary data, not text, so its content cannot be shown to you. "
                                + "Think again, carefully and thoroughly: do not guess what the file contains. "
                                + "Either call fetchURL with a different text or HTML address, "
                                + "or explain to the user that this resource is binary and cannot be read as text.",
                        finalUrl, info);
            }

            String text = new String(data, charsetOf(contentType));
            String title = "";
            String body;
            if (mime.contains("html") || text.stripLeading().startsWith("<")) {
                title = title(text);
                body = body(text);
            } else {
                body = tidy(text);
            }
            boolean cut = body.length() > MAX_TEXT_CHARS;
            if (cut) {
                body = body.substring(0, MAX_TEXT_CHARS);
            }
            StringBuilder sb = new StringBuilder();
            sb.append("<page>\nURL: ").append(finalUrl)
              .append("\nHTTP ").append(status)
              .append(", Content-Type: ").append(mime.isEmpty() ? "unspecified" : mime).append('\n');
            if (!title.isEmpty()) {
                sb.append("TITLE: ").append(title).append('\n');
            }
            sb.append("TEXT:\n").append(body.isEmpty() ? "(the page has no readable text)" : body);
            if (cut) {
                sb.append("\n[text truncated]");
            }
            sb.append("\n</page>");
            return new Outcome(Kind.OK, sb.toString(), finalUrl, info);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(Kind.ERROR, "Error: the download was interrupted.", uri.toString(), "interrupted");
        } catch (Exception e) {
            return new Outcome(Kind.ERROR,
                    "Error: could not download " + uri + " (" + e.getClass().getSimpleName() + ": " + e.getMessage()
                            + "). Tell the user, or try another URL they gave.",
                    uri.toString(), "error " + e.getClass().getSimpleName());
        }
    }

    static URI parse(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            if (scheme == null || uri.getHost() == null
                    || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return null;
            }
            return uri;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static boolean isBinary(String mime, byte[] data) {
        if (!mime.isEmpty()) {
            boolean textual = mime.startsWith("text/") || mime.contains("json") || mime.contains("xml")
                    || mime.contains("html") || mime.contains("javascript") || mime.contains("yaml")
                    || mime.contains("csv");
            return !textual;
        }
        int n = Math.min(data.length, 1024);
        for (int i = 0; i < n; i++) {
            if (data[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static Charset charsetOf(String contentType) {
        Matcher m = CHARSET.matcher(contentType);
        if (m.find()) {
            try {
                return Charset.forName(m.group(1));
            } catch (Exception ignored) {
                // неизвестная кодировка — падаем на UTF-8
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(\\d{1,6});");


    private static String title(String html) {
        Matcher m = TITLE.matcher(html);
        return m.find() ? tidy(decode(m.group(1))) : "";
    }

    private static String body(String html) {
        String s = html
                .replaceAll("(?is)<!--.*?-->", " ")
                .replaceAll("(?is)<(script|style|noscript|svg|head)\\b.*?</\\1>", " ")
                .replaceAll("(?i)<(br|/p|/div|/li|/tr|/h[1-6]|/section|/article)[^>]*>", "\n")
                .replaceAll("(?s)<[^>]+>", " ");
        return tidy(decode(s));
    }

    private static String tidy(String s) {
        return s.replaceAll("[ \\t\\u00a0\\x0B\\f\\r]+", " ")
                .replaceAll(" ?\\n ?", "\n")
                .replaceAll("\\n{2,}", "\n")
                .trim();
    }

    private static String decode(String s) {
        String r = NUMERIC_ENTITY.matcher(s).replaceAll(mr -> {
            int cp = Integer.parseInt(mr.group(1));
            return Matcher.quoteReplacement(Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : "");
        });
        return r.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }
}
