package com.github.viktor235.schedalertbot.site.stopgame;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.viktor235.schedalertbot.AbstractIntegrationTest;
import com.github.viktor235.schedalertbot.calendar.CalendarExporter;
import com.github.viktor235.schedalertbot.calendar.CalendarPublisher;
import com.github.viktor235.schedalertbot.calendar.PublishOutcome;
import com.github.viktor235.schedalertbot.monitoring.BotMetrics;
import com.github.viktor235.schedalertbot.site.stopgame.model.EventStatus;
import com.github.viktor235.schedalertbot.site.stopgame.model.SgEventEntry;
import com.github.viktor235.schedalertbot.site.stopgame.model.SgEventRepository;
import com.github.viktor235.schedalertbot.telegram.TelegramService;
import com.github.viktor235.schedalertbot.telegram.TelegramUser;
import com.github.viktor235.schedalertbot.telegram.TelegramUserRepository;
import com.github.viktor235.schedalertbot.utils.JsonAssertions;
import com.github.viktor235.schedalertbot.utils.MutableClock;
import com.github.viktor235.schedalertbot.utils.TestUtils;
import com.github.viktor235.schedalertbot.web.BrokenPageException;
import com.github.viktor235.schedalertbot.web.ScraperException;
import com.github.viktor235.schedalertbot.web.XpathScraper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.AllArgsConstructor;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.objects.Message;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
class SgIntegrationTest extends AbstractIntegrationTest {

    private static final String TEST_USER_ID = "123456789";
    private static final String TEST_USERNAME = "testUser";

    @Autowired
    private SgProcessor processor;
    @Autowired
    private SgEventRepository repo;
    @Autowired
    private TelegramUserRepository userRepo;
    @SpyBean
    private TelegramService telegramService;
    @SpyBean
    private XpathScraper scraper;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private MongoTemplate mongoTemplate;
    @SpyBean
    private CalendarExporter calendarExporter;
    @SpyBean
    private CalendarPublisher calendarPublisher;
    @Autowired
    private SgScheduler scheduler;
    @Autowired
    private MeterRegistry meterRegistry;

    private static final Instant NOW = Instant.parse("2025-02-20T00:00:00.000Z");
    private static final MutableClock CLOCK = new MutableClock(NOW);
    private static final String EVENTS_DIR = "src/test/resources/web/stopgame/events/";
    private static final String EVENT_A_ID = "1451";
    private static final String EVENT_B_ID = "1452";
    private static final String EVENT_C_ID = "1449";
    private static final Path ICS_FILE = createTempDir().resolve("stopgame.ics");

    @DynamicPropertySource
    static void icsProperties(DynamicPropertyRegistry registry) {
        registry.add("site.stopgame.ics.enabled", () -> "true");
        registry.add("site.stopgame.ics.path", ICS_FILE::toString);
    }

    @TestConfiguration
    static class FixedClockConfig {
        @org.springframework.context.annotation.Bean
        public Clock clock() {
            return CLOCK;
        }
    }

