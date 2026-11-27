package com.dictionary.dictionarysuggestion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

/** Fetches optional pronunciation data without changing the local dictionary. */
public class PronunciationService {
    public record Pronunciation(String phonetic, URI audio, URI source) { }
    public static class WordNotFoundException extends IOException {
        public WordNotFoundException() { super("Word not found in pronunciation service"); }
    }

    private final Function<HttpRequest, CompletableFuture<HttpResponse<String>>> sender;
    private final URI endpoint;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<Pronunciation, CompletableFuture<byte[]>> audioCache = new LinkedHashMap<>(32, 0.75f, true);
    private final Map<String, Pronunciation> pronunciationCache = new LinkedHashMap<>(32, 0.75f, true);
    private static final int CACHE_LIMIT = 32;
    private final HttpClient audioClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    public PronunciationService() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                URI.create("https://api.dictionaryapi.dev/api/v2/entries/en/"));
    }

    PronunciationService(HttpClient client, URI endpoint) {
        this(request -> client.sendAsync(request, HttpResponse.BodyHandlers.ofString()), endpoint);
    }

    PronunciationService(Function<HttpRequest, CompletableFuture<HttpResponse<String>>> sender, URI endpoint) {
        this.sender = sender;
        this.endpoint = endpoint;
    }

    public CompletableFuture<Pronunciation> lookup(String word) {
        if (word == null || !word.matches("[a-z]+")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid English word"));
        }
        synchronized (pronunciationCache) {
            Pronunciation cached = pronunciationCache.get(word);
            if (cached != null) return CompletableFuture.completedFuture(cached);
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve(word))
                .timeout(Duration.ofSeconds(10)).GET().build();
        return sender.apply(request)
                .thenApply(response -> {
                    if (response.statusCode() == 404) {
                        throw new CompletionException(new WordNotFoundException());
                    }
                    if (response.statusCode() != 200) {
                        throw new CompletionException(new IOException("Pronunciation service error (HTTP " + response.statusCode() + ")"));
                    }
                    try {
                        Pronunciation result = parse(response.body());
                        synchronized (pronunciationCache) {
                            pronunciationCache.put(word, result);
                            if (pronunciationCache.size() > CACHE_LIMIT)
                                pronunciationCache.remove(pronunciationCache.keySet().iterator().next());
                        }
                        return result;
                    } catch (IOException ex) {
                        throw new CompletionException(ex);
                    }
                });
    }

    /** Reuses successful downloads and in-flight requests for this application session. */
    public CompletableFuture<byte[]> prepareAudio(Pronunciation pronunciation) {
        synchronized (audioCache) {
            CompletableFuture<byte[]> cached = audioCache.get(pronunciation);
            if (cached != null) return cached;
            URI uri = pronunciation.audio();
            URI commonsApi = commonsApiUri(pronunciation.source());
            CompletableFuture<byte[]> request;
            if (commonsApi != null && uri != null && "api.dictionaryapi.dev".equalsIgnoreCase(uri.getHost())) {
                request = downloadCommons(commonsApi).exceptionallyCompose(error -> downloadAudio(uri));
            } else {
                request = downloadAudio(uri).exceptionallyCompose(error -> commonsApi == null
                        ? CompletableFuture.failedFuture(error) : downloadCommons(commonsApi));
            }
            audioCache.put(pronunciation, request);
            if (audioCache.size() > CACHE_LIMIT) audioCache.remove(audioCache.keySet().iterator().next());
            request.whenComplete((data, error) -> {
                if (error != null) synchronized (audioCache) { audioCache.remove(pronunciation, request); }
            });
            return request;
        }
    }

    private CompletableFuture<byte[]> downloadCommons(URI commonsApi) {
            HttpRequest request = HttpRequest.newBuilder(commonsApi).timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "DictionarySuggestion/1.0 (educational desktop application)").GET().build();
            return audioClient.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenCompose(response -> {
                if (response.statusCode() != 200) return CompletableFuture.failedFuture(new IOException("Wikimedia lookup failed"));
                try {
                    URI fallback = findCommonsMp3(response.body());
                    if (fallback == null) return CompletableFuture.failedFuture(new IOException("No Wikimedia MP3 available"));
                    return downloadAudio(fallback);
                } catch (IOException ex) {
                    return CompletableFuture.failedFuture(ex);
                }
            });
    }

    private CompletableFuture<byte[]> downloadAudio(URI uri) {
        if (uri == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid audio URL"));
        }
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "DictionarySuggestion/1.0 (educational desktop application)").GET().build();
        return audioClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).thenApply(response -> {
            if (response.statusCode() != 200 || response.body().length == 0 || response.body().length > 10_000_000) {
                throw new CompletionException(new IOException("Audio download failed (HTTP " + response.statusCode() + ")"));
            }
            return response.body();
        });
    }

    URI commonsApiUri(URI source) {
        if (source == null || !"https".equalsIgnoreCase(source.getScheme())
                || !"commons.wikimedia.org".equalsIgnoreCase(source.getHost())
                || !"/w/index.php".equals(source.getPath()) || source.getRawQuery() == null) return null;
        for (String part : source.getRawQuery().split("&")) {
            if (part.matches("curid=[0-9]+")) {
                return URI.create("https://commons.wikimedia.org/w/api.php?action=query&prop=videoinfo&viprop=url%7Cderivatives&format=json&pageids="
                        + part.substring(6));
            }
        }
        return null;
    }

    URI findCommonsMp3(String json) throws IOException {
        JsonNode pages = mapper.readTree(json).path("query").path("pages");
        for (JsonNode page : pages) {
            for (JsonNode video : page.path("videoinfo")) {
                for (JsonNode derivative : video.path("derivatives")) {
                    if (!"audio/mpeg".equals(derivative.path("type").asText())) continue;
                    try {
                        URI uri = URI.create(derivative.path("src").asText());
                        if ("https".equalsIgnoreCase(uri.getScheme()) && "upload.wikimedia.org".equalsIgnoreCase(uri.getHost())) return uri;
                    } catch (IllegalArgumentException ignored) { }
                }
            }
        }
        return null;
    }

    Pronunciation parse(String json) throws IOException {
        JsonNode entries = mapper.readTree(json);
        if (entries == null || !entries.isArray() || entries.isEmpty()) {
            throw new IOException("Invalid pronunciation response");
        }
        String phonetic = null;
        URI audio = null;
        URI source = null;
        for (JsonNode entry : entries) {
            if (!entry.isObject()) throw new IOException("Invalid pronunciation response");
            JsonNode phonetics = entry.path("phonetics");
            if (phonetics.isArray()) {
                for (JsonNode item : phonetics) {
                    String text = item.path("text").asText("").trim();
                    String audioText = item.path("audio").asText("").trim();
                    if (phonetic == null && !text.isEmpty()) phonetic = text;
                    if (audio == null && !audioText.isEmpty()) {
                        try {
                            URI candidate = URI.create(audioText.startsWith("//") ? "https:" + audioText : audioText);
                            if (("https".equalsIgnoreCase(candidate.getScheme()) || "http".equalsIgnoreCase(candidate.getScheme()))
                                    && candidate.getHost() != null) {
                                audio = candidate;
                                try { source = URI.create(item.path("sourceUrl").asText("")); }
                                catch (IllegalArgumentException ignored) { source = null; }
                            }
                        } catch (IllegalArgumentException ignored) { }
                    }
                }
            }
            String fallback = entry.path("phonetic").asText("").trim();
            if (phonetic == null && !fallback.isEmpty()) phonetic = fallback;
        }
        return new Pronunciation(phonetic, audio, source);
    }
}
