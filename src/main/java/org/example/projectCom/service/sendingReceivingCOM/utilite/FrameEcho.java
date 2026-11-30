package org.example.projectCom.service.sendingReceivingCOM.utilite;

import java.util.Arrays;

public final class FrameEcho {
    private FrameEcho() {}

    public static boolean matches(byte[] request, byte[] response) {
        if (response == null || response.length < 6 || request.length < 6) return false;
        return Arrays.equals(
                Arrays.copyOfRange(request, 0, 6),
                Arrays.copyOfRange(response, 0, 6));
    }
}