    @BeforeEach
    void setup() {
        CLOCK.set(NOW);
        repo.deleteAll();
        userRepo.deleteAll();
        reset(telegramService, calendarExporter, calendarPublisher);

        registerUser(TEST_USER_ID, TEST_USERNAME);

        doNothing().when(telegramService).sendPhotoMessage(any(), any(), any());
        doNothing().when(telegramService).sendMessage(any(), any(), any());
        deleteCalendar();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(InputSource.class)
    void testEventProcessor(InputSource input) throws IOException {
        if (input.dbSeedPath != null) {
            List<SgEventEntry> seed = TestUtils.readJsonListFile(input.dbSeedPath, mapper, SgEventEntry.class);
            // Insert keeps the seed's version, so that a seed can also serve as the expected state
            mongoTemplate.insertAll(seed);
        }

        givenPage(input.actualHtmlPath);

        processor.process();

        List<SgEventEntry> actualEvents = repo.findAll();
        List<SgEventEntry> expectedEvents = TestUtils.readJsonListFile(input.expectedDbPath, mapper, SgEventEntry.class);
        JsonAssertions.assertThatJson(actualEvents)
                .ignoringFields("createdAt", "updatedAt")
                .isEqualToJson(expectedEvents);

        List<MessageWrapper> expectedMsgs = TestUtils.readJsonListFile(input.expectedMessagesPath, mapper, MessageWrapper.class);
        JsonAssertions.assertThatJson(sentMessages())
                .isEqualToJson(expectedMsgs);
    }

    @Test
    void testEventLifecycleAcrossSeveralRuns() throws IOException {
        // Event a: scheduled -> live -> gone -> scheduled again, each site state processed twice
        List<String> pages = List.of("a-b-c.html", "a_live-b-c.html", "b-c.html", "a-b-c.html");
        List<List<String>> expectedHeaders = List.of(
                List.of("🆕 Новое событие", "🆕 Новое событие", "🆕 Новое событие"), List.of(),
                List.of("🔴 В эфире"), List.of(),
                List.of(), List.of(),
                List.of("🔁 Снова в расписании"), List.of());
        List<EventStatus> expectedStatuses = List.of(
                EventStatus.SCHEDULED, EventStatus.SCHEDULED,
                EventStatus.LIVE, EventStatus.LIVE,
                EventStatus.FINISHED, EventStatus.FINISHED,
                EventStatus.SCHEDULED, EventStatus.SCHEDULED);
        Instant scheduledDate = Instant.parse("2025-02-21T15:00:00Z");
        Instant liveAt = NOW.plus(Duration.ofHours(2));
        Instant goneAt = NOW.plus(Duration.ofHours(4));

        for (int run = 0; run < expectedHeaders.size(); run++) {
            String page = pages.get(run / 2);
            CLOCK.set(NOW.plus(Duration.ofHours(run)));
            clearInvocations(telegramService);
            givenPage(EVENTS_DIR + page);

            processor.process();

            String step = "run " + (run + 1) + " (" + page + ")";
            assertThat(sentMessages())
                    .as(step + ": messages")
                    .extracting(msg -> msg.message().lines().findFirst().orElseThrow())
                    .map(header -> header.startsWith("🔴 В эфире") ? "🔴 В эфире" : header)
                    .containsExactlyElementsOf(expectedHeaders.get(run));

            List<SgEventEntry> events = repo.findAll();
            assertThat(events).as(step + ": events").hasSize(3);
            SgEventEntry a = repo.findById(EVENT_A_ID).orElseThrow();
            assertThat(a.getStatus()).as(step + ": status").isEqualTo(expectedStatuses.get(run));
            assertThat(a.getDate()).as(step + ": date").isEqualTo(scheduledDate);
            assertThat(a.getStartedAt()).as(step + ": startedAt").isEqualTo(run < 2 ? null : liveAt);
            assertThat(a.getEndedAt()).as(step + ": endedAt").isEqualTo(run < 4 ? null : goneAt);
            // Saved on the first run of each state only
            assertThat(a.getVersion()).as(step + ": version").isEqualTo((long) run / 2);
            assertThat(events).as(step + ": other events are saved once")
                    .filteredOn(e -> !e.getId().equals(EVENT_A_ID))
                    .extracting(SgEventEntry::getVersion)
                    .containsOnly(0L);
        }
    }

    @Test
    void testEachMessageIsSentToEveryUser() throws IOException {
        String secondUserId = "987654321";
        registerUser(secondUserId, "secondUser");
        givenPage(EVENTS_DIR + "a-b-c.html");

        processor.process();

        List<MessageWrapper> expectedMsgs = TestUtils.readJsonListFile(EVENTS_DIR + "a-b-c-msg.json", mapper, MessageWrapper.class);
        List<MessageWrapper> sent = sentMessages();
        assertThat(sent).hasSize(expectedMsgs.size() * 2);
        for (MessageWrapper expected : expectedMsgs) {
            assertThat(sent)
                    .filteredOn(msg -> msg.message().equals(expected.message()))
                    .extracting(MessageWrapper::chatId)
                    .containsExactlyInAnyOrder(TEST_USER_ID, secondUserId);
        }
    }

    @Test
    void testRunWithoutUsersSavesEventsAndSendsNothing() throws IOException {
        userRepo.deleteAll();
        givenPage(EVENTS_DIR + "a-b-c.html");

        processor.process();

        List<SgEventEntry> expectedEvents = TestUtils.readJsonListFile(EVENTS_DIR + "a-b-c-db-expected.json", mapper, SgEventEntry.class);
        JsonAssertions.assertThatJson(repo.findAll())
                .ignoringFields("createdAt", "updatedAt")
                .isEqualToJson(expectedEvents);
        assertThat(sentMessages()).isEmpty();
    }

    @Test
    void testUserRegisteredLaterIsNotNotifiedAboutStoredEvents() throws IOException {
        userRepo.deleteAll();
        givenPage(EVENTS_DIR + "a-b-c.html");
        processor.process();

        registerUser(TEST_USER_ID, TEST_USERNAME);
        CLOCK.set(NOW.plus(Duration.ofMinutes(1)));
        processor.process();

        assertThat(repo.findAll()).hasSize(3);
        assertThat(sentMessages()).isEmpty();
    }

    // Calendar export

    @Test
    void testCalendarWrittenAfterSaveWithAllStoredEvents() throws IOException {
        seed(EVENTS_DIR + "a-b-c-seed.json");
        Files.writeString(ICS_FILE, "old content");
        // Only b and c change
        givenPage(EVENTS_DIR + "a-b_new_date-c_new_desc.html");

        processor.process();

        assertThat(calendarUids()).containsExactlyInAnyOrder(EVENT_A_ID, EVENT_B_ID, EVENT_C_ID);
        // SEQUENCE follows the stored version: changed events are bumped, the unchanged one is not
        assertThat(calendarEntry(EVENT_A_ID)).contains("SEQUENCE:0\r\n");
        assertThat(calendarEntry(EVENT_B_ID)).contains("SEQUENCE:1\r\n");
        assertThat(calendarEntry(EVENT_C_ID)).contains("SEQUENCE:1\r\n");
    }

    @Test
    void testCalendarUntouchedWhenNothingSaved() throws IOException {
        seed(EVENTS_DIR + "a_live-b-c-seed.json");
        Files.writeString(ICS_FILE, "old content");
        givenPage(EVENTS_DIR + "a_live-b-c.html");

        processor.process();

        assertThat(ICS_FILE).hasContent("old content");
    }

    @Test
    void testCalendarWrittenWhenMissingAndNothingSaved() throws IOException {
        seed(EVENTS_DIR + "a_live-b-c-seed.json");
        givenPage(EVENTS_DIR + "a_live-b-c.html");

        processor.process();

        assertThat(repo.findAll()).extracting(SgEventEntry::getVersion).containsOnly(0L);
        assertThat(calendarUids()).containsExactlyInAnyOrder(EVENT_A_ID, EVENT_B_ID, EVENT_C_ID);
    }

    @Test
    void testLiveEventKeepsCalendarByteIdentical() throws IOException {
        seed(EVENTS_DIR + "a-b-c-seed.json");
        givenPage(EVENTS_DIR + "a_live-b-c.html");
        processor.process();
        byte[] first = Files.readAllBytes(ICS_FILE);
        // Live, but still at the scheduled time
        assertThat(calendarEntry(EVENT_A_ID)).contains("DTSTART;TZID=Europe/Moscow:20250221T180000\r\n", "DTEND;TZID=Europe/Moscow:20250221T200000\r\n");

        for (int run = 1; run <= 2; run++) {
            CLOCK.set(NOW.plus(Duration.ofHours(run)));
            deleteCalendar(); // Forces regeneration on a run without saves

            processor.process();

            assertThat(Files.readAllBytes(ICS_FILE)).as("run " + (run + 1)).isEqualTo(first);
        }
    }

    @Test
    void testFinishedStreamUsesRealTiming() throws IOException {
        // a went live at NOW
        seed(EVENTS_DIR + "a_live-b-c-seed.json");
        CLOCK.set(NOW.plus(Duration.ofHours(3)));
        givenPage(EVENTS_DIR + "b-c.html");

        processor.process();

        assertThat(repo.findById(EVENT_A_ID).orElseThrow().getStatus()).isEqualTo(EventStatus.FINISHED);
        assertThat(calendarEntry(EVENT_A_ID)).contains("DTSTART;TZID=Europe/Moscow:20250220T030000\r\n", "DTEND;TZID=Europe/Moscow:20250220T060000\r\n");
    }

    @Test
    void testCanceledEventRemovedFromCalendar() throws IOException {
        givenPage(EVENTS_DIR + "a-b-c.html");
        processor.process();
        assertThat(calendarUids()).containsExactlyInAnyOrder(EVENT_A_ID, EVENT_B_ID, EVENT_C_ID);

        CLOCK.set(NOW.plus(Duration.ofHours(1)));
        // a and c disappear before their dates
        givenPage(EVENTS_DIR + "b.html");
        processor.process();

        assertThat(calendarUids()).containsExactly(EVENT_B_ID);
    }

    @Test
    void testExportFailureDoesNotStopSavingAndNotifications() throws IOException {
        doThrow(new UncheckedIOException(new IOException("disk full"))).when(calendarExporter).export(any());
        givenPage(EVENTS_DIR + "a-b-c.html");

        processor.process();

        assertThat(repo.findAll()).hasSize(3);
        assertThat(sentMessages()).hasSize(3);
        assertThat(ICS_FILE).doesNotExist();

        // The next run that saves something writes the file
        doCallRealMethod().when(calendarExporter).export(any());
        CLOCK.set(NOW.plus(Duration.ofHours(1)));
        givenPage(EVENTS_DIR + "a-b_new_date-c_new_desc.html");

        processor.process();

        assertThat(calendarUids()).containsExactlyInAnyOrder(EVENT_A_ID, EVENT_B_ID, EVENT_C_ID);
    }

    // Calendar publishing

    @Test
    void testPublisherCalledOnRunWithoutSaves() throws IOException {
        seed(EVENTS_DIR + "a_live-b-c-seed.json");
        Files.writeString(ICS_FILE, "old content");
        givenPage(EVENTS_DIR + "a_live-b-c.html");

        processor.process();

        assertThat(repo.findAll()).extracting(SgEventEntry::getVersion).containsOnly(0L);
        verify(calendarPublisher).publish();
    }

    @Test
    void testPublishFailureDoesNotStopSavingExportAndNotifications() throws IOException {
        doThrow(new IllegalStateException("GitHub unavailable")).when(calendarPublisher).publish();
        givenPage(EVENTS_DIR + "a-b-c.html");

        processor.process();

        assertThat(repo.findAll()).hasSize(3);
        assertThat(sentMessages()).hasSize(3);
        assertThat(calendarUids()).containsExactlyInAnyOrder(EVENT_A_ID, EVENT_B_ID, EVENT_C_ID);
        verify(calendarPublisher).publish();
    }

    @Test
    void testEventsOlderThanPastPeriodNotLoadedNorExported() throws IOException {
        // Past period 3y: cutoff is 2022-02-20T00:00Z
        Instant cutoff = Instant.parse("2022-02-20T00:00:00Z");
        mongoTemplate.insertAll(List.of(
                storedEvent("9001", EventStatus.FINISHED, cutoff.minus(Duration.ofDays(30)), cutoff.minus(Duration.ofDays(30))), // too old
                storedEvent("9002", EventStatus.FINISHED, cutoff.minus(Duration.ofHours(1)), cutoff), // scheduled before, started at the cutoff
                storedEvent("9003", EventStatus.FINISHED, cutoff, null), // never live, scheduled at the cutoff
                storedEvent("9004", EventStatus.CANCELED, NOW.plus(Duration.ofDays(1)), null),
                storedEvent("9005", EventStatus.SCHEDULED, null, null))); // no start

        assertThat(repo.findAllByStatusInStartingFrom(Set.of(EventStatus.SCHEDULED, EventStatus.LIVE, EventStatus.FINISHED), cutoff))
                .extracting(SgEventEntry::getId)
                .containsExactlyInAnyOrder("9002", "9003");

        givenPage(EVENTS_DIR + "a-b-c.html");
        processor.process();

        assertThat(calendarUids()).containsExactlyInAnyOrder("9002", "9003", EVENT_A_ID, EVENT_B_ID, EVENT_C_ID);
    }

    // Broken page

    @Test
    void testNoEventsWithoutEmptyMarkerChangesNothing() throws IOException {
        assertBrokenPageChangesNothing(EVENTS_DIR + "no-events.html", doc -> doc.select("div.empty").remove());
    }

    @Test
    void testEventsWithoutNamesChangeNothing() throws IOException {
        assertBrokenPageChangesNothing(EVENTS_DIR + "a-b-c.html", doc -> doc.select("[class*=_stream-title_]").remove());
    }

    @Test
    void testUnparseableDateCountedAsBrokenPage() throws IOException {
        assertBrokenPageChangesNothing(EVENTS_DIR + "a-b-c.html",
                doc -> doc.selectFirst("div[data-key=1452] [class*=_stream-info__value_]").text("32 мартобря"));
    }

    @Test
    void testRunAfterBrokenPageAppliesOnlyRealChanges() throws IOException {
        givenPage(EVENTS_DIR + "a-b-c.html");
        processor.process();
        givenPage(EVENTS_DIR + "no-events.html", doc -> doc.select("div.empty").remove());
        CLOCK.set(NOW.plus(Duration.ofMinutes(1)));
        assertThatThrownBy(scheduler::performProcessing).isInstanceOf(BrokenPageException.class);
        clearInvocations(telegramService);

        // Same events as before the outage: nothing to save or send
        givenPage(EVENTS_DIR + "a-b-c.html");
        CLOCK.set(NOW.plus(Duration.ofMinutes(2)));
        processor.process();
        assertThat(repo.findAll()).extracting(SgEventEntry::getVersion).containsOnly(0L);
        assertThat(sentMessages()).isEmpty();

        // a disappeared during the outage: canceled as usual on the first valid page without it
        givenPage(EVENTS_DIR + "b-c.html");
        CLOCK.set(NOW.plus(Duration.ofMinutes(3)));
        processor.process();
        assertThat(repo.findById(EVENT_A_ID).orElseThrow().getStatus()).isEqualTo(EventStatus.CANCELED);
        assertThat(sentMessages())
                .extracting(msg -> msg.message().lines().findFirst().orElseThrow())
                .containsExactly("❌ Отмена события");
    }

    private void assertBrokenPageChangesNothing(String htmlPath, Consumer<Document> breakPage) throws IOException {
        // a LIVE, b and c SCHEDULED: the statuses a false empty page would end
        seed(EVENTS_DIR + "a_live-b-c-seed.json");
        List<SgEventEntry> before = repo.findAll();
        double brokenBefore = runs("broken_page");
        double internalBefore = runs("internal");
        givenPage(htmlPath, breakPage);
        CLOCK.set(NOW.plus(Duration.ofMinutes(1)));

        assertThatThrownBy(scheduler::performProcessing).isInstanceOf(BrokenPageException.class);

        JsonAssertions.assertThatJson(repo.findAll()).isEqualTo(before);
        assertThat(sentMessages()).isEmpty();
        verify(calendarExporter, never()).export(any());
        verify(calendarPublisher, never()).publish();
        assertThat(Files.exists(ICS_FILE)).isFalse();
        assertThat(runs("broken_page")).isEqualTo(brokenBefore + 1);
        assertThat(runs("internal")).isEqualTo(internalBefore);
    }

    // Metrics. The registry is shared by the tests of this context, so changes are asserted as deltas.

    @Test
    void testSuccessfulRunRecordedWithLastSuccess() throws IOException {
        givenPage(EVENTS_DIR + "a-b-c.html");
        double okBefore = runs("ok");
        Instant runAt = NOW.plus(Duration.ofMinutes(10));
        CLOCK.set(runAt);

        scheduler.performProcessing();

        assertThat(runs("ok")).isEqualTo(okBefore + 1);
        // APP_ENV is not set in tests
        assertThat(meterRegistry.get(BotMetrics.SOURCE_RUN).tag("result", "ok").timer().getId().getTag("env"))
                .isEqualTo("local");
        assertThat(sourceGauge(BotMetrics.SOURCE_LAST_SUCCESS)).isEqualTo(runAt.getEpochSecond());
        assertThat(sourceGauge(BotMetrics.SOURCE_EVENTS)).isEqualTo(3);
    }

    @Test
    void testBlockedRunRecordedRethrownAndKeepsLastValues() throws IOException {
        givenPage(EVENTS_DIR + "a-b-c.html");
        scheduler.performProcessing();
        repo.deleteAll();
        clearInvocations(telegramService);
        double lastSuccess = sourceGauge(BotMetrics.SOURCE_LAST_SUCCESS);
        double blockedBefore = runs("blocked");
        double okBefore = runs("ok");
        // XpathScraper wraps the Jsoup error the same way
        doThrow(new ScraperException("Error while accessing document",
                new HttpStatusException("HTTP error fetching URL", 429, "https://stopgame.ru/live_schedule")))
                .when(scraper).parseDocument(any());
        CLOCK.set(NOW.plus(Duration.ofMinutes(1)));

        assertThatThrownBy(scheduler::performProcessing).isInstanceOf(ScraperException.class);

        assertThat(runs("blocked")).isEqualTo(blockedBefore + 1);
        assertThat(runs("ok")).isEqualTo(okBefore);
        assertThat(sourceGauge(BotMetrics.SOURCE_LAST_SUCCESS)).isEqualTo(lastSuccess);
        assertThat(sourceGauge(BotMetrics.SOURCE_EVENTS)).isEqualTo(3);
        assertThat(repo.findAll()).isEmpty();
        assertThat(sentMessages()).isEmpty();
    }

    @Test
    void testEventsFoundOnPage() throws IOException {
        givenPage(EVENTS_DIR + "a-b-c.html");
        processor.process();
        assertThat(sourceGauge(BotMetrics.SOURCE_EVENTS)).isEqualTo(3);

        givenPage(EVENTS_DIR + "no-events.html");
        processor.process();
        assertThat(sourceGauge(BotMetrics.SOURCE_EVENTS)).isZero();
    }

    @Test
    void testNotificationsCountedOncePerEventWhateverRecipients() throws IOException {
        registerUser("987654321", "secondUser");
        // a LIVE disappears, b changes, c is new, d is canceled
        seed(EVENTS_DIR + "a_live-b_old_desc-d-seed.json");
        givenPage(EVENTS_DIR + "b-c.html");
        Map<String, Double> before = notifications();

        processor.process();

        assertThat(notificationDelta(before)).isEqualTo(Map.of(
                "new", 1.0, "update", 1.0, "canceled", 1.0, "live", 0.0, "returned", 0.0));
        JsonAssertions.assertThatJson(repo.findAll())
                .ignoringFields("createdAt", "updatedAt")
                .isEqualToJson(TestUtils.readJsonListFile(EVENTS_DIR + "a_finished-b-c-d_canceled-db-expected.json", mapper, SgEventEntry.class));
        assertThat(sentMessages()).hasSize(6);
    }

    @Test
    void testReturnedNotificationCounted() throws IOException {
        seed(EVENTS_DIR + "a_canceled-b-c-seed.json");
        givenPage(EVENTS_DIR + "a-b-c.html");
        Map<String, Double> before = notifications();

        processor.process();

        assertThat(notificationDelta(before)).isEqualTo(Map.of(
                "new", 0.0, "update", 0.0, "canceled", 0.0, "live", 0.0, "returned", 1.0));
    }

    @Test
    void testLiveCountedAndFinishedNot() throws IOException {
        seed(EVENTS_DIR + "a-b-c-seed.json");
        givenPage(EVENTS_DIR + "a_live-b-c.html");
        Map<String, Double> before = notifications();

        processor.process();

        assertThat(notificationDelta(before)).isEqualTo(Map.of(
                "new", 0.0, "update", 0.0, "canceled", 0.0, "live", 1.0, "returned", 0.0));

        before = notifications();
        CLOCK.set(NOW.plus(Duration.ofHours(3)));
        givenPage(EVENTS_DIR + "b-c.html");

        processor.process();

        assertThat(repo.findById(EVENT_A_ID).orElseThrow().getStatus()).isEqualTo(EventStatus.FINISHED);
        assertThat(notificationDelta(before)).allSatisfy((type, delta) -> assertThat(delta).as(type).isZero());
    }

    @Test
    void testUnchangedRunCountsNoNotification() throws IOException {
        seed(EVENTS_DIR + "a_live-b-c-seed.json");
        givenPage(EVENTS_DIR + "a_live-b-c.html");
        Map<String, Double> before = notifications();

        processor.process();

        assertThat(notificationDelta(before)).allSatisfy((type, delta) -> assertThat(delta).as(type).isZero());
    }

    @Test
    void testDeliveredMessagesCountedPerRecipient() throws Exception {
        registerUser("987654321", "secondUser");
        // Send for real, only the Telegram API call is stubbed
        doCallRealMethod().when(telegramService).sendPhotoMessage(any(), any(), any());
        doReturn(new Message()).when(telegramService).execute(any(SendPhoto.class));
        // One notification: a returns after cancel
        seed(EVENTS_DIR + "a_canceled-b-c-seed.json");
        givenPage(EVENTS_DIR + "a-b-c.html");
        double photoOkBefore = telegramSends("photo", "ok");

        processor.process();

        assertThat(telegramSends("photo", "ok")).isEqualTo(photoOkBefore + 2);
        verify(telegramService, times(2)).execute(any(SendPhoto.class));
    }

    @Test
    void testCalendarExportCountedOnlyWhenWritten() throws IOException {
        givenPage(EVENTS_DIR + "a-b-c.html");
        double exportOkBefore = calendarOperations("export", "ok");
        double exportErrorBefore = calendarOperations("export", "error");

        processor.process();

        assertThat(calendarOperations("export", "ok")).isEqualTo(exportOkBefore + 1);

        // Nothing saved, the file is present
        CLOCK.set(NOW.plus(Duration.ofMinutes(1)));
        processor.process();

        assertThat(calendarOperations("export", "ok")).isEqualTo(exportOkBefore + 1);
        assertThat(calendarOperations("export", "error")).isEqualTo(exportErrorBefore);
    }

    @Test
    void testCalendarPublishCountedByOutcome() throws IOException {
        givenPage(EVENTS_DIR + "a-b-c.html");
        double okBefore = calendarOperations("publish", "ok");
        double errorBefore = calendarOperations("publish", "error");

        // Publishing is disabled in tests: skipped
        processor.process();

        assertThat(calendarOperations("publish", "ok")).isEqualTo(okBefore);
        assertThat(calendarOperations("publish", "error")).isEqualTo(errorBefore);

        doReturn(PublishOutcome.FAILED).when(calendarPublisher).publish();
        processor.process();

        assertThat(calendarOperations("publish", "error")).isEqualTo(errorBefore + 1);

        doReturn(PublishOutcome.PUBLISHED).when(calendarPublisher).publish();
        processor.process();

        assertThat(calendarOperations("publish", "ok")).isEqualTo(okBefore + 1);
    }

    private double runs(String result) {
        return meterRegistry.get(BotMetrics.SOURCE_RUN)
                .tags("source", SgCalendarConfig.SITE_KEY, "result", result)
                .timer().count();
    }

    private Double sourceGauge(String name) {
        Gauge gauge = meterRegistry.find(name).tag("source", SgCalendarConfig.SITE_KEY).gauge();
        return gauge != null ? gauge.value() : null;
    }

    private Map<String, Double> notifications() {
        return meterRegistry.find(BotMetrics.NOTIFICATIONS).tag("source", SgCalendarConfig.SITE_KEY).counters().stream()
                .collect(Collectors.toMap(c -> c.getId().getTag("type"), c -> c.count()));
    }

    private Map<String, Double> notificationDelta(Map<String, Double> before) {
        return notifications().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue() - before.getOrDefault(e.getKey(), 0.0)));
    }

    private double telegramSends(String kind, String result) {
        return meterRegistry.get(BotMetrics.TELEGRAM_SENDS).tags("kind", kind, "result", result).counter().count();
    }

    private double calendarOperations(String operation, String result) {
        return meterRegistry.get(BotMetrics.CALENDAR_OPERATIONS)
                .tags("source", SgCalendarConfig.SITE_KEY, "operation", operation, "result", result)
                .counter().count();
    }

    private static SgEventEntry storedEvent(String id, EventStatus status, Instant date, Instant startedAt) {
        return SgEventEntry.builder()
                .id(id)
                .status(status)
                .name("Event " + id)
                .date(date)
                .startedAt(startedAt)
                .endedAt(startedAt != null ? startedAt.plus(Duration.ofHours(2)) : null)
                .version(0L)
                .build();
    }

    private void seed(String seedPath) throws IOException {
        // Insert keeps the seed's version
        mongoTemplate.insertAll(TestUtils.readJsonListFile(seedPath, mapper, SgEventEntry.class));
    }

    private static List<String> calendarUids() throws IOException {
        return Pattern.compile("UID:(\\d+)@stopgame\\.sched-alert-bot")
                .matcher(Files.readString(ICS_FILE, StandardCharsets.UTF_8))
                .results()
                .map(r -> r.group(1))
                .toList();
    }

    private static String calendarEntry(String id) throws IOException {
        return Arrays.stream(Files.readString(ICS_FILE, StandardCharsets.UTF_8).split("BEGIN:VEVENT"))
                .filter(block -> block.contains("UID:" + id + "@"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No calendar entry for " + id));
    }

    private static void deleteCalendar() {
        try {
            Files.deleteIfExists(ICS_FILE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("sg-ics");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void registerUser(String id, String username) {
        userRepo.save(TelegramUser.builder()
                .id(id)
                .username(username)
                .targetChatId(id)
                .build());
    }

    private void givenPage(String htmlPath) throws IOException {
        givenPage(htmlPath, doc -> {
        });
    }

    private void givenPage(String htmlPath, Consumer<Document> edit) throws IOException {
        Document doc = Jsoup.parse(Path.of(htmlPath).toFile(), "UTF-8");
        edit.accept(doc);
        doReturn(doc).when(scraper).parseDocument(any());
    }

    /**
     * Messages sent since the last {@code reset} / {@code clearInvocations} of the Telegram service
     */
    private List<MessageWrapper> sentMessages() {
        ArgumentCaptor<String> chatIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> imageUrlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(telegramService, atLeast(0))
                .sendPhotoMessage(chatIdCaptor.capture(), imageUrlCaptor.capture(), messageCaptor.capture());

        List<String> actualChatIds = chatIdCaptor.getAllValues();
        List<String> actualImageUrls = imageUrlCaptor.getAllValues();
        List<String> actualMessages = messageCaptor.getAllValues();
        List<MessageWrapper> actualMsgs = new ArrayList<>();
        for (int i = 0; i < actualChatIds.size(); i++) {
            actualMsgs.add(new MessageWrapper(actualChatIds.get(i), actualImageUrls.get(i), actualMessages.get(i)));
        }
        return actualMsgs;
    }

    //TODO Добавить кейсы:

    //10. Ошибка парсинга/некорректный HTML
    //Проверка устойчивости к ошибкам парсинга.

    //11. Удаление картинки

    @AllArgsConstructor
    enum InputSource {
        NO_EVENTS(
                "No events on the site, empty database, no messages should be sent",
                null,
                "src/test/resources/web/stopgame/events/no-events.html",
                null,
                null),
        NEW_SCHEDULED_EVENTS(
                "Three events are present on the site, the database is empty, all events should be added and messages sent",
                null,
                "src/test/resources/web/stopgame/events/a-b-c.html",
                "src/test/resources/web/stopgame/events/a-b-c-db-expected.json",
                "src/test/resources/web/stopgame/events/a-b-c-msg.json"),
        NEW_LIVE_AND_SCHEDULED_EVENTS(
                "A new live event and two regular events appear on the site, the database is empty. All should be added and messages sent",
                null,
                "src/test/resources/web/stopgame/events/a_live-b-c.html",
                "src/test/resources/web/stopgame/events/a_live-b-c-db-expected.json",
                "src/test/resources/web/stopgame/events/a_live-b-c-msg.json"),
        NO_CHANGES(
                "No changes between the site and the database, no messages should be sent",
                "src/test/resources/web/stopgame/events/a_live-b-c-seed.json",
                "src/test/resources/web/stopgame/events/a_live-b-c.html",
                "src/test/resources/web/stopgame/events/a_live-b-c-seed.json",
                null),
        CANCELED_EVENT(
                "A canceled event exists in the database, but not on the site. The database should be updated and a cancellation message sent",
                "src/test/resources/web/stopgame/events/a-b-c-seed.json",
                "src/test/resources/web/stopgame/events/b.html",
                "src/test/resources/web/stopgame/events/a_canceled-b-c_canceled-db-expected.json",
                "src/test/resources/web/stopgame/events/a_canceled-c_canceled-msg.json"),
        CHANGED_EVENTS(
                "Two events in the database are present on the site with updated data (date and description changed). The database should be updated, and notifications about the changes should be sent",
                "src/test/resources/web/stopgame/events/a-b-c-seed.json",
                "src/test/resources/web/stopgame/events/a-b_new_date-c_new_desc.html",
                "src/test/resources/web/stopgame/events/a-b_new_date-c_new_desc-db-expected.json",
                "src/test/resources/web/stopgame/events/b_new_date-c_new_desc-msg.json"),
        PARTICIPANTS_CHANGED(
                "An event in the database is on the site and only its participants changed. The database should be updated and an update message with the participants change sent",
                "src/test/resources/web/stopgame/events/a-b_old_participants-c-seed.json",
                "src/test/resources/web/stopgame/events/a-b-c.html",
                "src/test/resources/web/stopgame/events/a-b_updated-c-db-expected.json",
                "src/test/resources/web/stopgame/events/b_old_participants-msg.json"),
        POSTER_URL_QUERY_CHANGED(
                "An event in the database is on the site and only the query string of its poster URL changed. The database should be updated with the new URL and no message sent",
                "src/test/resources/web/stopgame/events/a-b_old_poster_query-c-seed.json",
                "src/test/resources/web/stopgame/events/a-b-c.html",
                "src/test/resources/web/stopgame/events/a-b_updated-c-db-expected.json",
                null),
        POSTER_REPLACED(
                "An event in the database is on the site and its poster URL has a new path. The database should be updated and an update message with a new poster sent",
                "src/test/resources/web/stopgame/events/a-b_old_poster-c-seed.json",
                "src/test/resources/web/stopgame/events/a-b-c.html",
                "src/test/resources/web/stopgame/events/a-b_updated-c-db-expected.json",
                "src/test/resources/web/stopgame/events/b_old_poster-msg.json"),
        B_FINISHED(
                "A LIVE event disappears from the site. It should become FINISHED with its date kept and endedAt set, and no message should be sent",
                "src/test/resources/web/stopgame/events/a_live-b-c-seed.json",
                "src/test/resources/web/stopgame/events/b-c.html",
                "src/test/resources/web/stopgame/events/a_finished-b-c-db-expected.json",
                null),
        CANCELED_EVENT_RETURNS(
                "A CANCELED event is on the site again, not live and unchanged. It should become SCHEDULED and a return message with the card sent",
                "src/test/resources/web/stopgame/events/a_canceled-b-c-seed.json",
                "src/test/resources/web/stopgame/events/a-b-c.html",
                "src/test/resources/web/stopgame/events/a_canceled_returned-b-c-db-expected.json",
                "src/test/resources/web/stopgame/events/a_canceled_returned-msg.json"),
        FINISHED_EVENT_RETURNS_WITH_NEW_DATE(
                "A FINISHED event is on the site again with a new date. It should become SCHEDULED with the new date, keep its stream timing, and a return message with the date change sent",
                "src/test/resources/web/stopgame/events/a_finished_old_date-b-c-seed.json",
                "src/test/resources/web/stopgame/events/a-b-c.html",
                "src/test/resources/web/stopgame/events/a_finished_returned_new_date-b-c-db-expected.json",
                "src/test/resources/web/stopgame/events/a_finished_returned_new_date-msg.json"),
        CANCELED_EVENT_RETURNS_LIVE(
                "A CANCELED event is on the site again and live. It should become LIVE with its date kept and startedAt set, and a live message sent",
                "src/test/resources/web/stopgame/events/a_canceled-b-c-seed.json",
                "src/test/resources/web/stopgame/events/a_live-b-c.html",
                "src/test/resources/web/stopgame/events/a_canceled_returned_live-b-c-db-expected.json",
                "src/test/resources/web/stopgame/events/a_canceled_returned_live-msg.json"),
        PAST_SCHEDULED_EVENT_DISAPPEARS(
                "A SCHEDULED event with a past date disappears from the site. It should become FINISHED without stream timing, and no message should be sent",
                "src/test/resources/web/stopgame/events/a_past_date-b-c-seed.json",
                "src/test/resources/web/stopgame/events/b-c.html",
                "src/test/resources/web/stopgame/events/a_past_date_finished-b-c-db-expected.json",
                null),
        MASS_CHANGES(
                "In one run a LIVE event disappears, an event changes, a new event appears and a scheduled event is canceled. Each gets its own message, the finished one gets none",
                "src/test/resources/web/stopgame/events/a_live-b_old_desc-d-seed.json",
                "src/test/resources/web/stopgame/events/b-c.html",
                "src/test/resources/web/stopgame/events/a_finished-b-c-d_canceled-db-expected.json",
                "src/test/resources/web/stopgame/events/b_new_desc-c-d_canceled-msg.json")
        ;

        private final String description;
        private final String dbSeedPath;
        private final String actualHtmlPath;
        private final String expectedDbPath;
        private final String expectedMessagesPath;

        @Override
        public String toString() {
            return name() + " - " + description;
        }
    }

    public record MessageWrapper(String chatId, String imageUrl, String message) {
    }
}