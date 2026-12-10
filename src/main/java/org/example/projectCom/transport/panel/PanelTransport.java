package org.example.projectCom.transport.panel;

import org.example.projectCom.transport.protocol.PanelExchangeResult;

import java.util.concurrent.CompletableFuture;

public interface PanelTransport {
    CompletableFuture<PanelExchangeResult> writePanelAsync(Long panelId, byte[] payload);
}
