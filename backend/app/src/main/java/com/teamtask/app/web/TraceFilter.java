package com.teamtask.app.web;

import com.teamtask.common.web.ClientRequest;
import com.teamtask.common.web.TraceIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;
import java.util.UUID;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String traceId = resolve(request);
        MDC.put(TraceIds.MDC_KEY, traceId);
        ClientRequest.set(new ClientRequest.Info(request.getRemoteAddr(), userAgent(request), traceId));
        response.setHeader(TraceIds.HEADER, traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(TraceIds.MDC_KEY);
            ClientRequest.clear();
        }
    }

    private static String resolve(HttpServletRequest request) {
        String traceparent = request.getHeader("traceparent");
        if (traceparent != null) {
            String[] parts = traceparent.split("-");
            if (parts.length >= 4 && parts[1].matches("[0-9a-fA-F]{32}")) {
                return parts[1].toLowerCase(Locale.ROOT);
            }
        }
        String header = request.getHeader(TraceIds.HEADER);
        if (header != null && header.matches("[A-Za-z0-9-]{8,64}")) {
            return header;
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String userAgent(HttpServletRequest request) {
        String value = request.getHeader("User-Agent");
        if (value == null || value.isBlank()) {
            return null;
        }
        String cleaned = value.replaceAll("[\\p{Cntrl}]", "");
        return cleaned.length() <= 256 ? cleaned : cleaned.substring(0, 256);
    }
}
