package org.example.projectCom.transport;

import org.example.projectCom.transport.protocol.ExchangeStatus;
import org.example.projectCom.transport.protocol.PanelExchangeResult;
import org.example.projectCom.transport.protocol.PanelFrameBuilder;
import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.example.projectCom.transport.protocol.FrameEcho;
import org.example.projectCom.transport.panel.PanelTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.*;

@Service

public class AgentTransport implements PanelTransport {

    private static final Logger log = LoggerFactory.getLogger(AgentTransport.class);
    private static final int MAX_ATTEMPTS = 3;
    private final long agentTimeoutSeconds;
    private final AgentSessionRegistry registry;
    private final PanelFrameBuilder frames;
    private final ObjectMapper mapper; // Spring Boot даёт его готовым

    // requestId -> ожидание ответа
    private final Map<String, CompletableFuture<byte[]>> pending = new ConcurrentHashMap<>();
    private final Map<String, ExecutorService> executors = new ConcurrentHashMap<>();

    public AgentTransport(@Value("${agent.exchange-timeout-seconds:10}") long agentTimeoutSeconds,
                          AgentSessionRegistry registry, PanelFrameBuilder frames, ObjectMapper mapper) {
        this.agentTimeoutSeconds = agentTimeoutSeconds;
        this.registry = registry;
        this.frames = frames;
        this.mapper = mapper;
    }


    // Один поток — запросы к агенту не перемешаются
    private ExecutorService executorFor(String username) {
        return executors.computeIfAbsent(username, u -> Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "agent-exchange-" + u);
            t.setDaemon(true);
            return t;
        }));
    }

    @Override
    /*Метод записи и чтения массива байт в  канал*/
    public CompletableFuture<PanelExchangeResult> writePanelAsync(Long panelId, byte[] payload) {
        String username = currentUser();
        return CompletableFuture.supplyAsync(() -> exchange(panelId, payload, username), executorFor(username));
    }

    private PanelExchangeResult exchange(Long panelId, byte[] payload, String username) {
        if (!isAgentOnLine(username)) {
            return PanelExchangeResult.failure(panelId, ExchangeStatus.PORT_CLOSED, null, "Агент не подключён");
        }
        byte[] request = frames.buildWrite(payload);
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            WebSocketSession session = registry.get(username);
            if (session == null || !session.isOpen()) {
                return PanelExchangeResult.failure(panelId, ExchangeStatus.PORT_CLOSED, null,
                        "Агент не подключён");
            }
            String requestId = UUID.randomUUID().toString();
            CompletableFuture<byte[]> future = new CompletableFuture<>();
            pending.put(requestId, future);

            try {
                String json = mapper.writeValueAsString(Map.of(
                        "type", "exchange",
                        "requestId", requestId,
                        "frameHex", HexFormat.of().formatHex(request)));

                synchronized (session) {
                    session.sendMessage(new TextMessage(json));
                }

                byte[] response = future.get(Duration.ofSeconds(agentTimeoutSeconds).toMillis(), TimeUnit.MILLISECONDS);

                if (FrameEcho.matches(request, response)) {
                    log.info("Панель {}: агент подтвердил доставку (попытка {})", panelId, attempt);
                    return PanelExchangeResult.delivered(panelId, request, response);
                }
                log.warn("Панель {}: эхо не совпало (попытка {})", panelId, attempt);

            } catch (TimeoutException e) {
                log.warn("Панель {}: агент не ответил (попытка {})", panelId, attempt);
            } catch (Exception e) {
                log.warn("Панель {}: ошибка обмена с агентом (попытка {}): {}", panelId, attempt, e.getMessage());
            } finally {
                pending.remove(requestId);
            }

            try {
                Thread.sleep(200);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        return PanelExchangeResult.failure(panelId, ExchangeStatus.NO_RESPONSE, request,
                "Агент не ответил за " + MAX_ATTEMPTS + " попыток");
    }

    /**
     * Вызывается из AgentSocketHandler, когда агент прислал ответ
     */
    public void complete(String requestId, byte[] response) {
        CompletableFuture<byte[]> future = pending.remove(requestId);
        if (future != null) {
            future.complete(response);
        }
    }

    private String currentUser() {
        return Objects.requireNonNull(
                SecurityContextHolder.getContext().getAuthentication(),
                "Нет аутентификации в SecurityContext").getName();
    }

    private boolean isAgentOnLine(String username) {
        WebSocketSession s = registry.get(username);
        return s != null && s.isOpen();
    }

    public void shutdownFor(String username) {
        ExecutorService ex = executors.remove(username);
        if (ex != null) {
            ex.shutdown();
        }
    }
}