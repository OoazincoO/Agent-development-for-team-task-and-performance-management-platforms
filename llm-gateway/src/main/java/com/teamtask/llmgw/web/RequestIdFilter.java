package com.teamtask.llmgw.web;

import com.teamtask.llmgw.config.Ulids;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class RequestIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String requestId = Ulids.next();
        request.setAttribute(CallerResolver.REQUEST_ID, requestId);
        response.setHeader("X-Gateway-Request-Id", requestId);
        filterChain.doFilter(request, response);
    }
}