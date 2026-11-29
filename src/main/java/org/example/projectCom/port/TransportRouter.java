package org.example.projectCom.port;

import lombok.RequiredArgsConstructor;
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
        System.err.println("TransportRouter: mode=" + mode + " -> "
                + (mode.equals("agent") ? "AGENT" : "LOCAL"));
        return switch (mode) {
            case "agent" -> agentTransport;
            default -> localTransport;
        };
    }
}
