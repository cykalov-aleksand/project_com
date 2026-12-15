package org.example.projectCom.domain.service.panelService.service;

import org.example.projectCom.domain.constant.OutputOption;
import org.example.projectCom.domain.model.Panels;
import org.example.projectCom.domain.repository.PanelsRepository;
import org.example.projectCom.errors.NoFreeOutputsException;
import org.example.projectCom.domain.service.OutputUtils;
import org.example.projectCom.domain.service.panelService.PanelGeneration;
import lombok.RequiredArgsConstructor;
import org.example.projectCom.errors.PanelValidationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PanelGenerationImpl implements PanelGeneration {
    private final PanelsService panelsService;
    private final PanelsRepository panelsRepository;

    @Transactional
    public Panels save(Long panelId, List<String> outputs) {
        Panels panel = panelsService.getPanelById(panelId);
        if (!panel.getNameElement().isGeneratorType()) {
            throw new IllegalArgumentException("Панель не является панелью генератора");
        }
        List<OutputOption> selected = OutputUtils.parseSelectedOutputs(outputs);
        List<OutputOption> free = panelsService.listCheckboxPanelId(
                panel.getObject().getId(), panelId);
        if (free.isEmpty()) {
            throw new NoFreeOutputsException(
                    "Конфигурация не сохранена: свободных выходов нет — панель осталась ненастроенной. " +
                            "Освободите канал на другой панели и повторите сохранение");
        }
        if (selected.isEmpty()) {
            throw new PanelValidationException(
                    "Конфигурация не сохранена: должен быть хотя бы один выбранный выход");
        }

        panelsService.assertAllowed(selected, new HashSet<>(free),
                "Выбраны занятые другими панелями выходы");
        return panelsService.persist(panel, OutputUtils.buildGeneratorPayload(panel.getNameElement(), selected));
    }

    @Override
    @Transactional
    public Long delete(Long panelId) {
        Panels panel = panelsService.getPanelById(panelId);
        Long objectId = panel.getObject().getId();
        panelsRepository.delete(panel);
        return objectId;
    }
}
