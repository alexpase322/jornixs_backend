package com.apv.chronotrack.config;


import com.apv.chronotrack.models.User;
import com.apv.chronotrack.platform.ViewAsService;
import com.apv.chronotrack.service.CompanyAccess;
import com.apv.chronotrack.utils.JsonError;
import com.apv.chronotrack.utils.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.function.Function;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final UserDetailsService userDetailsService;
    private final CompanyAccess companyAccess;
    private final ViewAsService viewAsService;

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        final String authHeader = request.getHeader("Authorization");
        final String jwt;
        final String userEmail;
        boolean readOnly = false;

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        jwt = authHeader.substring(7);
        try {
            userEmail = jwtService.extractUsername(jwt);

            if (userEmail != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                UserDetails userDetails = this.userDetailsService.loadUserByUsername(userEmail);
                if (jwtService.isTokenValid(jwt, userDetails) && userDetails.isEnabled()
                        && canUse(jwtService.extractClaim(jwt, Function.identity()), userDetails, request)) {
                    readOnly = ViewAsService.isViewing(request);
                    UsernamePasswordAuthenticationToken authToken = new UsernamePasswordAuthenticationToken(
                            userDetails,
                            null,
                            userDetails.getAuthorities()
                    );
                    authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(authToken);
                }
            }
        } catch (JwtException | IllegalArgumentException | UsernameNotFoundException e) {
            // Bad, expired or unknown token: the request goes on without a user
        }
        // The platform owner looking at a company: only its administrator's read screens
        if (readOnly && !ViewAsService.permits(request)) {
            SecurityContextHolder.clearContext();
            JsonError.write(response, ViewAsService.readOnly());
            return;
        }
        filterChain.doFilter(request, response);
    }

    /** Notes on the request what the rest of it must know: it is a view, or the company is suspended. */
    private boolean canUse(Claims claims, UserDetails userDetails, HttpServletRequest request) {
        if (ViewAsService.isViewToken(claims)) {
            return viewAsService.start(claims, userDetails, request); // suspended companies can be viewed too
        }
        // The e-mail is of somebody else now
        if (claims.get(JwtService.USER_ID_CLAIM) instanceof Number id
                && !(userDetails instanceof User user && user.getId() != null && user.getId() == id.longValue())) {
            return false;
        }
        if (companyAccess.isRefused(userDetails)) {
            CompanyAccess.markSuspended(request);
            return false;
        }
        return true;
    }
}
