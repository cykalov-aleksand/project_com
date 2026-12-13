package org.example.projectCom.webSocket.scheduler;

import org.example.projectCom.webSocket.service.AgentStatusService;
import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;

@Component
public class AgentHeartbeatChecker {

    private static final Logger logger = LoggerFactory.getLogger(AgentHeartbeatChecker.class);
    private static final long STALE_TIMEOUT_MS = 45_000;   // 3 пропущенных пинга по 15 сек

    private final AgentStatusService agentStatusService;
    private final AgentSessionRegistry registry;

    public AgentHeartbeatChecker(AgentStatusService agentStatusService, AgentSessionRegistry registry) {
        this.agentStatusService = agentStatusService;
        this.registry = registry;
    }

    @Scheduled(fixedDelay = 15_000)
    public void checkStaleAgents() {
        agentStatusService.findStaleUsers(STALE_TIMEOUT_MS).forEach(username -> {
            if (!agentStatusService.isStale(username, STALE_TIMEOUT_MS)) {
                return;
            }
            WebSocketSession s = registry.get(username);
            if (s != null) {
                boolean removed = registry.unregister(username, s);
                try {
                    s.close();
                } catch (IOException ignored) {
                }
                if (!removed) {
                    return;   // в реестре уже новая сессия — агент переподключился, не трогаем
                }
            }
            agentStatusService.setDisconnected(username);
            logger.info("Агент {} признан офлайн по таймауту активности", username);
        });
    }
}
