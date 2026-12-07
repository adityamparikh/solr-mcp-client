/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.solr.mcp.client.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.util.StringUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;
import java.util.Set;

/**
 * Cross-origin access for the REST API.
 *
 * <p>{@code X-AI-Conversation-Id} is the only carrier of the conversation, and a browser cannot read
 * a response header cross-origin unless the server names it in {@code Access-Control-Expose-Headers}.
 * Without that, a cross-origin UI silently sees no id and every request starts a new conversation —
 * a failure with no error to notice. Exposing it here is therefore part of the API contract, not a
 * convenience.
 *
 * <p>Allowed origins must be stated explicitly via {@code solr.mcp.client.cors.allowed-origins};
 * cross-origin access is off entirely when the list is empty, which suits the intended same-origin
 * deployment. The registration is not left to defaults on purpose: an unqualified
 * {@code addMapping} would allow every origin.
 */
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Configuration(proxyBeanMethods = false)
class ApiCorsConfiguration implements WebMvcConfigurer {

    private static final String API_PATH_PATTERN = "/api/**";

    private static final String[] ALLOWED_METHODS = {
            HttpMethod.GET.name(), HttpMethod.POST.name(), HttpMethod.DELETE.name()};

    private static final String ANY_HEADER = CorsConfiguration.ALL;

    private final Set<String> allowedOrigins;

    /**
     * Splits explicitly rather than binding straight to a collection: {@code @Value} collection
     * conversion depends on Boot's {@code ApplicationConversionService} being present, so it
     * silently yields a single element in contexts that lack it.
     *
     * <p>Each entry is trimmed and blank entries are dropped. Spring compares a configured origin
     * with the request's {@code Origin} header verbatim, so the space in {@code "a, b"} would
     * otherwise leave {@code " b"} unmatchable and that UI refused with a 403.
     */
    ApiCorsConfiguration(@Value("${solr.mcp.client.cors.allowed-origins:}") String allowedOrigins) {
        this.allowedOrigins = Set.copyOf(List.of(StringUtils.tokenizeToStringArray(allowedOrigins, ",")));
    }

    /**
     * Registers nothing at all when no origins are configured — the API is then same-origin
     * only. An empty registration would not mean "no cross-origin access"; an unqualified
     * mapping defaults to allowing every origin.
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.isEmpty()) {
            return;
        }
        registry.addMapping(API_PATH_PATTERN)
                .allowedOrigins(allowedOrigins.toArray(String[]::new))
                .allowedMethods(ALLOWED_METHODS)
                .allowedHeaders(ANY_HEADER)
                .exposedHeaders(SolrAssistantController.CONVERSATION_ID_HEADER);
    }
}
