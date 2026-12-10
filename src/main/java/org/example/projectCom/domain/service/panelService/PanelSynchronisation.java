package org.example.projectCom.domain.service.panelService;

import org.example.projectCom.domain.model.Panels;

import java.util.List;

public interface PanelSynchronisation {
    Panels save(Long panelId, int divisor, List<String> outputs);

    Long delete(Long panelId);
}
