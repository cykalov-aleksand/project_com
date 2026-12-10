package org.example.projectCom.domain.service.panelService;

import org.example.projectCom.domain.model.Panels;

import java.util.List;

public interface PanelOutputSwitch {
    Panels save(Long panelId, Long objectId, List<String> outputs);

    Long delete(Long panelId);
}
