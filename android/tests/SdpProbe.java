package com.closecells.app;

import java.nio.charset.StandardCharsets;

final class SdpProbe {
    public static void main(String[] args) throws Exception {
        String description = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        System.out.print(PeerSignal.initialSdp(description));
    }
}
