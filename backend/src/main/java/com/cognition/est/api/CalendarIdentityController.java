package com.cognition.est.api;

import com.cognition.est.app.config.EstProperties;
import com.cognition.est.app.security.Principal;
import com.cognition.est.calendar.CalendarProvider;
import com.cognition.est.calendar.IdentityService;
import com.cognition.est.calendar.SyncService;
import com.cognition.est.domain.model.Identity;
import com.cognition.est.domain.repo.IdentityRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/calendar/identities")
@Tag(name = "Calendar")
public class CalendarIdentityController {
    private static final Logger log = LoggerFactory.getLogger(CalendarIdentityController.class);
    private static final String LINK_STATE = "est_calendar_link_state";
    private static final String CALLBACK_PATH = "/api/v1/calendar/identities/link/callback";

    private final IdentityService service;
    private final IdentityRepository identities;
    private final SyncService sync;
    private final EstProperties props;

    public CalendarIdentityController(
            IdentityService service,
            IdentityRepository identities,
            SyncService sync,
            EstProperties props) {
        this.service = service;
        this.identities = identities;
        this.sync = sync;
        this.props = props;
    }

    @GetMapping
    @Operation(summary = "Google accounts linked by the caller (no token material)")
    public List<Identity> list() {
        Principal p = Principal.current();
        return service.list(p.orgId(), p.memberId());
    }

    @PostMapping("/link/start")
    @Operation(
            summary =
                    "Begin linking another Google account (authorization code + PKCE, offline access)")
    public ResponseEntity<Map<String, String>> start() {
        requireDirectSync();
        Principal p = Principal.current();
        var link = service.startLink(p.orgId(), p.memberId(), Instant.now());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(
                        HttpHeaders.SET_COOKIE,
                        stateCookie(link.state(), IdentityService.STATE_TTL.toSeconds()))
                .body(Map.of("authorizationUrl", link.authorizationUrl()));
    }

    @GetMapping("/link/callback")
    @Operation(
            summary =
                    "Google redirects here; the browser is sent back to the web app's settings page")
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,
            @CookieValue(name = LINK_STATE, required = false) String browserState) {
        String web = props.webOrigins().getFirst() + "/settings/calendars";
        if (!props.calendarSyncEnabled()) {
            return redirect(
                    web + "?error=" + enc("Calendar linking is managed by production in sandbox."),
                    false);
        }
        if (state == null || !state.equals(browserState))
            return redirect(web + "?error=" + enc("Start Google Calendar linking again."), false);
        if (error != null)
            return redirect(web + "?error=" + enc("Google Calendar access was not granted."), true);
        try {
            IdentityService.LinkResult r = service.completeLink(code, state, Instant.now());
            // First import right away so the user sees events without waiting for an offline job.
            String initialImport =
                    identities
                            .findById(r.orgId(), r.memberId(), r.identityId())
                            .flatMap(
                                    idn ->
                                            sync.syncIdentity(
                                                    r.orgId(), idn, "initial", Instant.now()))
                            .filter(run -> "ok".equals(run.status()))
                            .map(run -> "&initialImport=" + run.eventsNew())
                            .orElse("");
            return redirect(web + "?linked=" + enc(r.identityId()) + initialImport, true);
        } catch (IllegalArgumentException | CalendarProvider.CalendarAccessException e) {
            log.info("calendar link failed: {}", e.getClass().getSimpleName());
            return redirect(
                    web + "?error=" + enc("Google Calendar linking failed. Try again."), true);
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Unlink: revoke at Google, wipe the token, keep imported evidence")
    public void unlink(@PathVariable String id) {
        requireDirectSync();
        Principal p = Principal.current();
        service.unlink(p.orgId(), p.memberId(), id, Instant.now());
    }

    private void requireDirectSync() {
        if (!props.calendarSyncEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Calendar linking and direct sync are disabled in sandbox.");
        }
    }

    private String stateCookie(String value, long maxAge) {
        return ResponseCookie.from(LINK_STATE, value)
                .path(CALLBACK_PATH)
                .httpOnly(true)
                .secure(props.jwt().cookieSecure())
                .sameSite("Lax")
                .maxAge(maxAge)
                .build()
                .toString();
    }

    private ResponseEntity<Void> redirect(String url, boolean clearState) {
        var response =
                ResponseEntity.status(HttpStatus.FOUND)
                        .location(URI.create(url))
                        .cacheControl(CacheControl.noStore())
                        .header("Referrer-Policy", "no-referrer");
        if (clearState) response.header(HttpHeaders.SET_COOKIE, stateCookie("", 0));
        return response.build();
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
