package org.example.projectCom.integration.auth;

import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.example.projectCom.webSocket.token.AgentTokenService;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AgentAuthIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private AgentTokenService tokenService;
    @Autowired
    private AgentSessionRegistry registry;

    private static final String AGENT_PATH = "/agent-ws";

    // Клиентская сторона: копит входящие сообщения, отдаёт по одному
    private static class CollectingHandler extends TextWebSocketHandler implements AutoCloseable {
        final BlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        final CountDownLatch connected = new CountDownLatch(1);
        volatile WebSocketSession session;
        volatile CloseStatus closeStatus;

        @Override
        public void afterConnectionEstablished(@NonNull WebSocketSession s) {
            session = s;
            connected.countDown();
        }

        @Override
        protected void handleTextMessage(@NonNull WebSocketSession s, @NonNull TextMessage message) {
            incoming.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(@NonNull WebSocketSession s, @NonNull CloseStatus status) {
            closeStatus = status;
            incoming.add("__CLOSED__");
        }

        @Override
        public void close(){
            if (session != null && session.isOpen()) {
                try {
                    session.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
    /**
     * Подключение к эндпоинту агента: двойная синхронизация (get + await) закрывает окно
     * между завершением рукопожатия на клиенте и вызовом afterConnectionEstablished на сервере.
     */
    private CollectingHandler connect() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        URI uri = URI.create("ws://localhost:" + port + AGENT_PATH);
        new StandardWebSocketClient()
                .execute(handler, new WebSocketHttpHeaders(), uri)
                .get(5, TimeUnit.SECONDS);
        assertTrue(handler.connected.await(5, TimeUnit.SECONDS), "Клиент не подключился");
        return handler;
    }

    /**
     * Отрицательный сценарий аутентификации:
     * невалидный токен должен закрыть сессию со статусом POLICY_VIOLATION (1008).
     */
    @Test
    void invalidToken_closesSessionWithPolicyViolation() throws Exception {
        try (CollectingHandler client = connect()) {
            try {
                client.session.sendMessage(new TextMessage("мусорный-токен"));
            } catch (IOException e) {
                // сервер уже закрыл сессию, маркер закрытия всё равно придёт
            }

            String message;
            do {
                message = client.incoming.poll(5, TimeUnit.SECONDS);
                assertNotNull(message, "Сессия должна закрыться после невалидного токена");
            } while (!"__CLOSED__".equals(message));

            assertNotNull(client.closeStatus, "Статус закрытия не зафиксирован");
            assertEquals(CloseStatus.POLICY_VIOLATION.getCode(), client.closeStatus.getCode(),
                    "Ожидался POLICY_VIOLATION (1008), получено: " + client.closeStatus);
        }
    }

    /**
     * Позитивный сценарий аутентификации
     */
    @Test
    void validToken_receivesAuthOk() throws Exception {
        try (CollectingHandler client = connect()) {
            // Уникальное имя — чтобы сессии разных тестов не пересекались в registry
            String username = "test-agent-" + System.nanoTime();
            String token = tokenService.issue(username);

            client.session.sendMessage(new TextMessage(token));

            String response = client.incoming.poll(5, TimeUnit.SECONDS);
            assertNotNull(response, "Ответ от сервера не получен");
            assertTrue(response.startsWith("AUTH_OK:"),
                    "Ожидался AUTH_OK, получено: " + response);
            assertEquals(username, response.substring("AUTH_OK:".length()));
            assertTrue(registry.isConnected(username),
                    "Агент не зарегистрирован после успешной авторизации");
        }
    }

    /**
     * Проверка «жизни» канала после аутентификации
     */
    @Test
    void ping_afterAuth_receivesPong() throws Exception {
       try (CollectingHandler client = connect()) {
            String username = "test-agent-" + System.nanoTime();
            String token = tokenService.issue(username);
            client.session.sendMessage(new TextMessage(token));

            // дожидаемся AUTH_OK — не переходим к PING, пока не авторизовались
            String response = client.incoming.poll(5, TimeUnit.SECONDS);
           assertNotNull(response, "Ответ от сервера не получен");
           assertTrue(response.startsWith("AUTH_OK:"),
                   "Ожидался AUTH_OK, получено: " + response);
            client.session.sendMessage(new TextMessage("PING"));

            String pong = client.incoming.poll(5, TimeUnit.SECONDS);
            assertNotNull(pong, "PONG не получен");
            assertEquals("PONG", pong);
        }
    }
    /**
     * Сценарий «подмена агента»: неаутентифицированная сессия пытается отправить
     * type=response (завершить чужой запрос) — сессия должна быть закрыта
     * со статусом POLICY_VIOLATION (1008), ответ не доставлен в transport.
     */
    @Test
    void unauthenticatedResponse_closesSessionWithPolicyViolation() throws Exception {
        try (CollectingHandler client = connect()) {
            try {
                client.session.sendMessage(new TextMessage(
                        "{\"type\":\"response\",\"requestId\":\"req-1\",\"responseHex\":\"0A1B\"}"));
            } catch (IOException e) {
                // сервер уже закрыл сессию, маркер закрытия всё равно придёт
            }

            String message;
            do {
                message = client.incoming.poll(5, TimeUnit.SECONDS);
                assertNotNull(message, "Сессия должна закрыться после response без аутентификации");
            } while (!"__CLOSED__".equals(message));

            assertNotNull(client.closeStatus, "Статус закрытия не зафиксирован");
            assertEquals(CloseStatus.POLICY_VIOLATION.getCode(), client.closeStatus.getCode(),
                    "Ожидался POLICY_VIOLATION (1008), получено: " + client.closeStatus);
        }
    }
}