package org.example.projectCom.errors;

public class NoFreeOutputsException extends RuntimeException {
    public NoFreeOutputsException(String message) {
        super(message);
    }
}
