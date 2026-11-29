package com.example.app.authentication.configs;

import com.example.app.authentication.services.JwtService;
import com.example.app.authentication.services.SecretGeneratorService;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.security.SignatureException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CsrfProtectionFilterTest
{
    @Mock
    private JwtService jwtService;

    @Mock
    private SecretGeneratorService secretGeneratorService;

    @Mock
    private AnonymousCsrfCookie anonymousCsrfCookie;

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    @Mock
    private FilterChain filterChain;

    private CsrfProtectionFilter filter;

    @BeforeEach
    void setUp()
    {
        filter = new CsrfProtectionFilter(jwtService, secretGeneratorService, anonymousCsrfCookie);
    }

    @Test
    void getRequest_withNoExistingAnonymousCookie_issuesOneAndStillProceeds() throws Exception
    {
        when(request.getMethod()).thenReturn("GET");
        when(request.getCookies()).thenReturn(null);
        when(secretGeneratorService.generateSecureSecret()).thenReturn("fresh-anon-token");
        when(anonymousCsrfCookie.create("fresh-anon-token"))
                .thenReturn(ResponseCookie.from(AnonymousCsrfCookie.NAME, "fresh-anon-token").build());

        filter.doFilterInternal(request, response, filterChain);

        verify(request).setAttribute(CsrfProtectionFilter.REQUEST_ATTRIBUTE, "fresh-anon-token");
        verify(response).addHeader(anyString(), anyString());
        verify(filterChain).doFilter(request, response);
        verify(response, never()).sendError(anyInt(), anyString());
    }

    @Test
    void postWithCookieAuth_whenSubmittedTokenMatchesJwtClaim_proceeds() throws Exception
    {
        when(request.getMethod()).thenReturn("POST");
        when(request.getCookies()).thenReturn(new Cookie[] { new Cookie(JwtCookie.NAME, "signed.jwt.value") });
        when(jwtService.extractCsrfToken("signed.jwt.value")).thenReturn("bound-csrf-token");
        when(request.getParameter("_csrf")).thenReturn("bound-csrf-token");

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(response, never()).sendError(anyInt(), anyString());
    }

    @Test
    void postWithCookieAuth_whenSubmittedTokenDoesNotMatchJwtClaim_isRejected() throws Exception
    {
        when(request.getMethod()).thenReturn("POST");
        when(request.getCookies()).thenReturn(new Cookie[] { new Cookie(JwtCookie.NAME, "signed.jwt.value") });
        when(jwtService.extractCsrfToken("signed.jwt.value")).thenReturn("bound-csrf-token");
        when(request.getParameter("_csrf")).thenReturn("attacker-guessed-token");

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        verify(response).sendError(eq(HttpServletResponse.SC_FORBIDDEN), anyString());
    }

    @Test
    void postWithNoCsrfCookieAndNoSubmittedToken_isRejected() throws Exception
    {
        when(request.getMethod()).thenReturn("POST");
        when(request.getCookies()).thenReturn(null);
        when(secretGeneratorService.generateSecureSecret()).thenReturn("brand-new-token");
        when(anonymousCsrfCookie.create("brand-new-token"))
                .thenReturn(ResponseCookie.from(AnonymousCsrfCookie.NAME, "brand-new-token").build());
        when(request.getParameter("_csrf")).thenReturn(null);

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        verify(response).sendError(eq(HttpServletResponse.SC_FORBIDDEN), anyString());
    }

    /*  INVALID JWT COOKIE HANDLING
     *
     *  JwtAuthenticationFilter skips public endpoints, so this filter can see
     *  an expired/forged/garbage jwt cookie that nobody has validated. It must
     *  fall back to the anonymous csrf token instead of throwing (-> 500).
     */

    @Test
    void postWithExpiredJwtCookie_fallsBackToAnonymousToken_andProceedsWhenItMatches() throws Exception
    {
        when(request.getMethod()).thenReturn("POST");
        when(request.getCookies()).thenReturn(new Cookie[] {
                new Cookie(JwtCookie.NAME, "expired.jwt.value"),
                new Cookie(AnonymousCsrfCookie.NAME, "anon-token")
        });
        when(jwtService.extractCsrfToken("expired.jwt.value"))
                .thenThrow(new ExpiredJwtException(null, null, "JWT expired"));
        when(request.getParameter("_csrf")).thenReturn("anon-token");

        filter.doFilterInternal(request, response, filterChain);

        verify(request).setAttribute(CsrfProtectionFilter.REQUEST_ATTRIBUTE, "anon-token");
        verify(filterChain).doFilter(request, response);
        verify(response, never()).sendError(anyInt(), anyString());
    }

    @Test
    void postWithForgedJwtCookie_fallsBackToAnonymousToken_andRejectsMismatch() throws Exception
    {
        when(request.getMethod()).thenReturn("POST");
        when(request.getCookies()).thenReturn(new Cookie[] {
                new Cookie(JwtCookie.NAME, "forged.jwt.value"),
                new Cookie(AnonymousCsrfCookie.NAME, "anon-token")
        });
        when(jwtService.extractCsrfToken("forged.jwt.value"))
                .thenThrow(new SignatureException("JWT signature does not match"));
        when(request.getParameter("_csrf")).thenReturn("token-from-forged-claim");

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        verify(response).sendError(eq(HttpServletResponse.SC_FORBIDDEN), anyString());
    }

    @Test
    void getWithMalformedJwtCookie_andNoAnonymousCookie_issuesFreshAnonymousToken() throws Exception
    {
        when(request.getMethod()).thenReturn("GET");
        when(request.getCookies()).thenReturn(new Cookie[] { new Cookie(JwtCookie.NAME, "not-a-jwt") });
        when(jwtService.extractCsrfToken("not-a-jwt"))
                .thenThrow(new MalformedJwtException("JWT strings must contain exactly 2 period characters"));
        when(secretGeneratorService.generateSecureSecret()).thenReturn("fresh-anon-token");
        when(anonymousCsrfCookie.create("fresh-anon-token"))
                .thenReturn(ResponseCookie.from(AnonymousCsrfCookie.NAME, "fresh-anon-token").build());

        filter.doFilterInternal(request, response, filterChain);

        verify(request).setAttribute(CsrfProtectionFilter.REQUEST_ATTRIBUTE, "fresh-anon-token");
        verify(response).addHeader(eq(HttpHeaders.SET_COOKIE), anyString());
        verify(filterChain).doFilter(request, response);
        verify(response, never()).sendError(anyInt(), anyString());
    }

    /*  Valid jwt with no csrf claim (e.g. a token minted before the claim
     *  existed) - extractCsrfToken() returns null rather than throwing.
     *  Should also fall back rather than compare against null.
     */
    @Test
    void postWithJwtMissingCsrfClaim_fallsBackToAnonymousToken() throws Exception
    {
        when(request.getMethod()).thenReturn("POST");
        when(request.getCookies()).thenReturn(new Cookie[] {
                new Cookie(JwtCookie.NAME, "old.jwt.value"),
                new Cookie(AnonymousCsrfCookie.NAME, "anon-token")
        });
        when(jwtService.extractCsrfToken("old.jwt.value")).thenReturn(null);
        when(request.getParameter("_csrf")).thenReturn("anon-token");

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(response, never()).sendError(anyInt(), anyString());
    }

    /*  Regression guard for the pentest finding: this filter must not grant
     *  any exemption based on an "Authorization" header. Presence of such a
     *  header is not consulted at all any more - JwtAuthenticationFilter is
     *  cookie-only - so a request with no matching csrf cookie/token is
     *  still rejected, and the header is never even read.
     */
    @Test
    void authorizationHeaderIsNeverConsulted_andDoesNotBypassValidation() throws Exception
    {
        when(request.getMethod()).thenReturn("POST");
        when(request.getCookies()).thenReturn(null);
        when(secretGeneratorService.generateSecureSecret()).thenReturn("brand-new-token");
        when(anonymousCsrfCookie.create("brand-new-token"))
                .thenReturn(ResponseCookie.from(AnonymousCsrfCookie.NAME, "brand-new-token").build());
        when(request.getParameter("_csrf")).thenReturn(null);

        filter.doFilterInternal(request, response, filterChain);

        verify(request, never()).getHeader(anyString());
        verify(filterChain, never()).doFilter(any(), any());
        verify(response).sendError(eq(HttpServletResponse.SC_FORBIDDEN), anyString());
    }
}
