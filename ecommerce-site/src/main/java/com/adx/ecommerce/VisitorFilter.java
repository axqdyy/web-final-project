package com.adx.ecommerce;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;

@Component
public class VisitorFilter extends OncePerRequestFilter {
    public static final String COOKIE_NAME = "ecosystem_visitor";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String visitorId = null;
        if (request.getCookies() != null) {
            visitorId = Arrays.stream(request.getCookies())
                    .filter(c -> COOKIE_NAME.equals(c.getName()))
                    .map(Cookie::getValue)
                    .findFirst().orElse(null);
        }
        if (visitorId == null || visitorId.isBlank()) {
            visitorId = UUID.randomUUID().toString();
            Cookie cookie = new Cookie(COOKIE_NAME, visitorId);
            cookie.setPath("/");
            cookie.setHttpOnly(true);
            cookie.setMaxAge(60 * 60 * 24 * 180);
            response.addCookie(cookie);
        }
        request.setAttribute(COOKIE_NAME, visitorId);
        filterChain.doFilter(request, response);
    }
}
