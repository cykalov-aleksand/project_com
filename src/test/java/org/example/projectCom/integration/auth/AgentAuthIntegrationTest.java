package org.example.projectCom.integration.auth;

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

    private static final String AGENT_PATH = "/agent-ws";

    // Клиентская сторона: копит входящие сообщения, отдаёт по одному
    private static class CollectingHandler extends TextWebSocketHandler {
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
        protected void handleTextMessage(@NonNull WebSocketSession s, TextMessage message) {
            incoming.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(@NonNull WebSocketSession s, @NonNull CloseStatus status) {
            closeStatus = status;
            incoming.add("__CLOSED__");
        }
    }

    private CollectingHandler connect() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        URI uri = URI.create("ws://localhost:" + port + AGENT_PATH);
        new StandardWebSocketClient()
                .execute(handler, new WebSocketHttpHeaders(), uri)
                .get(5, TimeUnit.SECONDS);
        assertTrue(handler.connected.await(5, TimeUnit.SECONDS), "Клиент не подключился");
        return handler;
    }

    @Test
    void invalidToken_closesSessionWithPolicyViolation() throws Exception {
        CollectingHandler client = connect();

        client.session.sendMessage(new TextMessage("мусорный-токен"));

        String message = client.incoming.poll(5, TimeUnit.SECONDS);
        if ("__CLOSED__".equals(message)) {
            assertNotNull(client.closeStatus);
            assertEquals(CloseStatus.POLICY_VIOLATION.getCode(),
                    client.closeStatus.getCode());
        } else {
            // если что-то пришло до закрытия — ждём само закрытие
            String next = client.incoming.poll(5, TimeUnit.SECONDS);
            assertEquals("__CLOSED__", next,
                    "Сессия должна закрыться после невалидного токена");
            assertEquals(CloseStatus.POLICY_VIOLATION.getCode(),
                    client.closeStatus.getCode());
        }
    }

    @Test
    void validToken_receivesAuthOk() throws Exception {
        CollectingHandler client = connect();

        // Уникальное имя — чтобы сессии разных тестов не пересекались в registry
        String username = "test-agent-" + System.nanoTime();
        String token = tokenService.issue(username);

        client.session.sendMessage(new TextMessage(token));

        String response = client.incoming.poll(5, TimeUnit.SECONDS);
        assertNotNull(response, "Ответ от сервера не получен");
        assertTrue(response.startsWith("AUTH_OK:"),
                "Ожидался AUTH_OK, получено: " + response);
        assertEquals(username, response.substring("AUTH_OK:".length()));
    }

    @Test
    void ping_afterAuth_receivesPong() throws Exception {
        CollectingHandler client = connect();

        String username = "test-agent-" + System.nanoTime();
        String token = tokenService.issue(username);
        client.session.sendMessage(new TextMessage(token));

        // дожидаемся AUTH_OK — не переходим к PING, пока не авторизовались
        String response = client.incoming.poll(5, TimeUnit.SECONDS);
        assertNotNull(response);
        assertTrue(response.startsWith("AUTH_OK:"));

        client.session.sendMessage(new TextMessage("PING"));

        String pong = client.incoming.poll(5, TimeUnit.SECONDS);
        assertNotNull(pong, "PONG не получен");
        assertEquals("PONG", pong);
    }
}
