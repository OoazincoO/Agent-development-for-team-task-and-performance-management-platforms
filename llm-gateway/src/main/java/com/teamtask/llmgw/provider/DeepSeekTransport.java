package com.teamtask.llmgw.provider;

import java.net.URI;

public interface DeepSeekTransport {

    DeepSeekHttpResponse exchange(DeepSeekHttpRequest request);
}

record DeepSeekHttpRequest(String method, URI uri, String apiKey, String body) {
}

record DeepSeekHttpResponse(int status, String body) {
}