package org.example.projectCom.domain.dto;

import lombok.Data;
import org.example.projectCom.domain.constant.PanelNameOption;

@Data
public class PanelDto {
    private Long id;
    private PanelNameOption nameElement;
    private String listCondition;
    private Long objectId;
}