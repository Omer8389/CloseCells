package com.closecells.app;

import java.nio.charset.StandardCharsets;

final class SdpProbe {
    public static void main(String[] args) throws Exception {
        String description = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        System.out.print(args.length == 0 ? PeerSignal.initialSdp(description)
                : PeerSignal.manualSdp(description, args[0].equals("cellular")));
    }
}
