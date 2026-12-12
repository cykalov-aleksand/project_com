package org.example.projectCom.unit.webSocket.scheduler;

import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.example.projectCom.webSocket.scheduler.AgentHeartbeatChecker;
import org.example.projectCom.webSocket.service.AgentStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AgentHeartbeatCheckerTest {

    private static final long TIMEOUT_MS = 45_000;   // то же значение, что в классе

    @Mock
    AgentStatusService statusService;
    @Mock
    AgentSessionRegistry registry;
    @Mock
    WebSocketSession session;

    private AgentHeartbeatChecker checker;

    @BeforeEach
    void setUp() {
        checker = new AgentHeartbeatChecker(statusService, registry);
    }

    @Test
    @DisplayName("Зависший агент с текущей сессией: сессия закрыта, статус «офлайн» выставлен")
    void staleUserWithCurrentSession_closesAndSetsDisconnected() throws IOException {
        when(statusService.findStaleUsers(TIMEOUT_MS)).thenReturn(List.of("admin"));
        when(statusService.isStale("admin", TIMEOUT_MS)).thenReturn(true);
        when(registry.get("admin")).thenReturn(session);
        when(registry.unregister("admin", session)).thenReturn(true);

        checker.checkStaleAgents();

        verify(registry).unregister("admin", session);
        verify(session).close();
        verify(statusService).setDisconnected("admin");
    }

    @Test
    @DisplayName("Агент переподключился между тиками: ничего не трогаем")
    void reconnectedUser_isSkippedEntirely() {
        when(statusService.findStaleUsers(TIMEOUT_MS)).thenReturn(List.of("admin"));
        when(statusService.isStale("admin", TIMEOUT_MS)).thenReturn(false);

        checker.checkStaleAgents();

        verifyNoInteractions(registry);
        verify(statusService, never()).setDisconnected(anyString());
    }

    @Test
    @DisplayName("Сессия вытеснена новой: закрываем старую, но статус не гасим (фикс гонки 1)")
    void replacedSession_closesOldButKeepsStatus() throws IOException {
        when(statusService.findStaleUsers(TIMEOUT_MS)).thenReturn(List.of("admin"));
        when(statusService.isStale("admin", TIMEOUT_MS)).thenReturn(true);
        when(registry.get("admin")).thenReturn(session);
        when(registry.unregister("admin", session)).thenReturn(false);   // в реестре уже новая сессия

        checker.checkStaleAgents();

        verify(session).close();                                        // старую сессию закрыли
        verify(statusService, never()).setDisconnected("admin");        // а статус живого агента не тронули
    }

    @Test
    @DisplayName("Зависший агент без сессии в реестре: статус «офлайн», закрывать нечего")
    void staleUserWithoutSession_setsDisconnected() {
        when(statusService.findStaleUsers(TIMEOUT_MS)).thenReturn(List.of("admin"));
        when(statusService.isStale("admin", TIMEOUT_MS)).thenReturn(true);
        when(registry.get("admin")).thenReturn(null);

        checker.checkStaleAgents();

        verify(registry, never()).unregister(anyString(), any());
        verify(statusService).setDisconnected("admin");
    }

    @Test
    @DisplayName("IOException при закрытии сессии не мешает погасить статус")
    void closeFailing_stillSetsDisconnected() throws IOException {
        when(statusService.findStaleUsers(TIMEOUT_MS)).thenReturn(List.of("admin"));
        when(statusService.isStale("admin", TIMEOUT_MS)).thenReturn(true);
        when(registry.get("admin")).thenReturn(session);
        when(registry.unregister("admin", session)).thenReturn(true);
        doThrow(new IOException("порт занят")).when(session).close();

        checker.checkStaleAgents();

        verify(statusService).setDisconnected("admin");
    }

    @Test
    @DisplayName("Нет зависших агентов: реестр и статусы не трогаем")
    void noStaleUsers_nothingHappens() {
        when(statusService.findStaleUsers(TIMEOUT_MS)).thenReturn(List.of());

        checker.checkStaleAgents();

        verifyNoInteractions(registry);
        verify(statusService, never()).setDisconnected(anyString());
    }
}
