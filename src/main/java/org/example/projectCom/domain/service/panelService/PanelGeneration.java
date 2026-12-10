package org.example.projectCom.domain.service.panelService;

import org.example.projectCom.domain.model.Panels;

import java.util.List;

public interface PanelGeneration {
    Panels save(Long panelId, List<String> outputs);

    Long delete(Long panelId);
}
