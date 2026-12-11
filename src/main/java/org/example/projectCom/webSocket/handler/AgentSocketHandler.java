package org.example.projectCom.webSocket.handler;

import org.example.projectCom.transport.AgentTransport;
import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.example.projectCom.webSocket.service.AgentStatusService;
import org.example.projectCom.webSocket.token.AgentTokenService;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.HexFormat;
import java.util.Optional;

@Component
public class AgentSocketHandler extends TextWebSocketHandler {
    private static final Logger logger = LoggerFactory.getLogger(AgentSocketHandler.class);
    private final AgentTokenService tokenService;
    private final AgentStatusService agentStatusService;
    private final AgentSessionRegistry registry;
    private final AgentTransport agentTransport;
    private final ObjectMapper mapper;

    public AgentSocketHandler(AgentTokenService tokenService,
                              AgentStatusService agentStatusService,
                              AgentSessionRegistry registry,
                              AgentTransport agentTransport,
                              ObjectMapper mapper) {
        this.tokenService = tokenService;
        this.agentStatusService = agentStatusService;
        this.registry = registry;
        this.agentTransport = agentTransport;
        this.mapper = mapper;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, @NonNull TextMessage message) throws IOException {
        if (!session.isOpen()) {
            return;   // фрейм по закрывающейся сессии — игнорируем (правка 1)
        }

        if (!"true".equals(session.getAttributes().get("auth"))) {
            Optional<String> user = tokenService.validate(message.getPayload().trim());
            if (user.isEmpty()) {
                session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
            String username = user.get();
            session.getAttributes().put("auth", "true");
            session.getAttributes().put("username", username);

            registry.register(username, session);
            agentStatusService.setConnected(username);
            agentStatusService.touch(username);   // правка 2: агент жив до первого PING
            synchronized (session) {
                session.sendMessage(new TextMessage("AUTH_OK:" + username));
            }
            logger.info("Агент пользователя {} подключен", username);
            return;
        }

        String user = (String) session.getAttributes().get("username");
        agentStatusService.touch(user);   // любое сообщение = канал жив
        String payload = message.getPayload();

        if ("PING".equals(payload)) {
            WebSocketSession registered = registry.get(user);
            if (registered == null) {
                if (!session.isOpen()) {
                    return;   // правка 3: мёртвую сессию не реанимируем
                }
                registry.register(user, session);
                agentStatusService.setConnected(user);
                logger.info("Агент {} восстановлен после таймаута", user);
            }
            if (session.isOpen()) {
                try {
                    synchronized (session) {                          // как в sendToAgent
                        session.sendMessage(new TextMessage("PONG"));
                    }
                } catch (IOException | IllegalStateException ignored) {
                }
            }
            return;
        }

        logger.info("От агента {}: {}", user, payload);
        try {
            JsonNode node = mapper.readTree(payload);
            if ("response".equals(node.path("type").asString())) {
                String requestId = node.path("requestId").asString();
                byte[] bytes = HexFormat.of().parseHex(node.path("responseHex").asString());
                agentTransport.complete(requestId, bytes);
            }
        } catch (Exception e) {
            logger.error("Не удалось разобрать сообщение агента: {}", e.getMessage());
        }
    }

    public boolean sendToAgent(String username, String command) {
        WebSocketSession s = registry.get(username);
        if (s == null || !s.isOpen()) return false;
        try {
            synchronized (s) {                    // блокировка на уровне сессии, а не хендлера
                s.sendMessage(new TextMessage(command));
            }
            return true;
        } catch (IOException | IllegalStateException e) {
            return false;
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, @NonNull CloseStatus status) {
        String username = (String) session.getAttributes().get("username");
        if (username == null) {
            return;
        }
        // Статус «отключён» ставим только если закрылась именно текущая сессия:
        // при переподключении агента закрытие вытесненного соединения не должно
        // гасить статус уже подключённого агента
        if (registry.unregister(username, session)) {
            agentTransport.shutdownFor(username);
            agentStatusService.setDisconnected(username);
        }
        logger.info("Соединение агента {} закрыто: {}", username, status);
    }

}
