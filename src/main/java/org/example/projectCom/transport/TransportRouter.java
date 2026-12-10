package org.example.projectCom.transport;

import lombok.RequiredArgsConstructor;
import org.example.projectCom.transport.panel.PanelTransport;
import org.example.projectCom.transport.serial.PortService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TransportRouter {

    private final PortService localTransport;
    private final AgentTransport agentTransport;

    @Value("${panel.transport.mode:local}")
    private String mode; // local | agent

    public PanelTransport current() {
        return "agent".equals(mode) ? agentTransport : localTransport;
    }
}
