package org.example.projectCom.unit.webSocket.service;

import org.example.projectCom.webSocket.service.AgentStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AgentStatusServiceTest {

    private static final String USERNAME = "admin";

    @Mock
    SimpMessagingTemplate messagingTemplate;

    private AgentStatusService service;

    @BeforeEach
    void setUp() {
        service = new AgentStatusService(messagingTemplate);
    }

    @Captor
    ArgumentCaptor<AgentStatusService.AgentStatusEvent> eventCaptor;

    // ==================== setConnected ====================

    @Test
    @DisplayName("setConnected — статус online, lastSeen заполнен")
    void connectedSetsStatus() {
        service.setConnected(USERNAME);

        AgentStatusService.AgentStatus status = service.getStatus(USERNAME);
        assertThat(status.connected()).isTrue();
        assertThat(status.lastSeen()).isNotNull();
    }

    @Test
    @DisplayName("setConnected — событие ушло в /topic/agent-status")
    void connectedPublishesEvent() {
        service.setConnected(USERNAME);

        verify(messagingTemplate).convertAndSend(eq("/topic/agent-status"), eventCaptor.capture());
        assertThat(eventCaptor.getValue().username()).isEqualTo(USERNAME);
        assertThat(eventCaptor.getValue().connected()).isTrue();
    }

    // ==================== setDisconnected ====================

    @Test
    @DisplayName("setDisconnected — статус исчезает, getStatus даёт offline-дефолт")
    void disconnectedRemovesStatus() {
        service.setConnected(USERNAME);

        service.setDisconnected(USERNAME);

        AgentStatusService.AgentStatus status = service.getStatus(USERNAME);
        assertThat(status.connected()).isFalse();
        assertThat(status.lastSeen()).isNull();
    }

    @Test
    @DisplayName("setDisconnected — событие с connected=false ушло в топик")
    void disconnectedPublishesEvent() {
        service.setDisconnected(USERNAME); // даже если агента и не было — publish всё равно происходит

        verify(messagingTemplate).convertAndSend(eq("/topic/agent-status"), eventCaptor.capture());
        assertThat(eventCaptor.getValue().username()).isEqualTo(USERNAME);
        assertThat(eventCaptor.getValue().connected()).isFalse();
    }

    // ==================== getStatus ====================

    @Test
    @DisplayName("getStatus неизвестного агента — offline-дефолт без исключений")
    void unknownAgentGetsDefaultStatus() {
        AgentStatusService.AgentStatus status = service.getStatus("never-seen");

        assertThat(status.connected()).isFalse();
        assertThat(status.lastSeen()).isNull();
    }
}
