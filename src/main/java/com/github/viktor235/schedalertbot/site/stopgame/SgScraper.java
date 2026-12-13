package com.github.viktor235.schedalertbot.site.stopgame;

import com.github.viktor235.schedalertbot.site.stopgame.model.SgEventWeb;
import com.github.viktor235.schedalertbot.web.BrokenPageException;
import com.github.viktor235.schedalertbot.web.ScraperException;
import com.github.viktor235.schedalertbot.web.XpathScraper;
import org.jsoup.nodes.Element;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.List;
import java.util.Locale;

@Service
public class SgScraper {

    private final XpathScraper scraper;
    private final Clock clock;

    @Value("${site.stopgame.scraper.url}")
    private String url;
    @Value("${site.stopgame.scraper.selector.event}")
    private String eventSelector;
    @Value("${site.stopgame.scraper.selector.empty}")
    private String emptySelector;
    @Value("${site.stopgame.scraper.selector.id}")
    private String idSelector; //todo try xpath for attribute
    @Value("${site.stopgame.scraper.selector.name}")
    private String nameSelector;
    @Value("${site.stopgame.scraper.selector.date}")
    private String dateSelector;
    @Value("${site.stopgame.scraper.selector.time}")
    private String timeSelector;
    @Value("${site.stopgame.scraper.selector.description}")
    private String descriptionSelector;
    @Value("${site.stopgame.scraper.selector.participants}")
    private String participantsSelector;
    @Value("${site.stopgame.scraper.selector.imageUrl}")
    private String imageUrlSelector;

    private final Locale ruLocale = Locale.forLanguageTag("ru-RU");
    private final ZoneId zone = ZoneId.of("Europe/Moscow");
    private final DateTimeFormatter dateTimeFormatter;

    public SgScraper(XpathScraper scraper, Clock clock) {
        this.scraper = scraper;
        this.clock = clock;
        this.dateTimeFormatter = new DateTimeFormatterBuilder()
                .appendPattern("d MMMM/H.mm")
                .parseDefaulting(ChronoField.YEAR, LocalDateTime.now(clock.withZone(zone)).getYear())
                .toFormatter(ruLocale);
    }

    /**
     * Scrapes all events from the schedule page.
     *
     * @return the events in page order; empty only if the page shows the empty-schedule marker
     * @throws BrokenPageException if the page is broken: no events and no empty-schedule marker,
     *                             or an event without a required field or with an unparseable date
     * @throws ScraperException    if the page cannot be fetched
     *                             or an XPath cannot be evaluated
     */
    public List<SgEventWeb> parse() {
        return scraper.parseList(url, eventSelector, emptySelector).stream()
                .map(this::parseStreamElement)
                .toList();
    }

    SgEventWeb parseStreamElement(Element el) {
        boolean nowLive = "в эфире".equals(scraper.getString(el, dateSelector).trim().toLowerCase(ruLocale));
        return SgEventWeb.builder()
                .id(scraper.getRequiredString(el, idSelector))
                .name(scraper.getRequiredString(el, nameSelector))
                .date(nowLive ? null : extractDate(el))
                .description(scraper.getString(el, descriptionSelector))
                .participants(scraper.getStrings(el, participantsSelector))
                .nowLive(nowLive)
                .imageUrl(scraper.getString(el, imageUrlSelector))
                .build();
    }

    /**
     * Extracts the date and time from the given HTML element, determines the correct year,
     * and returns the result as an {@link Instant}.
     * <p>
     * Parses the date and time from {@code el} using the configured selectors. Since the year
     * is not provided, it adjusts the parsed date to the current year or the next year if the
     * date is more than 2 months in the past.
     * </p>
     *
     * @param el the HTML element containing date without year and time
     * @return the extracted date and time as an {@link Instant}
     * @throws BrokenPageException if the date or time cannot be parsed
     */
    Instant extractDate(Element el) {
        LocalDateTime now = LocalDateTime.now(clock.withZone(zone));
        String dateTime = scraper.getString(el, dateSelector) + "/" + scraper.getString(el, timeSelector);
        LocalDateTime eventDate;
        try {
            eventDate = LocalDateTime.parse(dateTime, dateTimeFormatter);
        } catch (DateTimeParseException e) {
            throw new BrokenPageException("Cannot parse event date '%s': %s".formatted(dateTime, e.getMessage()), e);
        }

        // Calc correct year
        eventDate = eventDate.withYear(now.getYear());
        if (eventDate.isBefore(now.minusMonths(2))) {
            eventDate = eventDate.plusYears(1);
        }
        return eventDate.atZone(zone).toInstant();
    }
}
