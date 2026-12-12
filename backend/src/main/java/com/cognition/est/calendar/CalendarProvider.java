package com.cognition.est.calendar;

import com.cognition.est.domain.model.Member;
import java.time.Instant;
import java.util.List;

/** A calendar backend (Google, or the in-process mock in the local profile). */
public interface CalendarProvider {

    record Window(Instant from, Instant until) {}

    record Page(List<ProviderEvent> events, String nextSyncToken, Window completeWindow) {}

    /** Identity row needed to call the provider; tokens are decrypted by the implementation. */
    record IdentityRef(
            String id, String memberId, String email, String provider, String syncToken) {}

    String name();

    /**
     * Fetch all pages before returning. A non-null complete window allows reconciliation of
     * previously seen events that the provider no longer returns in that window.
     */
    Page fetch(IdentityRef identity, Member owner, Instant now) throws CalendarAccessException;

    class CalendarAccessException extends Exception {
        public final boolean needsReauth;

        public CalendarAccessException(String message, boolean needsReauth, Throwable cause) {
            super(message, cause);
            this.needsReauth = needsReauth;
        }
    }
}
