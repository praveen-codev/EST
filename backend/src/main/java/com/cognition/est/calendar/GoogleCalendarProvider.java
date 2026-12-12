package com.cognition.est.calendar;

import com.cognition.est.app.config.EstProperties;
import com.cognition.est.app.crypto.TokenCrypto;
import com.cognition.est.domain.model.Attendee;
import com.cognition.est.domain.model.Member;
import com.cognition.est.domain.repo.IdentityRepository;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.DateTime;
import com.google.api.services.calendar.Calendar;
import com.google.api.services.calendar.model.Event;
import com.google.api.services.calendar.model.EventAttendee;
import com.google.api.services.calendar.model.Events;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.UserCredentials;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Google Calendar v3 with a rolling window and expanded recurrences. A fixed incremental cursor
 * would not discover unchanged events entering the window as time passes.
 */
@Component
@ConditionalOnProperty(
        prefix = "est.google",
        name = "mock",
        havingValue = "false",
        matchIfMissing = true)
public class GoogleCalendarProvider implements CalendarProvider {
    private static final Duration LOOKBACK = Duration.ofDays(30);
    private static final Duration LOOKAHEAD = Duration.ofDays(60);
    private static final String FIELDS =
            "nextPageToken,timeZone,items(id,recurringEventId,summary,description,location,"
                    + "hangoutLink,conferenceData(entryPoints(uri)),start,end,organizer(email),"
                    + "attendees(email,displayName,responseStatus,organizer),etag,status)";

    private final EstProperties props;
    private final IdentityRepository identities;
    private final TokenCrypto crypto;

    public GoogleCalendarProvider(
            EstProperties props, IdentityRepository identities, TokenCrypto crypto) {
        this.props = props;
        this.identities = identities;
        this.crypto = crypto;
    }

    @Override
    public String name() {
        return "google";
    }

    @Override
    public Page fetch(IdentityRef identity, Member owner, Instant now)
            throws CalendarAccessException {
        var enc =
                identities
                        .refreshToken(identity.id())
                        .orElseThrow(
                                () ->
                                        new CalendarAccessException(
                                                "No refresh token stored for this calendar; re-link it.",
                                                true,
                                                null));
        String refreshToken;
        try {
            refreshToken = crypto.decrypt(new TokenCrypto.Encrypted(enc.ciphertext(), enc.iv()));
        } catch (IllegalStateException e) {
            throw new CalendarAccessException(
                    "Stored calendar credential could not be decrypted; check EST_CRYPTO_KEY or"
                            + " re-link this calendar.",
                    false,
                    e);
        }
        Calendar calendar;
        try {
            UserCredentials creds =
                    UserCredentials.newBuilder()
                            .setClientId(props.google().clientId())
                            .setClientSecret(props.google().clientSecret())
                            .setRefreshToken(refreshToken)
                            .build();
            HttpRequestInitializer init = new HttpCredentialsAdapter(creds);
            calendar =
                    new Calendar.Builder(
                                    GoogleNetHttpTransport.newTrustedTransport(),
                                    GsonFactory.getDefaultInstance(),
                                    init)
                            .setApplicationName("Enablement Session Tracker")
                            .build();
        } catch (Exception e) {
            throw new CalendarAccessException("Could not build Google Calendar client", false, e);
        }
        try {
            return list(calendar, now);
        } catch (GoogleJsonResponseException e) {
            boolean reauth =
                    e.getStatusCode() == 401
                            || (e.getDetails() != null
                                    && e.getDetails().getMessage() != null
                                    && e.getDetails().getMessage().contains("invalid_grant"));
            throw new CalendarAccessException(
                    "Google Calendar error " + e.getStatusCode(), reauth, e);
        } catch (IOException e) {
            boolean reauth = e.getMessage() != null && e.getMessage().contains("invalid_grant");
            throw new CalendarAccessException(
                    reauth
                            ? "Google access was revoked; re-link this calendar."
                            : "Google Calendar request failed",
                    reauth,
                    e);
        }
    }

    static Page list(Calendar calendar, Instant now) throws IOException {
        Instant from = now.minus(LOOKBACK).truncatedTo(ChronoUnit.SECONDS);
        Instant until = now.plus(LOOKAHEAD).truncatedTo(ChronoUnit.SECONDS);
        List<ProviderEvent> out = new ArrayList<>();
        String pageToken = null;
        do {
            Calendar.Events.List req =
                    calendar.events()
                            .list("primary")
                            .setFields(FIELDS)
                            .setMaxResults(250)
                            .setPageToken(pageToken)
                            .setShowDeleted(true)
                            .setSingleEvents(true)
                            .setTimeMin(new DateTime(from.toEpochMilli()))
                            .setTimeMax(new DateTime(until.toEpochMilli()));
            Events page = req.execute();
            for (Event e : page.getItems() == null ? List.<Event>of() : page.getItems()) {
                ProviderEvent pe = map(e, page.getTimeZone());
                if (pe != null) out.add(pe);
            }
            pageToken = page.getNextPageToken();
        } while (pageToken != null);
        return new Page(out, null, new Window(from, until));
    }

    static ProviderEvent map(Event e, String calendarTz) {
        Instant start = when(e.getStart());
        Instant end = when(e.getEnd());
        if (start == null || end == null)
            return null; // deleted instances without times carry nothing we can use
        List<Attendee> attendees = new ArrayList<>();
        for (EventAttendee a :
                e.getAttendees() == null ? List.<EventAttendee>of() : e.getAttendees()) {
            if (a.getEmail() == null) continue;
            attendees.add(
                    new Attendee(
                            a.getEmail(),
                            a.getDisplayName(),
                            a.getResponseStatus(),
                            Boolean.TRUE.equals(a.getOrganizer())));
        }
        String conferencing = e.getHangoutLink();
        if (conferencing == null
                && e.getConferenceData() != null
                && e.getConferenceData().getEntryPoints() != null
                && !e.getConferenceData().getEntryPoints().isEmpty()) {
            conferencing = e.getConferenceData().getEntryPoints().getFirst().getUri();
        }
        String tz =
                e.getStart() != null && e.getStart().getTimeZone() != null
                        ? e.getStart().getTimeZone()
                        : (calendarTz == null ? "UTC" : calendarTz);
        return new ProviderEvent(
                e.getId(),
                e.getRecurringEventId(),
                e.getSummary() == null ? "" : e.getSummary(),
                e.getDescription() == null ? "" : e.getDescription(),
                e.getLocation(),
                conferencing,
                start,
                end,
                tz,
                e.getOrganizer() == null ? null : e.getOrganizer().getEmail(),
                attendees,
                e.getEtag(),
                "cancelled".equals(e.getStatus()) ? "cancelled" : "confirmed",
                null);
    }

    private static Instant when(com.google.api.services.calendar.model.EventDateTime dt) {
        if (dt == null) return null;
        if (dt.getDateTime() != null) return Instant.ofEpochMilli(dt.getDateTime().getValue());
        if (dt.getDate() != null) return Instant.ofEpochMilli(dt.getDate().getValue());
        return null;
    }
}
