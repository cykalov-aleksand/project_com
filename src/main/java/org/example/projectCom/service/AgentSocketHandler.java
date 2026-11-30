package org.example.projectCom.service;


import org.example.projectCom.service.sendingReceivingCOM.AgentTransport;
import org.example.projectCom.service.sendingReceivingCOM.utilite.AgentSessionRegistry;
import org.example.projectCom.service.panelService.AgentStatusService;
import org.example.projectCom.service.tockenService.AgentTokenService;
import org.jspecify.annotations.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AgentSocketHandler extends TextWebSocketHandler {

    private final AgentTokenService tokenService;
    private final AgentStatusService agentStatusService;
    private final AgentSessionRegistry registry;   // ← вместо своей карты
    private final AgentTransport agentTransport;   // ← новьё: маршрут ответов
    private final ObjectMapper mapper;
    // username -> активное соединение агента
    private final Map<String, WebSocketSession> agents = new ConcurrentHashMap<>();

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
        if (!"true".equals(session.getAttributes().get("auth"))) {
            Optional<String> user = tokenService.validate(message.getPayload().trim());
            if (user.isEmpty()) {
                session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
            String username = user.get();
            session.getAttributes().put("auth", "true");
            session.getAttributes().put("username", username);

            registry.register(username, session);       // ← было: agents.put(...)
            agentStatusService.setConnected(username);
            session.sendMessage(new TextMessage("AUTH_OK:" + username));
            System.out.println("Агент пользователя " + username + " подключён");
            return;
        }

        String user = (String) session.getAttributes().get("username");
        String payload = message.getPayload();
        System.out.println("От агента " + user + ": " + payload);

        // НОВОЕ: разбор ответа агента на запрос обмена
        try {
            JsonNode node = mapper.readTree(payload);
            if ("response".equals(node.path("type").asText())) {
                String requestId = node.path("requestId").asText();
                byte[] bytes = HexFormat.of().parseHex(node.path("responseHex").asText());
                agentTransport.complete(requestId, bytes);
            }
        } catch (Exception e) {
            System.out.println("Не удалось разобрать сообщение агента: " + e.getMessage());
        }
    }

    // сервер шлёт команду агенту пользователя
    public boolean sendToAgent(String username, String command) {
        WebSocketSession s = agents.get(username);
        if (s == null || !s.isOpen()) return false;
        try {
            synchronized (this) {
                s.sendMessage(new TextMessage(command));
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }
    @Override
    public void afterConnectionClosed(WebSocketSession session, @NonNull CloseStatus status) {
        String username = (String) session.getAttributes().get("username");
        if (username != null) {
            agentStatusService.setDisconnected(username);
            registry.unregister(username, session);
        }
    }
}
