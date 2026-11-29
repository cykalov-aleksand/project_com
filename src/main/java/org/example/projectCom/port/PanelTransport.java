package org.example.projectCom.port;

import org.example.projectCom.dto.com_port.PanelExchangeResult;

import java.util.concurrent.CompletableFuture;

public interface PanelTransport {
    CompletableFuture<PanelExchangeResult> writePanelAsync(Long panelId, byte[] payload);
}
