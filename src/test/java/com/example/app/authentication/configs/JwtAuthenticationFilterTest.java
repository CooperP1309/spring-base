package com.example.app.authentication.configs;

import com.example.app.authentication.services.JwtService;

import io.jsonwebtoken.security.SignatureException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.servlet.HandlerExceptionResolver;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/*  These tests call the PUBLIC doFilter() (inherited from OncePerRequestFilter)
 *  rather than doFilterInternal() directly. That way they exercise the real
 *  path the filter chain takes: doFilter() -> shouldNotFilter() -> maybe
 *  doFilterInternal(). Calling doFilterInternal() directly would skip
 *  shouldNotFilter() entirely and test nothing about the bypass.
 *
 *  Every request carries a forged jwt cookie, so "did the jwt get parsed?"
 *  is visible as either jwtService being touched or not.
 */
@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest
{
    private static final String FORGED_JWT = "forged.jwt.value";

    @Mock
    private JwtService jwtService;

    @Mock
    private UserDetailsService userDetailsService;

    @Mock
    private HandlerExceptionResolver handlerExceptionResolver;

    @Mock
    private FilterChain filterChain;

    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp()
    {
        filter = new JwtAuthenticationFilter(jwtService, userDetailsService, handlerExceptionResolver);
    }

    @AfterEach
    void tearDown()
    {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest requestWithForgedJwt(String path)
    {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);

        // shouldNotFilter() matches on the servlet path, which MockHttpServletRequest
        // leaves empty unless set (a real container fills it in from the URL).
        request.setServletPath(path);
        request.setCookies(new Cookie(JwtCookie.NAME, FORGED_JWT));

        return request;
    }

    /*  JWT BYPASS: exempt endpoints never parse the jwt
     *  and are passed straight down the chain.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "/landing-page",
        "/auth/login",
        "/auth/login-page",
        "/auth/register",
        "/auth/register-page",
        "/auth/forgot-password",
        "/auth/verify/some-secret",
        "/auth/reset-password/some-secret",
        // "**" matches ZERO or more segments, so the bare prefix is exempt too.
        // Spring Security's permitAll() matcher treats it the same way.
        "/auth/verify",
        "/css/site.css",
        "/js/app.js",
        "/images/logo.png",
        "/favicon.ico"
    })
    void exemptEndpoint_withForgedJwt_skipsJwtParsingAndProceeds(String path) throws Exception
    {
        MockHttpServletRequest request = requestWithForgedJwt(path);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verifyNoInteractions(jwtService, userDetailsService, handlerExceptionResolver);
        verify(filterChain).doFilter(request, response);
    }

    /*  NON-EXEMPT: the jwt is still checked, and an invalid one is handed to
     *  the exception resolver (-> GlobalExceptionHandler redirect) instead of
     *  continuing down the chain.
     *
     *  "/" is the important one: HomeController needs the authenticated user
     *  there, so it must never be added to the exempt list.
     *
     *  The others guard against over-matching, e.g. "/auth/login" must not
     *  also exempt "/auth/login/anything" or "/auth/loginX".
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "/",
        "/home-page",
        "/admin/users",
        "/auth/loginX",
        "/auth/login/extra",
        "/landing-page-other"
    })
    void nonExemptEndpoint_withForgedJwt_isStillValidatedAndRejected(String path) throws Exception
    {
        MockHttpServletRequest request = requestWithForgedJwt(path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        SignatureException signatureException = new SignatureException("JWT signature does not match");

        when(jwtService.extractUsername(FORGED_JWT)).thenThrow(signatureException);

        filter.doFilter(request, response, filterChain);

        verify(jwtService).extractUsername(FORGED_JWT);
        verify(handlerExceptionResolver).resolveException(eq(request), eq(response), any(), eq(signatureException));
        verify(filterChain, never()).doFilter(any(), any());
    }

    /*  Sanity check that the bypass isn't accidentally keyed off the cookie:
     *  with no jwt at all a protected path still just proceeds anonymously
     *  (Spring Security's authorisation rules then decide, not this filter).
     */
    @ParameterizedTest
    @ValueSource(strings = { "/", "/home-page" })
    void nonExemptEndpoint_withNoJwt_proceedsWithoutParsing(String path) throws Exception
    {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setServletPath(path);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(jwtService, never()).extractUsername(anyString());
        verify(filterChain).doFilter(request, response);
    }
}
