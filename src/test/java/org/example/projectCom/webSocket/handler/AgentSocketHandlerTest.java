package org.example.projectCom.webSocket.handler;


import org.example.projectCom.transport.AgentTransport;
import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.example.projectCom.webSocket.service.AgentStatusService;
import org.example.projectCom.webSocket.token.AgentTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AgentSocketHandlerTest {

    @Mock
    AgentTokenService tokenService;
    @Mock
    AgentStatusService agentStatusService;
    @Mock
    AgentSessionRegistry registry;
    @Mock
    AgentTransport agentTransport;

    private final ObjectMapper mapper = new ObjectMapper(); // реальный — парсим настоящий JSON
    private AgentSocketHandler handler;

    private static final String USERNAME = "admin";
    private static final String REQUEST_ID = "req-1";

    @BeforeEach
    void setUp() {
        handler = new AgentSocketHandler(tokenService, agentStatusService,
                registry, agentTransport, mapper);
    }

    // ---------- помощники ----------

    private WebSocketSession freshSession() {
        WebSocketSession session = mock(WebSocketSession.class);
        lenient().when(session.getAttributes()).thenReturn(new HashMap<>());
        lenient().when(session.isOpen()).thenReturn(true);
        return session;
    }

    private WebSocketSession authedSession() {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("auth", "true");
        attrs.put("username", USERNAME);
        lenient().when(session.getAttributes()).thenReturn(attrs);
        lenient().when(session.isOpen()).thenReturn(true);
        return session;
    }

    private static String jsonResponse(String hex) {
        return "{\"type\":\"response\",\"requestId\":\"" + REQUEST_ID
                + "\",\"responseHex\":\"" + hex + "\"}";
    }

    // ==================== аутентификация ====================

    @Test
    @DisplayName("валидный токен — сессия аутентифицирована, зарегистрирована, отправлен AUTH_OK")
    void validTokenRegistersSession() throws Exception {
        WebSocketSession session = freshSession();
        when(tokenService.validate("TOKEN123")).thenReturn(Optional.of(USERNAME));

        handler.handleTextMessage(session, new TextMessage("TOKEN123"));

        Map<String, Object> attrs = session.getAttributes();
        assertThat(attrs.get("auth")).isEqualTo("true");
        assertThat(attrs.get("username")).isEqualTo(USERNAME);
        verify(registry).register(USERNAME, session);
        verify(agentStatusService).setConnected(USERNAME);
        verify(session).sendMessage(argThat(m -> ((String) m.getPayload()).startsWith("AUTH_OK:" + USERNAME)));
    }

    @Test
    @DisplayName("невалидный токен — сессия закрыта с POLICY_VIOLATION, ничего не зарегистрировано")
    void invalidTokenClosesSession() throws Exception {
        WebSocketSession session = freshSession();
        when(tokenService.validate(any())).thenReturn(Optional.empty());

        handler.handleTextMessage(session, new TextMessage("garbage"));

        verify(session).close(CloseStatus.POLICY_VIOLATION);
        verify(registry, never()).register(any(), any());
        verify(agentStatusService, never()).setConnected(any());
        verify(session, never()).sendMessage(any());
    }

    // ==================== ответы агента ====================

    @Test
    @DisplayName("type=response — байты из responseHex переданы в agentTransport.complete")
    void responseCompletesPendingRequest() throws Exception {
        WebSocketSession session = authedSession();

        handler.handleTextMessage(session,
                new TextMessage(jsonResponse("0A1BFF")));

        verify(agentTransport).complete("req-1", new byte[]{0x0A, 0x1B, (byte) 0xFF});
    }

    @Test
    @DisplayName("кривой JSON — исключение перехвачено, соединение живо, transport не тронут")
    void malformedJsonIsIgnored() throws Exception {
        WebSocketSession session = authedSession();

        handler.handleTextMessage(session, new TextMessage("not a json"));

        verify(agentTransport, never()).complete(any(), any());
        verify(session, never()).close(any());
    }

    @Test
    @DisplayName("кривой responseHex — transport не будится, соединение живо")
    void badHexIsIgnored() throws Exception {
        WebSocketSession session = authedSession();

        handler.handleTextMessage(session,
                new TextMessage(jsonResponse("ZZZZ")));

        verify(agentTransport, never()).complete(any(), any());
        verify(session, never()).close(any());
    }

    @Test
    @DisplayName("сообщение с чужим type — игнорируется без исключений")
    void unknownTypeIgnored() throws Exception {
        WebSocketSession session = authedSession();

        handler.handleTextMessage(session,
                new TextMessage("{\"type\":\"ping\",\"requestId\":\"x\"}"));

        verifyNoInteractions(agentTransport);
    }
    @Test
    @DisplayName("PING после авторизации — в ответ PONG")
    void pingReceivesPong() throws Exception {
        WebSocketSession session = authedSession();

        handler.handleTextMessage(session, new TextMessage("PING"));

        verify(session).sendMessage(argThat(m -> "PONG".equals(m.getPayload())));
    }
    // ==================== закрытие соединения ====================


    @Test
    @DisplayName("закрытие текущей сессии — unregister true, статус отключён")
    void closedSessionUnregisters() {
        WebSocketSession session = authedSession();
        when(registry.unregister(USERNAME, session)).thenReturn(true);

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);

        verify(registry).unregister(USERNAME, session);
        verify(agentStatusService).setDisconnected(USERNAME);
    }

    @Test
    @DisplayName("закрытие вытесненной сессии — unregister false, статус НЕ трогается")
    void displacedSessionCloseDoesNotResetStatus() {
        WebSocketSession session = authedSession();
        when(registry.unregister(USERNAME, session)).thenReturn(false); // в реестре уже другая сессия

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);

        verify(agentStatusService, never()).setDisconnected(any());
    }


    @Test
    @DisplayName("закрытие неаутентифицированной сессии — ничего не трогается")
    void anonymousCloseIsIgnored() {
        WebSocketSession session = freshSession();

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);

        verifyNoInteractions(registry, agentStatusService);
    }

    // ==================== sendToAgent ====================

    @Test
    @DisplayName("агент онлайн — команда отправлена, true")
    void sendsToActiveSession() throws Exception {
        WebSocketSession session = authedSession();
        when(session.isOpen()).thenReturn(true);
        when(registry.get(USERNAME)).thenReturn(session);

        boolean ok = handler.sendToAgent(USERNAME, "CMD");

        assertThat(ok).isTrue();
        verify(session).sendMessage(new TextMessage("CMD"));
    }

    @Test
    @DisplayName("агент не в сети — false без исключений")
    void absentAgentReturnsFalse() {
        when(registry.get(USERNAME)).thenReturn(null);

        assertThat(handler.sendToAgent(USERNAME, "CMD")).isFalse();
    }

    @Test
    @DisplayName("сессия закрыта (isOpen=false) — false, sendMessage не вызывается")
    void closedSessionReturnsFalse() throws Exception {
        WebSocketSession session = authedSession();
        when(session.isOpen()).thenReturn(false);
        when(registry.get(USERNAME)).thenReturn(session);

        assertThat(handler.sendToAgent(USERNAME, "CMD")).isFalse();
        verify(session, never()).sendMessage(any());
    }

    @Test
    @DisplayName("IOException при отправке — false, наружу исключение не вылетает")
    void ioErrorReturnsFalse() throws Exception {
        WebSocketSession session = authedSession();
        when(session.isOpen()).thenReturn(true);
        when(registry.get(USERNAME)).thenReturn(session);
        doThrow(new IOException("port dead")).when(session).sendMessage(any());

        assertThat(handler.sendToAgent(USERNAME, "CMD")).isFalse();
    }
    @Test
    @DisplayName("response от неаутентифицированной сессии — transport не будится")
    void unauthenticatedResponseIgnored() throws Exception {
        WebSocketSession session = freshSession();

        handler.handleTextMessage(session,
                new TextMessage(jsonResponse("0A1BFF")));

        verify(agentTransport, never()).complete(any(), any());
        verify(session).close(CloseStatus.POLICY_VIOLATION);
    }

}

