package org.example.projectCom.errors;

public class PanelValidationException extends NoFreeOutputsException {
    public PanelValidationException(String message) {
        super(message);
    }
}
