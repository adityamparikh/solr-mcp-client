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
package org.apache.solr.mcp.client.assistant;

import jakarta.validation.constraints.NotBlank;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * The Solr assistant, expressed independently of any transport.
 *
 * <p>This is the seam a user interface binds to. The REST facade in
 * {@code org.apache.solr.mcp.client.web} is one adapter over it, and the interactive shell in
 * {@code org.apache.solr.mcp.client.cli} is a second; an in-process UI layer (that shell, or a
 * future Vaadin/Hilla view) injects this bean directly rather than calling the application's own
 * HTTP endpoints. Keeping the chat client, session scoping and MCP tools here means adding a UI
 * duplicates none of that wiring.
 *
 * <p>{@link ChatRequest} and {@link ChatReply} are the assistant's own vocabulary rather than the
 * REST facade's, for the same reason: an adapter should map its transport onto these types, not
 * define a parallel pair of its own that has to be kept in step. What they require of a turn
 * therefore holds for every adapter, including one that never speaks HTTP.
 */
@Service
public class SolrAssistant {

    private final ChatClient chatClient;
    private final SessionService sessionService;

    /**
     * Both collaborators are singletons shared by every conversation; the conversation id passed to
     * {@link #send} is what keeps their state separate.
     *
     * @param chatClient     the assistant's own client, already carrying the system prompt,
     *                       session advisors and Solr MCP tools
     * @param sessionService the same service the session advisors write through, injected so
     *                       conversations can also be released; the advisors alone offer no way to
     *                       delete one
     */
    public SolrAssistant(ChatClient chatClient, SessionService sessionService) {
        this.chatClient = chatClient;
        this.sessionService = sessionService;
    }

    /**
     * Answers {@code request} in the context of {@code conversationId}, calling Solr MCP tools as
     * the model requires them.
     *
     * <p>Blocks for the whole exchange, tool round-trips included, so a single call may take far
     * longer than one model request. {@link #stream} is the same exchange delivered incrementally.
     *
     * @param conversationId the session the turn runs on; an id never seen before starts a new
     *                       session rather than failing
     * @return the model's answer, with any tool calls already resolved
     * @throws EmptyAnswerException if the model completed without producing any content, which
     *                              {@code ChatClient} reports as a null body
     */
    public ChatReply send(String conversationId, ChatRequest request) {
        String answer = promptFor(conversationId, request).call().content();

        // ChatClient declares content() @Nullable. Returning it unchecked would make this method's
        // own non-null contract a lie under @NullMarked, and the null would surface to a caller as
        // an answer of {"content": null} rather than as the upstream failure it is.
        if (answer == null) {
            throw EmptyAnswerException.forConversation(conversationId);
        }
        return new ChatReply(answer);
    }

    /**
     * The streaming counterpart of {@link #send}: the same exchange against the same Solr MCP
     * tools, scoped to the same conversation, delivered as the model produces it.
     *
     * <p>Only the final answer's text is streamed. Spring AI runs the tool loop underneath this
     * publisher and drops the intermediate tool-call responses before a subscriber sees them
     * ({@code ToolCallingAdvisor} filters on {@code isToolCallResponse}), so a subscriber observes
     * silence for the whole negotiation and then the answer. Surfacing which tools ran would take a
     * second observation point inside the advisor chain, not a change here.
     *
     * <p>The returned publisher is cold — Spring AI builds the model call inside
     * {@code Flux.deferContextual} — so no request is issued until something subscribes. The
     * builder chain below is deliberately left outside any further {@code defer}: it allocates the
     * request and assembles the advisor chain and nothing more, and letting a failure there throw
     * synchronously is what lets the REST facade answer with a problem detail while the response is
     * still uncommitted, instead of an error frame inside a 200.
     *
     * @param conversationId scopes the retained turns exactly as in {@link #send}
     * @param request        the user's turn
     * @return the answer's content deltas, in the order the model produced them; fails with
     * {@link EmptyAnswerException} if the model completes having emitted nothing, which is this
     * path's spelling of the null content {@link #send} rejects
     */
    public Flux<String> stream(String conversationId, ChatRequest request) {
        return promptFor(conversationId, request)
                .stream()
                .content()
                .switchIfEmpty(Flux.error(() -> EmptyAnswerException.forConversation(conversationId)));
    }

    /**
     * The request both {@link #send} and {@link #stream} issue: the user's turn, scoped to its
     * conversation's session so the session advisors read and write the right turns.
     */
    private ChatClient.ChatClientRequestSpec promptFor(String conversationId, ChatRequest request) {
        return chatClient.prompt()
                .user(request.message())
                .advisors(SessionAdvisors.session(conversationId));
    }

    /**
     * Deletes a conversation's session and its history. Sessions are held in process and nothing
     * evicts them on its own, so callers must release conversations they are finished with.
     *
     * @param conversationId the conversation to release; unknown ids are silently accepted, so a
     *                       caller need not track whether a conversation was ever started
     */
    public void forget(String conversationId) {
        sessionService.delete(conversationId);
    }

    /**
     * The user's turn, and nothing else.
     *
     * <p>The conversation it belongs to is passed alongside it, never carried in this record: it is
     * ambient session context rather than part of what the user asked. How an adapter transports
     * that id is the adapter's business — the REST facade uses a header.
     */
    public record ChatRequest(
            @NotBlank(message = "message must not be blank")
            String message) {
    }

    /**
     * The assistant's answer, already resolved: any tool calls the model made against Solr MCP
     * happened before this was built, so the content is final text and never a pending tool call.
     */
    public record ChatReply(String content) {
    }

    /**
     * The model completed without producing any content.
     *
     * <p>A named type rather than a bare {@link IllegalStateException} so that an adapter can map
     * this condition on its own: the REST facade reports it as a 502, and catching the supertype
     * there would also capture Spring's own {@code IllegalStateException} for an unparseable API
     * version — a client error that must not be reported as an upstream one.
     */
    public static final class EmptyAnswerException extends IllegalStateException {

        /**
         * @param message names the conversation for the server-side log; the REST facade never
         *                returns it to the caller, reporting a generic 502 detail instead
         */
        public EmptyAnswerException(String message) {
            super(message);
        }

        /** The one condition this exception reports, worded for the server-side log. */
        static EmptyAnswerException forConversation(String conversationId) {
            return new EmptyAnswerException(
                    "The chat model returned no content for conversation " + conversationId);
        }
    }
}
