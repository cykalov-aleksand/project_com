package org.example.projectCom.integration;

import org.example.projectCom.domain.constant.PanelNameOption;
import org.example.projectCom.domain.model.EquipmentObject;
import org.example.projectCom.domain.model.Panels;
import org.example.projectCom.domain.repository.ObjectRepository;
import org.example.projectCom.domain.service.panelService.cacheServicePanel.PanelServiceCache;
import org.example.projectCom.transport.panel.PanelComService;
import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.example.projectCom.webSocket.token.AgentTokenService;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PanelDeliveryIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private AgentTokenService tokenService;

    @Autowired
    private PanelServiceCache panelServiceCache;

    @Autowired
    private PanelComService panelComService;

    @Autowired
    private ObjectRepository objectRepository;
    @Autowired
    private AgentSessionRegistry registry;

    private final ObjectMapper mapper = new ObjectMapper();
    private static final String AGENT_PATH = "/agent-ws";
    private static final long CONDITION_TIMEOUT_MS = 3000;

    private static class CollectingHandler extends TextWebSocketHandler {
        final BlockingQueue<String> incoming = new LinkedBlockingQueue<>(); //потокобезопасная очередь входящих сообщений
        final CountDownLatch connected = new CountDownLatch(1);
        volatile WebSocketSession session;
        volatile CloseStatus closeStatus;

        @Override
        public void afterConnectionEstablished(@NonNull WebSocketSession s) {
            session = s;
            connected.countDown();
        }

        @Override
        protected void handleTextMessage(@NonNull WebSocketSession s, @NonNull TextMessage m) {
            incoming.add(m.getPayload());
        }

        @Override
        public void afterConnectionClosed(@NonNull WebSocketSession s, @NonNull CloseStatus st) {
            closeStatus = st;
            incoming.add("__CLOSED__");
        }
    }

    /**
     * Подключение к эндпоинту агента: двойная синхронизация (get + await) закрывает окно
     * между завершением рукопожатия на клиенте и вызовом afterConnectionEstablished на сервере.
     */
    private CollectingHandler connect() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        new StandardWebSocketClient()
                .execute(handler, new WebSocketHttpHeaders(),
                        URI.create("ws://localhost:" + port + AGENT_PATH))
                .get(5, TimeUnit.SECONDS);
        assertTrue(handler.connected.await(5, TimeUnit.SECONDS));
        return handler;
    }

    /**
     * Отправляет токен первым сообщением и ждёт подтверждения AUTH_OK от сервера.
     */
    private void authAgent(CollectingHandler agent, String username) throws Exception {
        String token = tokenService.issue(username);
        agent.session.sendMessage(new TextMessage(token));
        String response = agent.incoming.poll(5, TimeUnit.SECONDS);
        assertNotNull(response);
        assertTrue(response.startsWith("AUTH_OK:"), "Агент не авторизовался: " + response);
    }

    private CollectingHandler agent;
    private Long objectId;
    private Long panelId;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (agent != null && agent.session != null && agent.session.isOpen()) {
            try {
                agent.session.close();
            } catch (Exception ignored) {
            }
        }
        // Панели удалятся каскадом вместе с объектом (cascade = ALL, orphanRemoval = true)
        if (objectId != null) {
            objectRepository.deleteById(objectId);
            objectId = null;
            panelId = null;
        }
    }

    /**
     * Подготовка: объект + панель вывода с hex-полезной нагрузкой.
     */
    private void preparePanel() {
        EquipmentObject object = new EquipmentObject();
        object.setName("Тестовый объект " + System.nanoTime());
        objectId = objectRepository.save(object).getId();

        Panels panel = panelServiceCache.createPanel(objectId, PanelNameOption.PANEL_OUTPUT_SWITCHING);
        panelId = panel.getId();
        // Нейтральная нагрузка: любой hex, который переварит OutputUtils.fromJsonbHex
        panelServiceCache.persist(panel, new byte[]{0x02, 0x01, 0x00, 0x00, 0x03, 0x00}, objectId);
    }

    /**
     * Проверка прохождения информации: исходные данные → поток → агент.
     */
    @Test
    void panelToConnectedAgent_deliveredAndEchoMatches() throws Exception {
        String username = "test-agent-" + System.nanoTime();
        preparePanel();

        agent = connect();
        authAgent(agent, username);

        // question() блокируется на .join() до эха — доставку запускаем в отдельном потоке,
        // SecurityContext выставляем именно в этом потоке: currentUser() читает его на вызывающем
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<String> delivery = executor.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(
                        new TestingAuthenticationToken(username, "n/a"));
                try {
                    return panelComService.question(panelId, objectId);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });

            // Агент получил команду exchange
            String command = agent.incoming.poll(15, TimeUnit.SECONDS);
            assertNotNull(command, "Агент не получил команду обмена");
            JsonNode node = mapper.readTree(command);
            assertEquals("exchange", node.path("type").asString());
            String requestId = node.path("requestId").asString();
            assertFalse(requestId.isBlank());
            String frameHex = node.path("frameHex").asString();
            assertFalse(frameHex.isBlank());

            // Агент отвечает эхом: FrameEcho.matches сравнивает первые 6 байт — совпадение гарантировано
            agent.session.sendMessage(new TextMessage(mapper.writeValueAsString(
                    java.util.Map.of("type", "response",
                            "requestId", requestId,
                            "responseHex", frameHex))));

            String result = delivery.get(35, TimeUnit.SECONDS);

            assertTrue(result.contains("Передано"), "Ожидался успех, получено: " + result);
        }
    }

    /**
     * Проверка отрицательного сценария прохождения информации исходные данные - поток - агент (WebSocket канал не активен)
     */
    @Test
    void panelToDisconnectedAgent_failsFast() {
        String username = "test-agent-" + System.nanoTime();
        preparePanel();

        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(username, "n/a"));
        try {
            String result = panelComService.question(panelId, objectId);

            assertNotNull(result);
            assertTrue(result.contains("Не передано"), "Получено: " + result);
            assertTrue(result.contains("Агент не подключён"), "Получено: " + result);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /**
     * Тест переподключения канала
     */
    @Test
    void agentReconnect_afterClose_registryAndDeliveryRestored() throws Exception {
        String username = "test-agent-reconnect-" + System.nanoTime();
        preparePanel();

        // 1. Первое подключение и авторизация
        CollectingHandler firstSession = connect();
        authAgent(firstSession, username);
        assertTrue(registry.isConnected(username), "Агент не зарегистрирован после авторизации");

        // 2. Разрываем соединение
        firstSession.session.close();
        assertEquals("__CLOSED__", firstSession.incoming.poll(5, TimeUnit.SECONDS),
                "Сессия не закрылась после close()");

        // 3. Ждём, пока хендлер обработает закрытие и вычистит registry
        assertEventually(() -> assertFalse(registry.isConnected(username),
                "Сессия осталась в registry после закрытия"));

        // 4. Проверка поведения: агент offline — доставка мгновенно вернёт отказ
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(username, "n/a"));
        try {
            String offline = panelComService.question(panelId, objectId);
            assertTrue(offline.contains("Агент не подключён"),
                    "Получено: " + offline);

            // 5. Переподключение и повторная авторизация
            CollectingHandler secondSession = connect();
            authAgent(secondSession, username);
            assertTrue(registry.isConnected(username), "Агент не восстановился в registry");

            // 6. Доставка снова работает
            try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
                Future<String> delivery = executor.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(
                            new TestingAuthenticationToken(username, "n/a"));
                    try {
                        return panelComService.question(panelId, objectId);
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });

                String command = secondSession.incoming.poll(15, TimeUnit.SECONDS);
                assertNotNull(command, "Агент не получил команду после переподключения");
                JsonNode node = mapper.readTree(command);
                assertEquals("exchange", node.path("type").asString());

                secondSession.session.sendMessage(new TextMessage(mapper.writeValueAsString(
                        java.util.Map.of("type", "response",
                                "requestId", node.path("requestId").asString(),
                                "responseHex", node.path("frameHex").asString()))));

                String result = delivery.get(35, TimeUnit.SECONDS);
                assertTrue(result.contains("Передано"), "Получено: " + result);
            }
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /**
     * Поллинг вместо sleep: условие должно выполниться не позже timeout мс.
     */
    @SuppressWarnings("BusyWait")
    private void assertEventually(Runnable assertion) throws InterruptedException {
        long deadline = System.currentTimeMillis() + CONDITION_TIMEOUT_MS;
        AssertionError last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                assertion.run();
                return;
            } catch (AssertionError e) {
                last = e;
                Thread.sleep(100);
            }
        }
        throw last != null
                ? new AssertionError("Условие не выполнилось за " + CONDITION_TIMEOUT_MS + " мс; последняя ошибка: " + last.getMessage(), last)
                : new AssertionError("Условие не выполнилось за " + CONDITION_TIMEOUT_MS + " мс (ни одной проверки не выполнено)");
    }

    /**
     * Тест для проверки того что если открыто две сессии от одного агента старая сессия закрывается и обмен данными ведется по новой сессии
     */
    @Test
    void secondConnectionWithSameName_displacesFirstAndRegistryStaysConsistent() throws Exception {
        String username = "test-agent-displace-" + System.nanoTime();
        preparePanel();

        // 1. Первый клиент
        CollectingHandler first = connect();
        authAgent(first, username);
        assertTrue(registry.isConnected(username), "Первый агент не зарегистрирован");

        // 2. Второй клиент под тем же именем — вытесняет первого
        CollectingHandler second = connect();
        authAgent(second, username);

        // 3. Старая сессия закрывается (сервером или клиентом — ждём её закрытие)
        assertEventually(() -> assertFalse(first.session.isOpen(),
                "Старая сессия не была закрыта при вытеснении"));

        // 4. Закрытие старой сессии не должно вычистить новую из registry
        assertEventually(() -> {
            assertTrue(registry.isConnected(username),
                    "Закрытие старой сессии удалило новую из registry — сломана защита от вытеснения");
            assertTrue(second.session.isOpen(), "Новая сессия не должна была закрыться");
        });

        // 5. Доставка должна уйти именно во ВТОРОГО клиента
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<String> delivery = executor.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(
                        new TestingAuthenticationToken(username, "n/a"));
                try {
                    return panelComService.question(panelId, objectId);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });

            String command = second.incoming.poll(15, TimeUnit.SECONDS);
            assertNotNull(command, "Команда ушла не в новую сессию (или не ушла вовсе)");
            JsonNode node = mapper.readTree(command);
            assertEquals("exchange", node.path("type").asString());

            second.session.sendMessage(new TextMessage(mapper.writeValueAsString(
                    java.util.Map.of("type", "response",
                            "requestId", node.path("requestId").asString(),
                            "responseHex", node.path("frameHex").asString()))));

            String result = delivery.get(35, TimeUnit.SECONDS);
            assertTrue(result.contains("Передано"), "Получено: " + result);

            // 6. У первого клиента команды быть не должно — канал закрыт
            String leftover = first.incoming.poll(1, TimeUnit.SECONDS);
            assertTrue(leftover == null || leftover.equals("__CLOSED__"),
                    "Первый (закрытый) клиент получил команду: " + leftover);
        }
    }

    /**
     * Агент на связи, но молчит
     */
    @Test
    void silentAgent_threeAttemptsThenNoResponse() throws Exception {
        String username = "test-agent-silent-" + System.nanoTime();
        preparePanel();

        CollectingHandler silent = connect();
        authAgent(silent, username);
        assertTrue(registry.isConnected(username));

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<String> delivery = executor.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(
                        new TestingAuthenticationToken(username, "n/a"));
                try {
                    return panelComService.question(panelId, objectId);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });

            // Агент молчит — но команда должна прийти в КАЖДОЙ из трёх попыток.
            // Три разных requestId — подтверждение, что попытки действительно разные.
            java.util.Set<String> requestIds = new java.util.HashSet<>();
            for (int attempt = 1; attempt <= 3; attempt++) {
                String command = silent.incoming.poll(5, TimeUnit.SECONDS);
                assertNotNull(command, "Попытка " + attempt + ": команда не пришла к агенту");
                JsonNode node = mapper.readTree(command);
                assertEquals("exchange", node.path("type").asString());
                String requestId = node.path("requestId").asString();
                assertTrue(requestIds.add(requestId),
                        "requestId повторился между попытками: " + requestId);
            }

            String result = delivery.get(45, TimeUnit.SECONDS);

            assertTrue(result.contains("Не передано"), "Получено: " + result);
            assertTrue(result.contains("не ответил за 3 попыток"),
                    "Ожидалось сообщение о трёх безуспешных попытках, получено: " + result);
        }
    }
}