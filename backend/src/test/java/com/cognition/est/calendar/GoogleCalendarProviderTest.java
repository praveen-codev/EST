package com.cognition.est.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.api.client.util.DateTime;
import com.google.api.services.calendar.Calendar;
import com.google.api.services.calendar.model.Event;
import com.google.api.services.calendar.model.EventDateTime;
import com.google.api.services.calendar.model.Events;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class GoogleCalendarProviderTest {
    @Test
    void everyPageUsesTheSameMovingWindowAndNeverRetainsRawPayload() throws Exception {
        Instant now = Instant.parse("2026-05-01T09:00:00Z");
        Instant from = Instant.parse("2026-04-01T09:00:00Z");
        Instant until = Instant.parse("2026-06-30T09:00:00Z");
        var calendar = mock(Calendar.class);
        var events = mock(Calendar.Events.class);
        var first = mock(Calendar.Events.List.class, RETURNS_SELF);
        var second = mock(Calendar.Events.List.class, RETURNS_SELF);
        Event event =
                new Event()
                        .setId("id")
                        .setSummary("Sentinel title")
                        .setDescription("Sentinel private notes")
                        .setStart(new EventDateTime().setDateTime(new DateTime(now.toEpochMilli())))
                        .setEnd(
                                new EventDateTime()
                                        .setDateTime(
                                                new DateTime(now.plusSeconds(60).toEpochMilli())));
        when(calendar.events()).thenReturn(events);
        when(events.list("primary")).thenReturn(first, second);
        when(first.execute()).thenReturn(new Events().setNextPageToken("next"));
        when(second.execute()).thenReturn(new Events().setItems(List.of(event)));

        CalendarProvider.Page page = GoogleCalendarProvider.list(calendar, now);

        assertThat(page.completeWindow()).isEqualTo(new CalendarProvider.Window(from, until));
        assertThat(page.nextSyncToken()).isNull();
        assertThat(page.events())
                .singleElement()
                .satisfies(
                        e -> {
                            assertThat(e.description()).isEqualTo("Sentinel private notes");
                            assertThat(e.raw()).isNull();
                        });
        for (var request : List.of(first, second)) {
            verify(request).setFields(anyString());
            verify(request).setSingleEvents(true);
            verify(request).setShowDeleted(true);
            verify(request).setTimeMin(new DateTime(from.toEpochMilli()));
            verify(request).setTimeMax(new DateTime(until.toEpochMilli()));
        }
        verify(first).setPageToken(isNull());
        verify(second).setPageToken("next");
    }
}
