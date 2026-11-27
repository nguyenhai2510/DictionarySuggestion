package com.dictionary.dictionarysuggestion.service;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpResponse;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

class PronunciationServiceTest {
    @SuppressWarnings("unchecked")
    private PronunciationService service(int status, String body) {
        HttpResponse<String> response = (HttpResponse<String>) Proxy.newProxyInstance(
                HttpResponse.class.getClassLoader(), new Class<?>[]{HttpResponse.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "statusCode" -> status;
                    case "body" -> body;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return new PronunciationService(request -> CompletableFuture.completedFuture(response),
                URI.create("https://example.com/entries/"));
    }

    @Test
    void readsPhoneticAndAudioFromDifferentEntries() throws Exception {
        var result = service(200, """
                [{"phonetics":[{"text":"/ˈæpəl/","audio":""},
                  {"audio":"//example.com/apple.mp3"}]}]
                """).lookup("apple").join();
        assertEquals("/ˈæpəl/", result.phonetic());
        assertEquals(URI.create("https://example.com/apple.mp3"), result.audio());
    }

    @Test
    void handlesMissingFieldsAndFallback() throws Exception {
        var result = service(200, "[{\"phonetic\":\"/test/\",\"phonetics\":[{\"audio\":\"\"}]}]")
                .lookup("test").join();
        assertEquals("/test/", result.phonetic());
        assertNull(result.audio());
    }

    @Test
    void handlesAudioWithoutPhonetic() throws Exception {
        var result = service(200, "[{\"phonetics\":[{\"audio\":\"https://example.com/a.mp3\"}]}]")
                .lookup("test").join();
        assertNull(result.phonetic());
        assertNotNull(result.audio());
    }

    @Test
    void handlesNotFound() throws Exception {
        assertThrows(CompletionException.class, () -> service(404, "{}").lookup("missing").join());
    }

    @Test
    void rejectsInvalidResponse() throws Exception {
        assertThrows(CompletionException.class, () -> service(200, "not json").lookup("test").join());
    }

    @Test
    void rejectsUnsafeAudioAndInvalidWords() throws Exception {
        var service = service(200, "[{\"phonetics\":[{\"audio\":\"file:///secret\"}]}]");
        assertNull(service.lookup("test").join().audio());
        assertThrows(CompletionException.class, () -> service.lookup("../test").join());
    }

    @Test
    void propagatesNetworkFailure() {
        var service = new PronunciationService(request -> CompletableFuture.failedFuture(
                new java.net.http.HttpTimeoutException("Timed out")), URI.create("https://example.com/entries/"));
        assertInstanceOf(java.net.http.HttpTimeoutException.class,
                assertThrows(CompletionException.class, () -> service.lookup("test").join()).getCause());
    }

    @Test
    void findsWikimediaFallbackAndRejectsUntrustedSources() throws Exception {
        var service = service(200, "[]");
        var result = service.parse("""
                [{"phonetics":[{"audio":"https://example.com/a.mp3",
                  "sourceUrl":"https://commons.wikimedia.org/w/index.php?curid=9014262"}]}]
                """);
        assertTrue(service.commonsApiUri(result.source()).toString().endsWith("pageids=9014262"));
        assertNull(service.commonsApiUri(URI.create("https://evil.example/w/index.php?curid=9014262")));
        assertEquals(URI.create("https://upload.wikimedia.org/test.mp3"), service.findCommonsMp3("""
                {"query":{"pages":{"9014262":{"videoinfo":[{"derivatives":[
                {"type":"audio/mpeg","src":"https://upload.wikimedia.org/test.mp3"}]}]}}}}
                """));
        assertNull(service.findCommonsMp3("""
                {"query":{"pages":{"1":{"videoinfo":[{"derivatives":[
                {"type":"audio/mpeg","src":"https://evil.example/test.mp3"}]}]}}}}
                """));
    }

    @Test
    void cachesSuccessfulLookupsButRetriesFailures() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        @SuppressWarnings("unchecked")
        HttpResponse<String> response = (HttpResponse<String>) Proxy.newProxyInstance(
                HttpResponse.class.getClassLoader(), new Class<?>[]{HttpResponse.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "statusCode" -> 200;
                    case "body" -> "[{\"phonetic\":\"/test/\"}]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        var service = new PronunciationService(request -> {
            if (calls.incrementAndGet() == 1) return CompletableFuture.failedFuture(new RuntimeException("offline"));
            return CompletableFuture.completedFuture(response);
        }, URI.create("https://example.com/entries/"));
        assertThrows(CompletionException.class, () -> service.lookup("test").join());
        service.lookup("test").join();
        service.lookup("test").join();
        assertEquals(2, calls.get());
    }
}
