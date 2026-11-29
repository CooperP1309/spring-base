package com.example.app.authentication.configs;

import com.example.app.authentication.services.JwtService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.io.IOException;

@Component
/*  NOTE FOR FUTURE ME!
 *  
 *  If you didn't gather arleady, this class extends the request filter class
 *  and is able to intercept http requests because it was added to the security chain (WOW!)
 *  The OncePerRequestFilter has a function called "doFilter" which runs every time.
 *  When this runs, it will also run "shouldNotFilter()" which we have overridden below.
 *  This function returns a bool, which on true prevents the doInternalFilter from running. 
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final HandlerExceptionResolver handlerExceptionResolver;

    private final JwtService jwtService;
    private final UserDetailsService userDetailsService;

    public JwtAuthenticationFilter(
        JwtService jwtService,
        UserDetailsService userDetailsService,
        HandlerExceptionResolver handlerExceptionResolver
    ) {
        this.jwtService = jwtService;
        this.userDetailsService = userDetailsService;
        this.handlerExceptionResolver = handlerExceptionResolver;
    }

    @Override
    protected void doFilterInternal(
        @NonNull HttpServletRequest request,
        @NonNull HttpServletResponse response,
        @NonNull FilterChain filterChain
    ) throws ServletException, IOException {
        final String jwt = resolveToken(request);

        if (jwt == null) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            final String userEmail = jwtService.extractUsername(jwt);

            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

            if (userEmail != null && authentication == null) {
                UserDetails userDetails = this.userDetailsService.loadUserByUsername(userEmail);

                if (userDetails.isEnabled()
                        && userDetails.isAccountNonLocked()
                        && jwtService.isTokenValid(jwt, userDetails)) {
                    UsernamePasswordAuthenticationToken authToken = new UsernamePasswordAuthenticationToken(
                            userDetails,
                            null,
                            userDetails.getAuthorities()
                    );

                    authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(authToken);
                }
            }

            filterChain.doFilter(request, response);
        } catch (Exception exception) {
            handlerExceptionResolver.resolveException(request, response, null, exception);
        }
    }

    /*  NOTE FOR FUTURE ME!
     *  
     *  This function will run on every request. If the request path is apart of 
     *  the list of exempt paths, it will return true. (api from AntPathMatcher)
     *  
     *  When this function returns true, the filter class that this jwt auth filter class
     *  extends stops filtering and passes this request to the next filter in the chain.
     */
    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String path = request.getServletPath();

        for (String pattern : SecurityConfiguration.JWT_EXEMPT_ENDPOINTS) {
            if (PATH_MATCHER.match(pattern, path)) {
                return true;
            }
        }

        return false;
    }

    private String resolveToken(HttpServletRequest request) {

        // Cookie-only: an "Authorization: Bearer" path was previously
        // accepted here for hypothetical API clients, but nothing in this
        // app ever used it, and CsrfProtectionFilter treated its mere
        // presence (unvalidated) as grounds to skip CSRF checks entirely -
        // an easy, unused bypass. Removing it here removes the bypass at
        // its root instead of trying to patch the skip condition.
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (JwtCookie.NAME.equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
                    return cookie.getValue();
                }
            }
        }

        return null;
    }
}