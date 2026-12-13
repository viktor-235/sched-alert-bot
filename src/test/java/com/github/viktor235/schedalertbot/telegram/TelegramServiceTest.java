package com.github.viktor235.schedalertbot.telegram;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.viktor235.schedalertbot.monitoring.BotMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.objects.ApiResponse;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TelegramServiceTest {

    private static final String IMAGE = "https://example.com/image.jpg";

    private SimpleMeterRegistry registry;
    private BotMetrics metrics;

    @BeforeEach
    void setup() {
        registry = new SimpleMeterRegistry();
        metrics = new BotMetrics(registry, mock(TelegramUserRepository.class));
    }

    @Test
    void isEnabled_whenTokenBlank_thenFalse() {
        assertThat(service("").isEnabled()).isFalse();
        assertThat(service(null).isEnabled()).isFalse();
    }

    @Test
    void isEnabled_whenTokenSet_thenTrue() {
        assertThat(service("123:abc").isEnabled()).isTrue();
    }

    @Test
    void send_whenDisabled_thenNothingSentNorCounted() throws Exception {
        TelegramService service = spy(service(""));

        service.sendMessage("1", "text");
        service.sendPhotoMessage("1", IMAGE, "caption");
        service.sendPhotoMessage("1", null, "caption without image");

        verify(service, never()).execute(any(SendMessage.class));
        verify(service, never()).execute(any(SendPhoto.class));
        assertNoSends();
    }

    @Test
    void sendPhoto_whenDelivered_thenPhotoOk() throws Exception {
        TelegramService service = enabledService();
        doReturn(new Message()).when(service).execute(any(SendPhoto.class));

        service.sendPhotoMessage("1", IMAGE, "caption");

        assertThat(sends("photo", "ok")).isEqualTo(1);
    }

    @Test
    void sendPhoto_whenNoImage_thenTextOk() throws Exception {
        TelegramService service = enabledService();
        doReturn(new Message()).when(service).execute(any(SendMessage.class));

        service.sendPhotoMessage("1", null, "caption");

        assertThat(sends("text", "ok")).isEqualTo(1);
        assertThat(sends("photo", "ok")).isZero();
    }

    @Test
    void send_whenUserBlockedBot_thenNotCounted() throws Exception {
        TelegramService service = enabledService();
        doThrow(requestError(403, "Forbidden: bot was blocked by the user")).when(service).execute(any(SendMessage.class));

        service.sendMessage("1", "text");

        assertNoSends();
    }

    @Test
    void send_whenNetworkError_thenError() throws Exception {
        TelegramService service = enabledService();
        doThrow(new TelegramApiException("Unable to execute sendphoto method", new java.net.SocketTimeoutException()))
                .when(service).execute(any(SendPhoto.class));
        doThrow(requestError(400, "Bad Request: chat not found")).when(service).execute(any(SendMessage.class));

        service.sendPhotoMessage("1", IMAGE, "caption");
        service.sendMessage("1", "text");

        assertThat(sends("photo", "error")).isEqualTo(1);
        assertThat(sends("text", "error")).isEqualTo(1);
    }

    private TelegramService enabledService() {
        TelegramService service = spy(service("123:abc"));
        ReflectionTestUtils.invokeMethod(service, "init");
        return service;
    }

    private TelegramService service(String token) {
        TelegramService service = new TelegramService(mock(TelegramUserRepository.class), metrics, Clock.systemUTC());
        ReflectionTestUtils.setField(service, "botToken", token);
        return service;
    }

    private static TelegramApiRequestException requestError(int code, String description) throws Exception {
        ApiResponse<Boolean> response = new ObjectMapper().readValue(
                "{\"ok\":false,\"error_code\":%d,\"description\":\"%s\"}".formatted(code, description),
                new TypeReference<>() {
                });
        return new TelegramApiRequestException("Error sending message", response);
    }

    private double sends(String kind, String result) {
        return registry.get(BotMetrics.TELEGRAM_SENDS).tags("kind", kind, "result", result).counter().count();
    }

    private void assertNoSends() {
        assertThat(registry.find(BotMetrics.TELEGRAM_SENDS).counters()).allMatch(c -> c.count() == 0);
    }
}
